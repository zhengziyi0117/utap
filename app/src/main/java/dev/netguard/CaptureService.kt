package dev.netguard

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat

class CaptureService : Service() {
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    @android.annotation.SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("capture", "网络抓包", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, "capture")
            .setSmallIcon(dev.netguard.R.drawable.ic_launcher).setContentTitle("NetGuard 正在抓包")
            .setContentText("eCapture 正在捕获 TLS 明文，点击返回查看")
            .setContentIntent(open).setOngoing(true).addAction(0, "停止抓包", stop).build()
        if(android.os.Build.VERSION.SDK_INT >= 34) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, notification)
        wakeLock = getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "NetGuard:Capture")
            .apply { setReferenceCounted(false); acquire() }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(intent?.action == "STOP") (application as NetGuardApplication).capture.stop()
        return START_NOT_STICKY
    }
    override fun onDestroy() { wakeLock?.let { if(it.isHeld) it.release() }; wakeLock = null; (application as NetGuardApplication).capture.stop(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
