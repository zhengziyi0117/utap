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
    var message by mutableStateOf("")
        private set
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
        message = ""
        dismissPrompt()
    }

    fun check(manual: Boolean = true) {
        if (busy) return
        val now = System.currentTimeMillis()
        if (!manual && !shouldCheckUpdates(automatic, prefs.getLong("attempt", 0), now)) return
        prefs.edit { putLong("attempt", now) }
        checking = true
        message = ""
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
                        val raw = response.body?.string() ?: error("未收到版本信息")
                        UpdateCatalog.select(if (stable) "[$raw]" else raw, channel, BuildConfig.VERSION_NAME)
                    }
                }
                if (selected != available) apk = null
                available = selected
                if (selected == null) message = "当前渠道暂无更新"
                else if (!manual && automatic) prompt = selected.version
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = if (e is IllegalStateException) "检查失败，${e.message}" else "检查失败，请稍后重试"
            } finally {
                checking = false
            }
        }
    }

    fun download() {
        val release = available ?: return
        if (busy) return
        progress = 0
        message = ""
        viewModelScope.launch {
            try {
                apk = UpdateInstaller.download(getApplication(), release) {
                    withContext(Dispatchers.Main) { progress = it }
                }
                message = "安装包已校验"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = if (e is IllegalStateException || e is IllegalArgumentException) e.message.orEmpty()
                    else "下载失败，请检查网络或可用空间后重试"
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
            message = if (e is IllegalStateException) e.message.orEmpty() else "无法打开系统安装程序，请重试"
        }
    }
}
