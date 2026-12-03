package dev.utap.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class RequestCryptoTest {
    private val key = "0123456789abcdef"
    private val iv = "abcdef0123456789"
    private val base = CryptoRule("one", "sample", "example.test", key = key, iv = iv)

    private fun encrypt(transformation: String, data: ByteArray, secret: String = key,
                        nonce: String = iv): ByteArray {
        val cipher = Cipher.getInstance(transformation)
        val spec = SecretKeySpec(secret.toByteArray(), "AES")
        when {
            "/GCM/" in transformation -> cipher.init(Cipher.ENCRYPT_MODE, spec, GCMParameterSpec(128, nonce.toByteArray()))
            "/CBC/" in transformation -> cipher.init(Cipher.ENCRYPT_MODE, spec, IvParameterSpec(nonce.toByteArray()))
            else -> cipher.init(Cipher.ENCRYPT_MODE, spec)
        }
        return cipher.doFinal(data)
    }

    @Test fun cbcWithExplicitOrPrefixedIv() {
        val plain = "解密成功".toByteArray()
        val encrypted = encrypt("AES/CBC/PKCS5Padding", plain)
        assertArrayEquals(plain, RequestCryptoEngine.decryptBytes(encrypted, base).getOrThrow())
        val prefixed = iv.toByteArray() + encrypted
        assertArrayEquals(plain, RequestCryptoEngine.decryptBytes(prefixed, base.copy(iv = "", ivFromPrefix = true)).getOrThrow())
        val raw = RequestCryptoEngine.decryptPayload(prefixed, "", base.copy(ivFromPrefix = true, inputEncoding = CryptoEncoding.UTF8))
        assertEquals("解密成功", raw.getOrThrow().plaintext)
    }

    @Test fun ecbWith256BitKeyAndHexInput() {
        val secret = key.repeat(2)
        val encrypted = encrypt("AES/ECB/PKCS5Padding", "payload".toByteArray(), secret)
        val rule = base.copy(mode = AesMode.ECB_PKCS7, keyEncoding = CryptoEncoding.BASE64,
            key = Base64.getEncoder().encodeToString(secret.toByteArray()).chunked(12).joinToString("\n"),
            iv = "", inputEncoding = CryptoEncoding.HEX)
        val hex = encrypted.joinToString(": ") { "%02x".format(it) }
        assertEquals("payload", RequestCryptoEngine.decryptPayload(hex.toByteArray(), "", rule).getOrThrow().plaintext)
    }

    @Test fun zeroPaddingRemovesOnlyTrailingZeros() {
        val plain = byteArrayOf(65, 0, 66)
        for ((mode, transform) in listOf(AesMode.CBC_ZERO to "AES/CBC/NoPadding", AesMode.ECB_ZERO to "AES/ECB/NoPadding")) {
            val encrypted = encrypt(transform, plain.copyOf(16))
            assertArrayEquals(plain, RequestCryptoEngine.decryptBytes(encrypted, base.copy(mode = mode)).getOrThrow())
        }
    }

    @Test fun gcmAuthenticatesTagAndUsesTwelveBytePrefix() {
        val nonce = iv.take(12)
        val plain = "verified".toByteArray()
        val encrypted = encrypt("AES/GCM/NoPadding", plain, nonce = nonce)
        val rule = base.copy(mode = AesMode.GCM, ivFromPrefix = true)
        assertArrayEquals(plain, RequestCryptoEngine.decryptBytes(nonce.toByteArray() + encrypted, rule).getOrThrow())
        encrypted[0] = (encrypted[0].toInt() xor 1).toByte()
        assertTrue(RequestCryptoEngine.decryptBytes(nonce.toByteArray() + encrypted, rule).isFailure)
    }

    @Test fun indexedJsonFieldAndPrettyPlaintext() {
        val plaintext = """{"a":[1,2],"b":true}"""
        val encoded = BodyPreview.base64(encrypt("AES/CBC/PKCS5Padding", plaintext.toByteArray()))
        val items = JSONArray().put(JSONObject().put("secret", encoded))
        val body = JSONObject().put("data", JSONObject().put("items", items)).toString().toByteArray()
        val rule = base.copy(jsonFieldPath = "data.items[0].secret")
        val result = RequestCryptoEngine.decryptPayload(body, "Content-Type: application/json", rule).getOrThrow()
        assertEquals(rule.jsonFieldPath, result.fieldPath)
        assertEquals(rule, result.rule)
        assertEquals(BodyInspection.pretty(plaintext), result.plaintext)
        for (bad in listOf("data.items", "data.items[1].secret", "data.items[0]secret", "data..items"))
            assertTrue(RequestCryptoEngine.decryptPayload(body, "", rule.copy(jsonFieldPath = bad)).isFailure)
    }

    @Test fun matchingUsesLiteralGlobFragmentsRegexAndScope() {
        val url = "https://API.example.test/v2/info"
        val glob = base.copy(urlPattern = "*.example.test/v*/info")
        assertTrue(RequestCryptoEngine.matchesUrl(url, glob))
        assertFalse(RequestCryptoEngine.matchesUrl(url.replace(".test", "Xtest"), glob))
        assertTrue(RequestCryptoEngine.matchesUrl(url, base.copy(urlPattern = """api\..+/v\d/""", isRegex = true)))
        assertFalse(RequestCryptoEngine.matchesUrl(url, base.copy(urlPattern = "[", isRegex = true)))
        val request = base.copy(scope = CryptoScope.REQUEST)
        val response = glob.copy(scope = CryptoScope.RESPONSE)
        val rules = listOf(base.copy(enabled = false), request, response, base)
        assertEquals(request, RequestCryptoEngine.findMatchingRule(url, false, rules))
        assertEquals(response, RequestCryptoEngine.findMatchingRule(url, true, rules))
    }

    @Test fun invalidKeyAndRulesRoundTrip() {
        val failure = RequestCryptoEngine.decryptBytes(ByteArray(16), base.copy(key = "short")).exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("密钥长度"))
        val custom = base.copy(id = "two", name = "规则 \"二\"", enabled = false, scope = CryptoScope.RESPONSE,
            mode = AesMode.GCM, keyEncoding = CryptoEncoding.HEX, ivEncoding = CryptoEncoding.BASE64,
            isRegex = true, ivFromPrefix = true, inputEncoding = CryptoEncoding.HEX, jsonFieldPath = "a.b")
        val rules = listOf(base, custom)
        assertEquals(rules, RequestCryptoEngine.deserializeRules(RequestCryptoEngine.serializeRules(rules)))
    }
}
