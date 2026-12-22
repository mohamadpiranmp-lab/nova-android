package com.nova.app

import android.app.Application
import com.nova.app.worker.GuardScheduler

class NovaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        GuardScheduler.ensureScheduled(this)
    }
}
