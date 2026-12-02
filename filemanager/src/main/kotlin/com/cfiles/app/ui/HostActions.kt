package com.cfiles.app.ui

import android.net.Uri

/** Things only an Activity can do (permission screens, system pickers). Implemented by MainActivity. */
interface HostActions {
    fun requestAllFilesAccess()
    fun requestMediaAccess()
    fun addSafStorage()
    fun requestNotifications()

    /** Opens the system page of this app (permissions, storage, ...). */
    fun openAppSettings()

    /** Hands a photo / video to whichever app the user has for it. */
    fun openUri(uri: Uri, mime: String)
}
