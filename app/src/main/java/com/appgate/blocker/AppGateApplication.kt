package com.appgate.blocker

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

class AppGateApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val store = BlockedAppsStore(this)
        AppCompatDelegate.setDefaultNightMode(store.themeMode.nightMode)
    }
}
