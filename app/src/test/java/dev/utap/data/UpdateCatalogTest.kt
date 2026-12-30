package dev.utap.data

import dev.utap.data.UpdateChannel.PREVIEW
import dev.utap.data.UpdateChannel.STABLE
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdateCatalogTest {
    private val hash = "AB12".repeat(16)
    private val base = "https://github.com/zhengziyi0117/utap/releases/download"

    private fun release(tag: String, preview: Boolean = tag.contains("-preview.")): JSONObject {
        val name = "uTap-$tag-arm64-release.apk"
        val asset = JSONObject().put("name", name).put("browser_download_url", "$base/$tag/$name")
            .put("size", 8080).put("digest", "sha256:$hash")
        return JSONObject().put("tag_name", tag).put("draft", false).put("prerelease", preview)
            .put("assets", JSONArray().put(asset))
    }

    private fun select(channel: UpdateChannel, current: String, vararg entries: JSONObject) =
        UpdateCatalog.select(JSONArray(entries.toList()).toString(), channel, current)

    @Test fun channelDefaultsAndNumericOrdering() {
        assertEquals(STABLE, UpdateChannel.defaultFor("0.8.0"))
        assertEquals(PREVIEW, UpdateChannel.defaultFor("0.8.0-preview.1"))
        assertEquals(STABLE, UpdateChannel.defaultFor("0.8.0-preview.foo"))
        val entries = arrayOf(release("v0.10.0-preview.11"), release("v0.9.10"),
            release("v0.10.0-preview.9"), release("v0.9.9"), release("v0.8.99"))
        assertEquals("0.9.10", select(STABLE, "0.9.8", *entries)?.version)
        assertEquals("0.10.0-preview.11", select(PREVIEW, "0.9.8", *entries)?.version)
        assertNull(select(STABLE, "0.9.10", *entries))
        assertNull(select(PREVIEW, "0.10.0", *entries))
        assertNull(select(PREVIEW, "0.10.0-preview.11", *entries))
    }

    @Test fun stableSupersedesSameBasePreviewOnEitherChannel() {
        val name = "uTap-v1.0.0-arm64-release.apk"
        val expected = UpdateRelease("1.0.0", "$base/v1.0.0/$name", hash.lowercase(), 8080)
        for (channel in UpdateChannel.entries) {
            assertEquals(expected, select(channel, "1.0.0-preview.1", release("v1.0.0"), release("v1.0.0-preview.22")))
        }
    }

    @Test fun rejectsInconsistentFlagsAndNonReleaseTags() {
        assertNull(select(PREVIEW, "0.7.1", release("v1.0.0", true), release("v1.0.0-preview.2", false),
            release("v2.0.0").put("draft", true), release("v2.0.1").put("prerelease", "false"),
            release("2.0.1"), release("v1.0.0-beta"), release("v1.0.0-preview.3/../"), release("v1.0.0-preview."),
            release("v01.0.0"), release("v999999999999.0.0")))
        assertThrows(IllegalArgumentException::class.java) { UpdateCatalog.apkUrl("1.0.0/../") }
        assertThrows(IllegalArgumentException::class.java) { UpdateCatalog.select("[] {}", STABLE, "1.0.0") }
    }

    @Test fun ignoresDebugAndChecksumAssetsAndAcceptsExactSizeLimit() {
        val entry = release("v1.0.1")
        val apk = entry.getJSONArray("assets").getJSONObject(0).put("size", UpdateCatalog.MAX_APK_BYTES)
        val debug = JSONObject(apk.toString()).put("name", "uTap-v1.0.1-arm64-debug.apk")
        entry.put("assets", JSONArray().put(debug).put(JSONObject().put("name", "SHA256SUMS.txt")).put(apk))
        assertEquals(UpdateCatalog.MAX_APK_BYTES, select(STABLE, "1.0.0", entry)?.size)
        entry.remove("assets")
        assertThrows(IllegalStateException::class.java) { select(STABLE, "1.0.0", entry) }
    }

    @Test fun invalidNewestApkNeverFallsBackToAnOlderRelease() {
        val fields = listOf(
            "name" to "uTap-v1.1.0-arm64-debug.apk",
            "browser_download_url" to "$base/v1.0.1/uTap-v1.1.0-arm64-release.apk",
            "browser_download_url" to "https://example.org/uTap-v1.1.0-arm64-release.apk",
            "size" to 0, "size" to 1.5, "size" to "8080", "size" to 128L * 1024 * 1024 + 1,
            "digest" to "sha256:bad", "digest" to ("sha256:" + "g".repeat(64)), "digest" to JSONObject.NULL,
        )
        for ((key, value) in fields) {
            val newer = release("v1.1.0")
            newer.getJSONArray("assets").getJSONObject(0).put(key, value)
            val error = assertThrows(IllegalStateException::class.java) {
                select(STABLE, "1.0.0", release("v1.0.1"), newer)
            }
            assertTrue(error.message.orEmpty().contains("v1.1.0"))
            assertNull(select(STABLE, "1.1.0", newer))
        }
    }
}
