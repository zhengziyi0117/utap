package dev.utap

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat

class CaptureService : Service() {
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    private fun buildNotification(count: Int, targetLabel: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val clear = PendingIntent.getService(this, 2, Intent(this, CaptureService::class.java).setAction(ACTION_CLEAR), PendingIntent.FLAG_IMMUTABLE)
        val title = if (targetLabel.isBlank()) "uTap · 抓包中" else "uTap · $targetLabel"
        val subtitle = "已捕获 $count 条 TLS 明文，点击返回查看"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(dev.utap.R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "清空", clear)
            .addAction(0, "停止抓包", stop)
            .build()
    }

    @android.annotation.SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "网络抓包", NotificationManager.IMPORTANCE_LOW))
        val controller = (application as UTapApplication).capture
        val state = controller.state.value
        val notification = buildNotification(state.packets.size, state.config.targetLabel.ifBlank { state.config.targetPackage })
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, notification)
        wakeLock = getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "uTap:Capture")
            .apply { setReferenceCounted(false); acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val capture = (application as UTapApplication).capture
        when (intent?.action) {
            ACTION_STOP -> capture.stop()
            ACTION_CLEAR -> capture.clear()
            ACTION_UPDATE -> {
                val count = intent.getIntExtra(EXTRA_COUNT, capture.state.value.packets.size)
                val target = intent.getStringExtra(EXTRA_TARGET).orEmpty()
                getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIFICATION_ID, buildNotification(count, target))
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        (application as UTapApplication).capture.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "STOP"
        const val ACTION_CLEAR = "CLEAR"
        const val ACTION_UPDATE = "UPDATE"
        const val EXTRA_COUNT = "count"
        const val EXTRA_TARGET = "target"

        fun updateNotification(context: Context, count: Int, targetLabel: String) {
            val intent = Intent(context, CaptureService::class.java)
                .setAction(ACTION_UPDATE)
                .putExtra(EXTRA_COUNT, count)
                .putExtra(EXTRA_TARGET, targetLabel)
            runCatching { context.startService(intent) }
        }
    }
}
