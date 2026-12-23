package org.softether.android

import android.app.Application

class MirrorGuardApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ReleaseAnalysisGuard.check()
    }
}
