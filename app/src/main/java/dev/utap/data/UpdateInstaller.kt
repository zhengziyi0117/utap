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
        require(release.url == UpdateCatalog.apkUrl(release.version)) { AppI18n.pick("Invalid APK source", "安装包来源无效", "安裝檔來源無效", "APK の取得元が無効です") }
        require(release.size in 1..UpdateCatalog.MAX_APK_BYTES) { AppI18n.pick("Invalid APK size", "安装包大小无效", "安裝檔大小無效", "APK のサイズが無効です") }
        require(release.sha256.matches(Regex("[0-9a-f]{64}"))) { AppI18n.pick("Invalid APK checksum", "安装包校验值无效", "安裝檔校驗碼無效", "APK のチェックサムが無効です") }
        return File(context.cacheDir, "updates/${release.sha256}.apk")
    }

    // Progress runs on IO. Reserve 100% for the verified, installable file.
    suspend fun download(context: Context, release: UpdateRelease, onPercent: suspend (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            downloadLock.withLock {
                val apk = destination(context, release)
                val dir = checkNotNull(apk.parentFile)
                check(dir.isDirectory || dir.mkdirs()) { AppI18n.pick("Cannot create the update folder", "无法创建更新目录", "無法建立更新資料夾", "更新用フォルダを作成できません") }
                check(dir.listFiles()?.all { it.delete() } == true) { AppI18n.pick("Cannot remove the previous APK", "无法清理旧安装包", "無法清除舊安裝檔", "以前の APK を削除できません") }
                val pending = File(dir, "pending.apk")
                try {
                    onPercent(0)
                    fetch(release, pending, onPercent)
                    verifyArchive(context, pending, release.version)
                    ensureActive()
                    check(pending.renameTo(apk)) { AppI18n.pick("Could not save the APK", "保存安装包失败", "無法儲存安裝檔", "APK を保存できませんでした") }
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
        ) { AppI18n.pick("Invalid APK redirect URL", "安装包重定向地址无效", "安裝檔重新導向網址無效", "APK の転送先 URL が無効です") }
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
                    check(response.code == 200) { AppI18n.pick(
                        "Download failed (HTTP ${response.code})", "下载失败，HTTP ${response.code}",
                        "下載失敗，HTTP ${response.code}", "ダウンロードに失敗しました（HTTP ${response.code}）",
                    ) }
                    val body = response.body ?: error(AppI18n.pick("No APK received", "未收到安装包", "未收到安裝檔", "APK を受信できませんでした"))
                    check(body.contentLength() == -1L || body.contentLength() == release.size) { AppI18n.pick("APK size mismatch", "安装包大小不符", "安裝檔大小不符", "APK のサイズが一致しません") }
                    file.outputStream().use { copyVerified(body.byteStream(), it, release, onPercent) }
                    return
                }
            }
        }
        error(AppI18n.pick(
            "Too many redirects while downloading the APK", "安装包下载重定向次数过多",
            "下載安裝檔時重新導向次數過多", "APK のダウンロード中にリダイレクトが多すぎました",
        ))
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
            check(total <= release.size) { AppI18n.pick("APK exceeds the expected size", "安装包超出预期大小", "安裝檔超過預期大小", "APK が想定サイズを超えました") }
            output.write(buffer, 0, n)
            digest.update(buffer, 0, n)
            val percent = (total * 100 / release.size).toInt().coerceAtMost(99)
            if (percent != progress) {
                progress = percent
                onPercent(percent)
            }
        }
        check(total == release.size) { AppI18n.pick("Incomplete APK download", "安装包下载不完整", "安裝檔下載不完整", "APK のダウンロードが完了していません") }
        check(digest.digest().toByteString().hex() == release.sha256) { AppI18n.pick("APK SHA-256 verification failed", "安装包 SHA-256 校验失败", "安裝檔 SHA-256 驗證失敗", "APK の SHA-256 検証に失敗しました") }
    }

    @Suppress("DEPRECATION")
    private fun verifyArchive(context: Context, apk: File, version: String) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val candidate = pm.getPackageArchiveInfo(apk.path, flags) ?: error(AppI18n.pick("Cannot verify the APK", "无法验证 APK 文件", "無法驗證 APK 檔案", "APK を検証できません"))
        val installed = pm.getPackageInfo(context.packageName, flags)
        check(candidate.packageName == context.packageName) { AppI18n.pick("APK package name mismatch", "安装包包名不匹配", "安裝檔套件名稱不符", "APK のパッケージ名が一致しません") }
        check(candidate.versionName == version) { AppI18n.pick("APK version does not match the release", "安装包版本与发布信息不一致", "安裝檔版本與發佈資訊不符", "APK とリリースのバージョンが一致しません") }
        check(candidate.longVersionCode > installed.longVersionCode) { AppI18n.pick(
            "Cannot update to the same or an older version", "安装包版本号未递增，无法覆盖安装",
            "版本號未遞增，無法覆蓋安裝", "同じバージョンや古いバージョンには更新できません",
        ) }
        val signers = installed.signingInfo?.apkContentsSigners?.toSet()
        check(!signers.isNullOrEmpty() && candidate.signingInfo?.apkContentsSigners?.toSet() == signers) {
            AppI18n.pick(
                "Cannot update because the APK signature does not match the installed app", "安装包签名与当前应用不一致，无法覆盖安装",
                "安裝檔簽章與目前應用程式不符，無法覆蓋安裝", "インストール済みアプリと署名が異なるため更新できません",
            )
        }
    }

    fun install(context: Context, apk: File, release: UpdateRelease) {
        check(apk == destination(context, release) && apk.isFile && apk.length() == release.size) { AppI18n.pick("Download the APK again to continue", "安装包已失效，请重新下载", "安裝檔已失效，請重新下載", "APK が無効です。もう一度ダウンロードしてください") }
        check(context.packageManager.canRequestPackageInstalls()) { AppI18n.pick(
            "Allow uTap to install apps first", "请先允许 uTap 安装应用",
            "請先允許 uTap 安裝應用程式", "先に uTap からのインストールを許可してください",
        ) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
