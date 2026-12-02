package com.cfiles.app.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.cfiles.app.Format
import com.cfiles.app.MainActivity
import com.cfiles.app.R
import com.cfiles.app.core.JobStatus
import com.cfiles.app.core.TransferPhase

object Notifications {
    const val CHANNEL_PROGRESS = "transfers"
    const val CHANNEL_RESULT = "transfer_results"
    const val ID_PROGRESS = 4201

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PROGRESS,
                "Copy and move progress",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Progress of running copy and move operations" }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_RESULT,
                "Copy and move results",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Finished, failed or paused copy and move operations" }
        )
    }

    private fun openAppIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun serviceAction(context: Context, action: String, req: Int): PendingIntent =
        PendingIntent.getService(
            context,
            req,
            Intent(context, TransferService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    fun progress(context: Context, jobs: List<TransferUi>): Notification {
        val active = jobs.filter { it.isActive }
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(context))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)

        if (active.isEmpty()) {
            return builder.setContentTitle("C-Files").setContentText("Idle").build()
        }
        val main = active.first()
        val title = if (active.size == 1) main.title else "${active.size} operations"
        val allPaused = active.all { it.status == JobStatus.Paused }
        builder.setContentTitle(title)
        builder.setContentText(statusLine(main))
        if (main.status == JobStatus.Running || main.status == JobStatus.Scanning) {
            val pct = (main.fraction * 1000).toInt()
            builder.setProgress(1000, pct, main.status == JobStatus.Scanning && main.bytesTotal == 0L)
        } else if (main.status == JobStatus.WaitingDevice) {
            builder.setProgress(0, 0, true)
        }
        if (allPaused) {
            builder.addAction(0, "Resume", serviceAction(context, TransferService.ACTION_RESUME_ALL, 1))
        } else {
            builder.addAction(0, "Pause", serviceAction(context, TransferService.ACTION_PAUSE_ALL, 2))
        }
        builder.addAction(0, "Cancel", serviceAction(context, TransferService.ACTION_CANCEL_ALL, 3))
        return builder.build()
    }

    fun statusLine(j: TransferUi): String = when (j.status) {
        JobStatus.Queued -> "Waiting in queue"
        JobStatus.Scanning -> "Preparing... ${j.filesTotal} files found"
        JobStatus.Running -> {
            val verb = if (j.phase == TransferPhase.Verifying) "Verifying" else if (j.kind.id == 1) "Moving" else "Copying"
            buildString {
                append(verb).append(" ").append((j.fraction * 100).toInt()).append("%")
                val sp = Format.speed(j.speedBps)
                if (sp.isNotEmpty()) append(" - ").append(sp)
                val eta = j.etaSeconds
                if (eta >= 0) append(" - ").append(Format.eta(eta))
            }
        }
        JobStatus.Paused -> "Paused"
        JobStatus.WaitingDevice -> "Storage disconnected - waiting (${j.retryAttempt}/${j.retryMax})"
        JobStatus.Completed -> "Done"
        JobStatus.CompletedWithErrors -> "Finished with ${j.failedFiles} error(s)"
        JobStatus.Failed -> "Failed"
        JobStatus.Cancelled -> "Cancelled"
    }

    /** One-off notification when a transfer ends or gets parked while the app may be in the background. */
    fun postResult(context: Context, job: TransferUi) {
        val text = when {
            job.status == JobStatus.Completed -> if (job.kind.id == 1) "Move complete" else "Copy complete"
            job.status == JobStatus.CompletedWithErrors -> "Finished with ${job.failedFiles} error(s)"
            job.status == JobStatus.Failed -> "Failed" + if (job.message.isNotEmpty()) ": ${job.message}" else ""
            job.status == JobStatus.Paused -> "Paused - reconnect the storage to continue"
            else -> return
        }
        try {
            val n = NotificationCompat.Builder(context, CHANNEL_RESULT)
                .setSmallIcon(R.drawable.ic_stat_transfer)
                .setContentTitle(job.title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent(context))
                .build()
            NotificationManagerCompat.from(context).notify((job.id % 100000).toInt() + 5000, n)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted
        }
    }
}
