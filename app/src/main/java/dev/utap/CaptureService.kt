package dev.utap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import dev.utap.data.CaptureState

class CaptureService : Service() {
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private val startedAtMs = System.currentTimeMillis()
    private val vendor = CaptureLiveIsland.detectVendor()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val name = AppLocaleManager.localizedContext(this).getString(R.string.notification_channel_name)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, name, NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
    }

    private fun buildNotification(count: Int, totalBytes: Long, targetLabel: String, starting: Boolean = false): Notification {
        val loc = AppLocaleManager.localizedContext(this)
        AppLocaleManager.syncProcessLocale(this)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val clear = PendingIntent.getService(this, 2, Intent(this, CaptureService::class.java).setAction(ACTION_CLEAR), PendingIntent.FLAG_IMMUTABLE)
        val (title, subtitle, chipText) = CaptureLiveIsland.notificationText(count, totalBytes, targetLabel, starting)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_utap_mark)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setWhen(startedAtMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .addAction(Notification.Action.Builder(null, loc.getString(R.string.action_clear), clear).build())
            .addAction(Notification.Action.Builder(null, loc.getString(R.string.action_stop_capture), stop).build())
            .apply {
                if (Build.VERSION.SDK_INT >= 36) {
                    // The platform setter is public from 36.1. Its documented extra also works on 36.0.
                    extras.putBoolean("android.requestPromotedOngoing", true)
                    setShortCriticalText(chipText)
                }
                CaptureLiveIsland.applyVendorExtras(extras, vendor, title, subtitle, chipText, targetLabel, ongoing = true)
            }
            .build()
    }

    @android.annotation.SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val controller = (application as UTapApplication).capture
        val state = controller.state.value
        val notification = buildNotification(
            state.packets.size, state.packets.sumOf { it.bytes }, state.config.targetLabel.ifBlank { state.config.targetPackage },
            starting = state.status == CaptureState.STARTING,
        )
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, notification)
        wakeLock = getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "uTap:Capture")
            .apply { setReferenceCounted(false); acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val capture = (application as UTapApplication).capture
        val status = capture.state.value.status
        if (status != CaptureState.STARTING && status != CaptureState.RUNNING) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> capture.stop()
            ACTION_CLEAR -> capture.clear()
            ACTION_UPDATE -> {
                ensureChannel()
                val count = intent.getIntExtra(EXTRA_COUNT, capture.state.value.packets.size)
                val totalBytes = intent.getLongExtra(EXTRA_BYTES, 0L)
                val target = intent.getStringExtra(EXTRA_TARGET).orEmpty()
                getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIFICATION_ID, buildNotification(count, totalBytes, target, starting = status == CaptureState.STARTING))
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
        private const val CHANNEL_ID = "capture_live"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "STOP"
        const val ACTION_CLEAR = "CLEAR"
        const val ACTION_UPDATE = "UPDATE"
        const val EXTRA_COUNT = "count"
        const val EXTRA_BYTES = "bytes"
        const val EXTRA_TARGET = "target"

        fun updateNotification(context: Context, count: Int, totalBytes: Long, targetLabel: String): Boolean {
            val intent = Intent(context, CaptureService::class.java)
                .setAction(ACTION_UPDATE)
                .putExtra(EXTRA_COUNT, count)
                .putExtra(EXTRA_BYTES, totalBytes)
                .putExtra(EXTRA_TARGET, targetLabel)
            return runCatching { context.startService(intent) != null }.getOrDefault(false)
        }
    }
}
