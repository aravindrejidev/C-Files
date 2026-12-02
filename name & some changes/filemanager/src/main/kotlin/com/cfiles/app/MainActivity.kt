package com.cfiles.app

import android.Manifest
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.cfiles.app.ui.FileManagerRoot
import com.cfiles.app.ui.HostActions

/**
 * Single activity. Holds no state of its own: everything lives in [Graph.browser] so rotation,
 * "Don't keep activities" and returning from the notification all keep the current folder.
 */
class MainActivity : ComponentActivity(), HostActions {

    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onTreePicked(uri)
    }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val askLegacyStorage =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { updateAccess() }
    private val askMedia =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            updateAccess()
            if (!mediaGranted()) {
                Graph.browser.toast("Photos and videos are blocked. Allow them in Settings > Permissions.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        val controller = Graph.browser
        val tv = isTelevision()
        updateAccess()
        setContent { FileManagerRoot(controller, this, tv) }

        if (!Graph.engineReady) {
            val why = com.cfiles.app.core.NativeCore.loadError?.message ?: "unknown reason"
            controller.toast("Native engine could not start: $why")
        }
        requestNotificationsOnce()
    }

    override fun onResume() {
        super.onResume()
        updateAccess()
        Graph.browser.refreshRoots()
    }

    // ------------------------------------------------------------------ HostActions

    override fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            val appSpecific = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            try {
                startActivity(appSpecific)
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (_: Exception) {
                    Graph.browser.toast(
                        "Open Settings > Apps > C-Files > Permissions and allow 'All files access'. " +
                            "Or use the Android file picker."
                    )
                }
            }
        } else {
            askLegacyStorage.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    override fun requestMediaAccess() {
        val perms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        askMedia.launch(perms)
    }

    override fun openAppSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            Graph.browser.toast("Open Android Settings > Apps > C-Files.")
        }
    }

    override fun openUri(uri: Uri, mime: String) {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(view)
        } catch (_: Exception) {
            Graph.browser.toast("No app found to open this file")
        }
    }

    override fun addSafStorage() {
        try {
            pickTree.launch(null)
        } catch (_: ActivityNotFoundException) {
            Graph.browser.toast("This device has no Android file picker (DocumentsUI).")
        }
    }

    override fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ------------------------------------------------------------------ internals

    private fun requestNotificationsOnce() {
        if (!Graph.prefs.askedNotifications) {
            Graph.prefs.askedNotifications = true
            requestNotifications()
        }
    }

    private fun onTreePicked(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            Graph.browser.refreshRoots()
            Graph.browser.toast("Storage added")
        } catch (e: SecurityException) {
            Graph.browser.toast("Android did not grant write access to that location. Pick a folder inside the drive.")
        }
    }

    private fun updateAccess() {
        val ok = if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
        Graph.browser.setPermissions(
            files = ok,
            media = mediaGranted(),
            notifications = NotificationManagerCompat.from(this).areNotificationsEnabled()
        )
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /** Photos / videos for the Gallery tab: READ_MEDIA_* on Android 13+, READ_EXTERNAL_STORAGE before. */
    private fun mediaGranted(): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun isTelevision(): Boolean {
        val ui = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        return ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }
}
