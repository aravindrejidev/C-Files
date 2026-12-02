package com.cfiles.app

import android.app.Application

class FileManagerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Graph.init(this)
    }
}
