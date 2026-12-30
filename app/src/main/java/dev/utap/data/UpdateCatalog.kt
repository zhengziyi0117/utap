package dev.utap.data

import androidx.annotation.StringRes
import dev.utap.R
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal enum class UpdateChannel(@get:StringRes val label: Int) {
    STABLE(R.string.update_stable_channel), PREVIEW(R.string.update_preview_channel);

    companion object {
        fun defaultFor(version: String) =
            if (parseVersion(version.removePrefix("v"))?.preview != null) PREVIEW else STABLE
    }
}

internal data class UpdateRelease(val version: String, val url: String, val sha256: String, val size: Long)

private data class Version(val major: Int, val minor: Int, val patch: Int, val preview: Int?) : Comparable<Version> {
    override fun compareTo(other: Version) = compareValuesBy(
        this, other, Version::major, Version::minor, Version::patch, { it.preview == null }, Version::preview,
    )
}

private const val NUMBER = "(0|[1-9][0-9]*)"
private val versionPattern = Regex("$NUMBER\\.$NUMBER\\.$NUMBER(?:-preview\\.$NUMBER)?")

private fun parseVersion(text: String): Version? {
    val (major, minor, patch, preview) = versionPattern.matchEntire(text)?.destructured ?: return null
    return Version(
        major.toIntOrNull() ?: return null, minor.toIntOrNull() ?: return null, patch.toIntOrNull() ?: return null,
        if (preview.isEmpty()) null else preview.toIntOrNull() ?: return null,
    )
}

internal object UpdateCatalog {
    private const val REPO = "zhengziyi0117/utap"
    const val RELEASES_API = "https://api.github.com/repos/$REPO/releases"
    const val MAX_APK_BYTES = 128L * 1024 * 1024
    private val digestPattern = Regex("sha256:([0-9a-fA-F]{64})")

    fun apkUrl(version: String): String {
        require(parseVersion(version) != null) { AppI18n.pick("Invalid update version", "更新版本号无效", "更新版本號無效", "更新バージョンが無効です") }
        return "https://github.com/$REPO/releases/download/v$version/uTap-v$version-arm64-release.apk"
    }

    fun select(raw: String, channel: UpdateChannel, currentVersion: String): UpdateRelease? {
        val input = JSONTokener(raw)
        val releases = input.nextValue()
        require(releases is JSONArray && input.nextClean() == '\u0000') { AppI18n.pick("Invalid release list", "更新列表格式错误", "更新清單格式錯誤", "リリース一覧の形式が正しくありません") }
        var newest = parseVersion(currentVersion.removePrefix("v")) ?: error(AppI18n.pick("Invalid installed version", "当前版本号无效", "目前版本號無效", "現在のバージョンが無効です"))
        var selected: JSONObject? = null
        for (i in 0 until releases.length()) {
            val release = releases.optJSONObject(i) ?: continue
            val tag = release.optString("tag_name")
            if (release.opt("draft") != false || !tag.startsWith('v')) continue
            val candidate = parseVersion(tag.drop(1)) ?: continue
            val preview = candidate.preview != null
            if (release.opt("prerelease") != preview || preview && channel == UpdateChannel.STABLE) continue
            if (candidate > newest) {
                newest = candidate
                selected = release
            }
        }
        val version = selected?.getString("tag_name")?.drop(1) ?: return null
        val url = apkUrl(version)
        val assets = selected.optJSONArray("assets") ?: JSONArray()
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            if (asset.opt("name") != url.substringAfterLast('/') || asset.opt("browser_download_url") != url) continue
            val size = when (val bytes = asset.opt("size")) {
                is Int -> bytes.toLong()
                is Long -> bytes
                else -> continue
            }
            if (size !in 1..MAX_APK_BYTES) continue
            val hash = digestPattern.matchEntire(asset.optString("digest")) ?: continue
            return UpdateRelease(version, url, hash.groupValues[1].lowercase(), size)
        }
        error(AppI18n.pick(
            "v$version lacks a valid arm64 APK or SHA-256 checksum", "v$version 缺少有效的 arm64 安装包或 SHA-256 校验信息",
            "v$version 缺少有效的 arm64 安裝檔或 SHA-256 校驗碼", "v$version に有効な arm64 APK または SHA-256 チェックサムがありません",
        ))
    }
}
