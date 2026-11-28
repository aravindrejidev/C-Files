package com.glassfm.files.storage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.core.content.ContextCompat
import com.glassfm.files.fs.Location
import com.glassfm.files.fs.SafOps
import java.io.File

enum class RootKind { Internal, Removable, SafTree }

data class StorageRoot(
    val id: String,
    val label: String,
    val kind: RootKind,
    val location: Location,
    val totalBytes: Long,
    val freeBytes: Long,
    val detail: String
)

/** Finds internal storage, mounted USB/SD volumes and SAF trees the user granted earlier. */
object StorageRoots {

    fun detect(context: Context): List<StorageRoot> {
        val out = ArrayList<StorageRoot>()

        val internal = Environment.getExternalStorageDirectory()
        val (iTotal, iFree) = space(internal.absolutePath)
        out.add(
            StorageRoot(
                id = "internal",
                label = "Internal storage",
                kind = RootKind.Internal,
                location = Location.Fs(internal.absolutePath),
                totalBytes = iTotal,
                freeBytes = iFree,
                detail = internal.absolutePath
            )
        )

        // Removable volumes (USB OTG pendrive, SD card): index 0 is always the primary volume.
        try {
            val dirs = context.getExternalFilesDirs(null)
            for ((i, d) in dirs.withIndex()) {
                if (i == 0 || d == null) continue
                val root = volumeRoot(d) ?: continue
                if (Environment.getExternalStorageState(d) != Environment.MEDIA_MOUNTED) continue
                val (total, free) = space(root.absolutePath)
                out.add(
                    StorageRoot(
                        id = "vol:" + root.absolutePath,
                        label = volumeLabel(context, root),
                        kind = RootKind.Removable,
                        location = Location.Fs(root.absolutePath),
                        totalBytes = total,
                        freeBytes = free,
                        detail = root.absolutePath
                    )
                )
            }
        } catch (_: Exception) {
        }

        // Storage the user granted through the system picker (needed to WRITE to USB on older Android).
        try {
            val resolver = context.contentResolver
            for (p in resolver.persistedUriPermissions) {
                if (!p.isReadPermission || !p.isWritePermission) continue
                val uri = p.uri
                if (uri.pathSegments.firstOrNull() != "tree") continue
                val docId = SafOps.rootDocId(uri)
                val name = SafOps.displayName(resolver, uri, docId) ?: "Storage"
                out.add(
                    StorageRoot(
                        id = "saf:$uri",
                        label = "$name (SAF)",
                        kind = RootKind.SafTree,
                        location = Location.Saf(uri, docId, name),
                        totalBytes = -1,
                        freeBytes = -1,
                        detail = "Access granted through Android's file picker"
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun volumeRoot(appDir: File): File? {
        val p = appDir.absolutePath
        val i = p.indexOf("/Android/data")
        return if (i > 0) File(p.substring(0, i)) else null
    }

    private fun volumeLabel(context: Context, root: File): String {
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                val sm = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
                val desc = sm.getStorageVolume(root)?.getDescription(context)
                if (!desc.isNullOrBlank()) return desc
            } catch (_: Exception) {
            }
        }
        return "USB / SD card"
    }

    private fun space(path: String): Pair<Long, Long> =
        try {
            val st = StatFs(path)
            st.totalBytes to st.availableBytes
        } catch (_: Exception) {
            -1L to -1L
        }
}

/**
 * Watches for storage being mounted / removed. A "mounted" event also wakes transfers that
 * were parked because their USB stick disappeared.
 */
class StorageWatcher(
    private val context: Context,
    private val onChange: (mounted: Boolean) -> Unit
) {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            val mounted = intent?.action == Intent.ACTION_MEDIA_MOUNTED
            onChange(mounted)
        }
    }
    private var started = false

    fun start() {
        if (started) return
        started = true
        val media = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addDataScheme("file")
        }
        val usb = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        // These are protected system broadcasts, so RECEIVER_EXPORTED is safe.
        ContextCompat.registerReceiver(context, receiver, media, ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(context, receiver, usb, ContextCompat.RECEIVER_EXPORTED)
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
    }
}
