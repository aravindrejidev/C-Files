package com.glassfm.files.ui

/** Things only an Activity can do (permission screens, system pickers). Implemented by MainActivity. */
interface HostActions {
    fun requestAllFilesAccess()
    fun addSafStorage()
    fun requestNotifications()
}
