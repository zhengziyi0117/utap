package dev.utap

import android.app.Application

class UTapApplication : Application() {
    val capture by lazy { CaptureController(this) }
}
