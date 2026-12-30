package dev.utap.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class UpdateInstallerTest {
    private val release = UpdateRelease(
        "1.0.0", UpdateCatalog.apkUrl("1.0.0"),
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", 3L,
    )

    @Test fun assetRedirectMustStayOnGitHubOverHttps() {
        val host = "release-assets.githubusercontent.com"
        assertEquals(host, UpdateInstaller.redirect("https://$host/asset?sig=sample").host)
        for (location in listOf(null, "/relative", "http://$host/a", "https://$host:444/a",
            "https://user@$host/a", "https://$host.example.org/a", "https://$host@example.org/a")) {
            assertThrows(IllegalArgumentException::class.java) { UpdateInstaller.redirect(location) }
        }
    }

    @Test fun exactBytesPassButCompletionWaitsForArchiveVerification() = runBlocking {
        val progress = mutableListOf<Int>()
        val output = ByteArrayOutputStream()
        UpdateInstaller.copyVerified("abc".byteInputStream(), output, release) { progress.add(it) }
        assertEquals("abc", output.toString("UTF-8"))
        assertEquals(listOf(99), progress)
    }

    @Test fun truncatedOversizedAndTamperedContentFail() {
        for (body in listOf("ab", "abcd", "abd")) {
            val output = ByteArrayOutputStream()
            assertThrows(IllegalStateException::class.java) {
                runBlocking { UpdateInstaller.copyVerified(body.byteInputStream(), output, release) {} }
            }
            assertTrue(output.size() <= release.size)
        }
    }
}
