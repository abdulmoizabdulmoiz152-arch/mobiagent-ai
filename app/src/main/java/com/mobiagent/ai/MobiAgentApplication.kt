package com.mobiagent.ai

import android.app.Application

class MobiAgentApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Dependency graph and logging redaction wired here in a capable build environment.
    }
}