package dev.utap

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import dev.utap.data.AppI18n
import dev.utap.data.formatBytes
import org.json.JSONObject
import java.util.Locale

enum class IslandVendor { STANDARD_LIVE_UPDATE, HYPEROS, FLYME, COLOROS, ORIGINOS }

object CaptureLiveIsland {
    private const val FOCUS_ICON = "miui.focus.pic_utap"
    private val brandSeparator = Regex("[^a-z0-9]+")

    fun detectVendor(manufacturer: String = Build.MANUFACTURER, brand: String = Build.BRAND): IslandVendor {
        for (name in brandSeparator.split("$manufacturer $brand".lowercase(Locale.ROOT))) {
            when (name) {
                "xiaomi", "redmi", "poco" -> return IslandVendor.HYPEROS
                "meizu" -> return IslandVendor.FLYME
                "oppo", "oneplus", "realme" -> return IslandVendor.COLOROS
                "vivo", "iqoo" -> return IslandVendor.ORIGINOS
            }
        }
        return IslandVendor.STANDARD_LIVE_UPDATE
    }

    fun shortChipText(count: Int): String = when {
        count <= 0 -> AppI18n.captureLiveChip()
        count < 1000 -> AppI18n.captureCountChip(count)
        count < 10_000 -> String.format(Locale.US, "%.1fk", count / 1000.0)
        count < 1_000_000_000 -> "${count / 1000}k"
        else -> "${count / 1_000_000}M"
    }

    data class NotificationText(val title: String, val content: String, val chip: String)

    fun notificationText(count: Int, totalBytes: Long, targetLabel: String, starting: Boolean): NotificationText {
        val title = "uTap · ${targetLabel.ifBlank { AppI18n.captureNotificationDefaultTitle() }}"
        if (starting) return NotificationText(title, AppI18n.captureAttachingProbes(), AppI18n.captureAttachingChip())
        return NotificationText(title, AppI18n.captureNotificationSummary(count, formatBytes(totalBytes)), shortChipText(count))
    }

    private fun ticker(title: String, chipText: String) = "$title · $chipText"

    fun buildHyperOsFocusParam(title: String, content: String, chipText: String, targetLabel: String): String {
        val picture = JSONObject().put("type", 1).put("pic", FOCUS_ICON)
        val text = JSONObject()
            .put("frontTitle", targetLabel.ifBlank { AppI18n.allApps() })
            .put("title", chipText)
            .put("content", content)
        val imageText = JSONObject().put("type", 1).put("picInfo", picture).put("textInfo", text)
        val island = JSONObject()
            .put("islandProperty", 1)
            .put("bigIslandArea", JSONObject().put("imageTextInfoLeft", imageText))
            .put("smallIslandArea", JSONObject().put("picInfo", picture))
        val params = JSONObject()
            .put("protocol", 1)
            .put("business", "capture")
            .put("updatable", true)
            .put("reopen", "reopen")
            .put("ticker", ticker(title, chipText))
            .put("aodTitle", ticker(title, chipText))
            .put("baseInfo", JSONObject().put("type", 2).put("title", title).put("content", content))
            .put("param_island", island)
        return JSONObject().put("param_v2", params).toString()
    }

    fun applyVendorExtras(
        extras: Bundle, vendor: IslandVendor, title: String, content: String,
        chipText: String, targetLabel: String, ongoing: Boolean,
    ) {
        when (vendor) {
            IslandVendor.HYPEROS -> {
                extras.putString("miui.focus.param", buildHyperOsFocusParam(title, content, chipText, targetLabel))
                extras.putString("miui.focus.ticker", ticker(title, chipText))
                extras.putBundle("miui.focus.pics", Bundle().apply {
                    putParcelable(FOCUS_ICON, Icon.createWithResource(BuildConfig.APPLICATION_ID, R.drawable.ic_launcher))
                })
            }
            IslandVendor.FLYME -> {
                extras.putBoolean("is_live", ongoing)
                extras.putInt("notification.live.operation", if (ongoing) 0 else 2)
                extras.putBundle("notification.live.capsule", Bundle().apply {
                    putInt("notification.live.capsule.status", 1)
                    putString("notification.live.capsule.content", chipText)
                })
            }
            IslandVendor.COLOROS, IslandVendor.ORIGINOS, IslandVendor.STANDARD_LIVE_UPDATE -> Unit
        }
    }

    fun canPostPromoted(context: Context): Boolean? {
        if (Build.VERSION.SDK_INT < 36) return null
        return try {
            context.getSystemService(NotificationManager::class.java)?.canPostPromotedNotifications()
        } catch (_: SecurityException) {
            null
        }
    }

    fun openLiveNotificationSettings(context: Context) {
        fun open(action: String): Boolean = try {
            context.startActivity(Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }

        if (Build.VERSION.SDK_INT >= 36 && open(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)) return
        if (!open(Settings.ACTION_APP_NOTIFICATION_SETTINGS)) {
            Toast.makeText(context, context.getString(R.string.live_notification_open_settings_toast), Toast.LENGTH_SHORT).show()
        }
    }
}
