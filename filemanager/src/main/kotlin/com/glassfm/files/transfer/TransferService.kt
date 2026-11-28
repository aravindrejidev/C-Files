package com.glassfm.files.transfer

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.glassfm.files.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the process (and a partial wake lock) alive while the Rust
 * engine is moving files, and shows the progress notification. It stops itself when no
 * transfer needs a worker any more.
 */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var collector: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotify = 0L
    private var lastActiveKey = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        val first = Notifications.progress(this, Graph.store.jobs.value)
        try {
            ServiceCompat.startForeground(
                this,
                Notifications.ID_PROGRESS,
                first,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } catch (e: Exception) {
            stopSelf()
            return
        }
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GlassFiles:transfer").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }

        collector = scope.launch {
            Graph.store.jobs.collect { jobs ->
                val active = jobs.filter { it.isActive }
                if (active.isEmpty()) {
                    ServiceCompat.stopForeground(this@TransferService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    val now = System.currentTimeMillis()
                    // Re-post at most once per second, but always when the set of states changes.
                    val key = active.joinToString { "${it.id}:${it.status}" }
                    if (now - lastNotify >= 1000 || key != lastActiveKey) {
                        lastNotify = now
                        lastActiveKey = key
                        try {
                            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                            nm.notify(Notifications.ID_PROGRESS, Notifications.progress(this@TransferService, jobs))
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> Graph.store.pauseAll()
            ACTION_RESUME_ALL -> Graph.store.resumeAll()
            ACTION_CANCEL_ALL -> Graph.store.cancelAll()
        }
        return START_NOT_STICKY
    }

    /** Android 15+: data-sync foreground services have a time budget. Park the work cleanly. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Graph.store.pauseAll()
        stopSelf()
    }

    override fun onDestroy() {
        collector?.cancel()
        scope.cancel()
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_PAUSE_ALL = "com.glassfm.files.action.PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.glassfm.files.action.RESUME_ALL"
        const val ACTION_CANCEL_ALL = "com.glassfm.files.action.CANCEL_ALL"

        fun ensureRunning(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, TransferService::class.java)
                )
            } catch (_: Exception) {
                // e.g. started from the background on Android 12+: the transfer still runs while
                // the process lives; the in-app overlay shows its progress.
            }
        }
    }
}
