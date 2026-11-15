package dev.netguard

import android.app.Application

class NetGuardApplication : Application() {
    val capture by lazy { CaptureController(this) }
}
