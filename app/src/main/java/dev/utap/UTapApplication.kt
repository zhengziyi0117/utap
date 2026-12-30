package dev.utap

import android.app.Application
import android.content.Context
import android.content.res.Configuration

class UTapApplication : Application() {
    val capture by lazy { CaptureController(this) }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(base))
    }

    override fun onCreate() {
        super.onCreate()
        AppLocaleManager.syncProcessLocale(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLocaleManager.syncProcessLocale(this)
    }
}
