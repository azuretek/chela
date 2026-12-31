package com.azuretek.claw.android

import android.app.Application

/**
 * The process's start, for the one thing that must happen before any screen: Firebase,
 * configured from build settings ([Push.configure]), so a sealed notice that wakes the
 * process in the background is delivered to [PushService] even when no activity has
 * run yet. A build without the Firebase config configures nothing.
 */
class NucleoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Push.configure(this)
    }
}
