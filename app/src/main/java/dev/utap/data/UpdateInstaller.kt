package dev.utap.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

class UpdateFileProvider : FileProvider()

internal object UpdateInstaller {
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false)
            .readTimeout(30, TimeUnit.SECONDS).callTimeout(20, TimeUnit.MINUTES).build()
    }
    private val downloadLock = Mutex()

    private fun destination(context: Context, release: UpdateRelease): File {
        require(release.url == UpdateCatalog.apkUrl(release.version)) { "安装包来源无效" }
        require(release.size in 1..UpdateCatalog.MAX_APK_BYTES) { "安装包大小无效" }
        require(release.sha256.matches(Regex("[0-9a-f]{64}"))) { "安装包校验值无效" }
        return File(context.cacheDir, "updates/${release.sha256}.apk")
    }

    // Progress runs on IO. Reserve 100% for the verified, installable file.
    suspend fun download(context: Context, release: UpdateRelease, onPercent: suspend (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            downloadLock.withLock {
                val apk = destination(context, release)
                val dir = checkNotNull(apk.parentFile)
                check(dir.isDirectory || dir.mkdirs()) { "无法创建更新目录" }
                check(dir.listFiles()?.all { it.delete() } == true) { "无法清理旧安装包" }
                val pending = File(dir, "pending.apk")
                try {
                    onPercent(0)
                    fetch(release, pending, onPercent)
                    verifyArchive(context, pending, release.version)
                    ensureActive()
                    check(pending.renameTo(apk)) { "保存安装包失败" }
                    onPercent(100)
                    apk
                } finally {
                    pending.delete()
                }
            }
        }

    internal fun redirect(location: String?): HttpUrl {
        val url = location?.toHttpUrlOrNull()
        require(url != null && url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            url.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com")
        ) { "安装包重定向地址无效" }
        return url
    }

    private suspend fun fetch(release: UpdateRelease, file: File, onPercent: suspend (Int) -> Unit) {
        var url = release.url.toHttpUrl()
        repeat(3) {
            coroutineContext.ensureActive()
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
            client.newCall(request).execute().use { response ->
                if (response.isRedirect) {
                    url = redirect(response.header("Location"))
                } else {
                    check(response.code == 200) { "下载失败，HTTP ${response.code}" }
                    val body = response.body ?: error("未收到安装包")
                    check(body.contentLength() == -1L || body.contentLength() == release.size) { "安装包大小不符" }
                    file.outputStream().use { copyVerified(body.byteStream(), it, release, onPercent) }
                    return
                }
            }
        }
        error("安装包下载重定向次数过多")
    }

    internal suspend fun copyVerified(
        input: InputStream, output: OutputStream, release: UpdateRelease, onPercent: suspend (Int) -> Unit,
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        var progress = 0
        while (true) {
            coroutineContext.ensureActive()
            val n = input.read(buffer)
            if (n == -1) break
            total += n
            check(total <= release.size) { "安装包超出预期大小" }
            output.write(buffer, 0, n)
            digest.update(buffer, 0, n)
            val percent = (total * 100 / release.size).toInt().coerceAtMost(99)
            if (percent != progress) {
                progress = percent
                onPercent(percent)
            }
        }
        check(total == release.size) { "安装包下载不完整" }
        check(digest.digest().toByteString().hex() == release.sha256) { "安装包 SHA-256 校验失败" }
    }

    @Suppress("DEPRECATION")
    private fun verifyArchive(context: Context, apk: File, version: String) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val candidate = pm.getPackageArchiveInfo(apk.path, flags) ?: error("无法验证 APK 文件")
        val installed = pm.getPackageInfo(context.packageName, flags)
        check(candidate.packageName == context.packageName) { "安装包包名不匹配" }
        check(candidate.versionName == version) { "安装包版本与发布信息不一致" }
        check(candidate.longVersionCode > installed.longVersionCode) { "安装包版本号未递增，无法覆盖安装" }
        val signers = installed.signingInfo?.apkContentsSigners?.toSet()
        check(!signers.isNullOrEmpty() && candidate.signingInfo?.apkContentsSigners?.toSet() == signers) {
            "安装包签名与当前应用不一致，无法覆盖安装"
        }
    }

    fun install(context: Context, apk: File, release: UpdateRelease) {
        check(apk == destination(context, release) && apk.isFile && apk.length() == release.size) { "安装包已失效，请重新下载" }
        check(context.packageManager.canRequestPackageInstalls()) { "请先允许 uTap 安装应用" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
