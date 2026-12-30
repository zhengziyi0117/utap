package dev.utap

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.*
import dev.utap.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

internal fun shouldCheckUpdates(enabled: Boolean, lastAttempt: Long, now: Long): Boolean =
    enabled && (lastAttempt <= 0 || now < lastAttempt || now - lastAttempt >= TimeUnit.DAYS.toMillis(1))

internal class UpdateViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val client by lazy { OkHttpClient.Builder().followRedirects(false).callTimeout(20, TimeUnit.SECONDS).build() }
    var channel by mutableStateOf(UpdateChannel.entries.find { it.name == prefs.getString("channel", null) }
        ?: UpdateChannel.defaultFor(BuildConfig.VERSION_NAME))
        private set
    var automatic by mutableStateOf(prefs.getBoolean("automatic", true))
        private set
    var checking by mutableStateOf(false)
        private set
    var progress by mutableStateOf<Int?>(null)
        private set
    var available by mutableStateOf<UpdateRelease?>(null)
        private set
    var apk by mutableStateOf<File?>(null)
        private set
    var upToDate by mutableStateOf(false)
        private set
    private var failure by mutableStateOf<Pair<AppLang, String>?>(null)
    val errorText get() = failure?.takeIf { it.first == AppI18n.current }?.second
    var prompt by mutableStateOf<String?>(null)
        private set
    val busy get() = checking || progress != null

    fun dismissPrompt() { prompt = null }

    fun changeAutomatic(enabled: Boolean) {
        automatic = enabled
        prefs.edit { putBoolean("automatic", enabled) }
        if (!enabled) dismissPrompt()
    }

    fun changeChannel(value: UpdateChannel) {
        if (busy || channel == value) return
        channel = value
        prefs.edit { putString("channel", value.name); remove("attempt") }
        available = null
        apk = null
        failure = null
        upToDate = false
        dismissPrompt()
    }

    fun check(manual: Boolean = true) {
        if (busy) return
        val now = System.currentTimeMillis()
        if (!manual && !shouldCheckUpdates(automatic, prefs.getLong("attempt", 0), now)) return
        prefs.edit { putLong("attempt", now) }
        checking = true
        failure = null
        upToDate = false
        dismissPrompt()
        viewModelScope.launch {
            try {
                val selected = withContext(Dispatchers.IO) {
                    val stable = channel == UpdateChannel.STABLE
                    val request = Request.Builder()
                        .url(UpdateCatalog.RELEASES_API + if (stable) "/latest" else "?per_page=30")
                        .header("Accept", "application/vnd.github+json").build()
                    client.newCall(request).execute().use { response ->
                        kotlin.check(response.isSuccessful) { "GitHub HTTP ${response.code}" }
                        val raw = response.body?.string() ?: error(AppI18n.pick("No release information received", "未收到版本信息", "未收到版本資訊", "バージョン情報を受信できませんでした"))
                        UpdateCatalog.select(if (stable) "[$raw]" else raw, channel, BuildConfig.VERSION_NAME)
                    }
                }
                if (selected != available) apk = null
                available = selected
                upToDate = selected == null
                if (!manual && automatic) prompt = selected?.version
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = AppI18n.current to if (e is IllegalStateException) AppI18n.pick(
                    "Update check failed. ${e.message}", "检查失败，${e.message}",
                    "檢查失敗，${e.message}", "確認に失敗しました。${e.message}",
                ) else AppI18n.pick(
                    "Could not check for updates. Try again later.", "检查失败，请稍后重试",
                    "檢查失敗，請稍後再試", "確認に失敗しました。後でもう一度お試しください",
                )
            } finally {
                checking = false
            }
        }
    }

    fun download() {
        val release = available ?: return
        if (busy) return
        progress = 0
        failure = null
        upToDate = false
        viewModelScope.launch {
            try {
                apk = UpdateInstaller.download(getApplication(), release) {
                    withContext(Dispatchers.Main) { progress = it }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = AppI18n.current to if (e is IllegalStateException || e is IllegalArgumentException) e.message.orEmpty()
                    else AppI18n.pick(
                        "Download failed. Check your network and free space, then try again.", "下载失败，请检查网络或可用空间后重试",
                        "下載失敗，請檢查網路或可用空間後再試", "ダウンロードに失敗しました。通信と空き容量を確認して再試行してください",
                    )
            } finally {
                progress = null
            }
        }
    }

    fun install(context: Context) {
        val file = apk ?: return
        val release = available ?: return
        if (busy) return
        try {
            UpdateInstaller.install(context, file, release)
        } catch (e: Exception) {
            if (!file.isFile) apk = null
            failure = AppI18n.current to if (e is IllegalStateException) e.message.orEmpty() else AppI18n.pick(
                "Cannot open the system installer. Try again.", "无法打开系统安装程序，请重试",
                "無法開啟系統安裝程式，請再試一次", "システムのインストーラを開けません。もう一度お試しください",
            )
        }
    }
}
