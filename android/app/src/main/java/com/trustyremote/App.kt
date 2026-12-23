package com.trustyremote

import android.app.Application

class App : Application() {
    /** Lives as long as the process, so turning dark or opening again does not touch a connection. */
    lateinit var remotes: Remotes
        private set

    override fun onCreate() {
        super.onCreate()
        remotes = Remotes(this)
    }
}
