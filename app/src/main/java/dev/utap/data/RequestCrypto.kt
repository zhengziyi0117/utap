package dev.utap.data

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class AesMode(val label: String, val cipherName: String, val needsIv: Boolean, val zeroPadding: Boolean, val gcm: Boolean) {
    CBC_PKCS7("AES/CBC/PKCS7", "AES/CBC/PKCS5Padding", true, false, false),
    ECB_PKCS7("AES/ECB/PKCS7", "AES/ECB/PKCS5Padding", false, false, false),
    CBC_ZERO("AES/CBC/ZeroPadding", "AES/CBC/NoPadding", true, true, false),
    ECB_ZERO("AES/ECB/ZeroPadding", "AES/ECB/NoPadding", false, true, false),
    GCM("AES/GCM/NoPadding", "AES/GCM/NoPadding", true, false, true)
}

enum class CryptoEncoding {
    UTF8, BASE64, HEX;
    val label: String get() = when (this) {
        UTF8 -> AppI18n.pick("Plaintext/UTF-8", "明文/UTF-8", "明文/UTF-8", "平文/UTF-8")
        BASE64 -> "Base64"
        HEX -> "Hex"
    }
}
enum class CryptoScope {
    BOTH, REQUEST, RESPONSE;
    val label: String get() = when (this) {
        BOTH -> AppI18n.pick("Req & Resp", "请求与响应", "請求與回應", "送受信")
        REQUEST -> AppI18n.pick("Request only", "仅请求", "僅請求", "リクエストのみ")
        RESPONSE -> AppI18n.pick("Response only", "仅响应", "僅回應", "レスポンスのみ")
    }
}

data class CryptoRule(
    val id: String, val name: String, val urlPattern: String, val isRegex: Boolean = false,
    val enabled: Boolean = true, val scope: CryptoScope = CryptoScope.BOTH,
    val mode: AesMode = AesMode.CBC_PKCS7, val key: String,
    val keyEncoding: CryptoEncoding = CryptoEncoding.UTF8, val iv: String = "",
    val ivEncoding: CryptoEncoding = CryptoEncoding.UTF8, val ivFromPrefix: Boolean = false,
    val inputEncoding: CryptoEncoding = CryptoEncoding.BASE64, val jsonFieldPath: String = "",
)

data class DecryptedBodyResult(val rule: CryptoRule, val plaintext: String, val fieldPath: String)

object RequestCryptoEngine {
    fun matchesUrl(url: String, rule: CryptoRule): Boolean {
        if (rule.urlPattern.isBlank()) return false
        if (rule.isRegex) return compileSearchRegex(rule.urlPattern, false).getOrNull()?.containsMatchIn(url) == true
        // Unanchored glob: match each literal fragment in order, without regex backtracking.
        var offset = 0
        for (part in rule.urlPattern.split('*')) {
            if (part.isEmpty()) continue
            val index = url.indexOf(part, offset, ignoreCase = true)
            if (index < 0) return false
            offset = index + part.length
        }
        return true
    }

    fun findMatchingRule(url: String, isResponse: Boolean, rules: List<CryptoRule>): CryptoRule? {
        val direction = if (isResponse) CryptoScope.RESPONSE else CryptoScope.REQUEST
        return rules.firstOrNull {
            it.enabled && (it.scope == CryptoScope.BOTH || it.scope == direction) && matchesUrl(url, it)
        }
    }

    fun decodeKeyOrIv(value: String, encoding: CryptoEncoding): ByteArray = when (encoding) {
        CryptoEncoding.UTF8 -> value.toByteArray(Charsets.UTF_8)
        CryptoEncoding.BASE64 -> Base64.getDecoder().decode(value.filterNot(Char::isWhitespace))
        CryptoEncoding.HEX -> {
            val hex = value.filterNot { it.isWhitespace() || it == ':' }
            require(hex.length % 2 == 0 && hex.all { it.digitToIntOrNull(16) != null }) { AppI18n.invalidHexEncoding() }
            ByteArray(hex.length / 2) { i ->
                (hex[2*i].digitToInt(16) * 16 + hex[2*i + 1].digitToInt(16)).toByte()
            }
        }
    }

    fun encryptBytes(plaintext: ByteArray, rule: CryptoRule): Result<ByteArray> = runCatching {
        val key = decodeKeyOrIv(rule.key, rule.keyEncoding)
        require(key.size in setOf(16, 24, 32)) { AppI18n.aesKeyLengthError() }
        val cipher = Cipher.getInstance(rule.mode.cipherName)
        val secret = SecretKeySpec(key, "AES")
        val iv = if (rule.mode.needsIv) decodeKeyOrIv(rule.iv, rule.ivEncoding) else byteArrayOf()
        if (rule.mode.gcm) {
            require(iv.isNotEmpty()) { AppI18n.gcmNeedsIv() }
            cipher.init(Cipher.ENCRYPT_MODE, secret, GCMParameterSpec(128, iv))
        } else if (rule.mode.needsIv) {
            require(iv.size == 16) { AppI18n.cbcIvLengthError() }
            cipher.init(Cipher.ENCRYPT_MODE, secret, IvParameterSpec(iv))
        } else cipher.init(Cipher.ENCRYPT_MODE, secret)
        val remainder = plaintext.size % cipher.blockSize
        val padded = if (rule.mode.zeroPadding && remainder != 0)
            plaintext.copyOf(plaintext.size + cipher.blockSize - remainder) else plaintext
        val encrypted = cipher.doFinal(padded)
        if (rule.ivFromPrefix && rule.mode.needsIv) {
            require(!rule.mode.gcm || iv.size == 12) { AppI18n.gcmIvPrefixLengthError() }
            iv + encrypted
        } else encrypted
    }

    fun decryptBytes(ciphertextInput: ByteArray, rule: CryptoRule): Result<ByteArray> = runCatching {
        val key = decodeKeyOrIv(rule.key, rule.keyEncoding)
        require(key.size in setOf(16, 24, 32)) { AppI18n.aesKeyLengthError() }
        val cipher = Cipher.getInstance(rule.mode.cipherName)
        val secret = SecretKeySpec(key, "AES")
        var offset = 0
        if (rule.mode.needsIv) {
            val prefixSize = if (rule.mode.gcm) 12 else 16
            val iv = if (rule.ivFromPrefix) {
                require(ciphertextInput.size >= prefixSize) { AppI18n.ciphertextIvPrefixIncomplete() }
                offset = prefixSize
                ciphertextInput.copyOfRange(0, prefixSize)
            } else decodeKeyOrIv(rule.iv, rule.ivEncoding)
            if (rule.mode.gcm) {
                require(iv.isNotEmpty()) { AppI18n.gcmNeedsIv() }
                cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, iv))
            } else {
                require(iv.size == 16) { AppI18n.cbcIvLengthError() }
                cipher.init(Cipher.DECRYPT_MODE, secret, IvParameterSpec(iv))
            }
        } else cipher.init(Cipher.DECRYPT_MODE, secret)
        val bytes = cipher.doFinal(ciphertextInput, offset, ciphertextInput.size - offset)
        if (rule.mode.zeroPadding) bytes.copyOf(bytes.indexOfLast { it != 0.toByte() } + 1) else bytes
    }

    private val step = Regex("""(?:^|\.)([^.\[\]]+)|\[(\d+)]""")

    private fun field(text: String, path: String): String {
        val parser = JSONTokener(text.removePrefix("\uFEFF"))
        var node: Any = parser.nextValue()
        require(parser.nextClean() == '\u0000') { AppI18n.jsonBodyIncomplete() }
        var pos = 0
        require(!path.startsWith('.')) { AppI18n.jsonPathInvalid() }
        while (pos < path.length) {
            val match = step.matchAt(path, pos) ?: error(AppI18n.jsonPathInvalidAt(pos))
            node = if (match.groups[1] != null) {
                (node as? JSONObject)?.get(match.groupValues[1]) ?: error(AppI18n.jsonPathExpectsObject())
            } else {
                (node as? JSONArray)?.get(match.groupValues[2].toInt()) ?: error(AppI18n.jsonPathExpectsArray())
            }
            pos = match.range.last + 1
        }
        return node as? String ?: error(AppI18n.jsonFieldMustBeString())
    }

    fun decryptPayload(rawBytes: ByteArray, headers: String, rule: CryptoRule): Result<DecryptedBodyResult> = runCatching {
        val path = rule.jsonFieldPath.trim()
        val ciphertext = when {
            path.isNotEmpty() -> decodeKeyOrIv(field(BodyPreview.text(rawBytes, headers), path), rule.inputEncoding)
            rule.inputEncoding == CryptoEncoding.UTF8 -> rawBytes
            else -> decodeKeyOrIv(BodyPreview.text(rawBytes, headers).trim(), rule.inputEncoding)
        }
        val plain = decryptBytes(ciphertext, rule).getOrThrow().toString(Charsets.UTF_8)
        val formatted = runCatching {
            val parser = JSONTokener(plain)
            val value = parser.nextValue()
            require(parser.nextClean() == '\u0000')
            when (value) {
                is JSONObject -> value.toString(2)
                is JSONArray -> value.toString(2)
                else -> plain
            }
        }.getOrDefault(plain)
        DecryptedBodyResult(rule, formatted, path)
    }

    fun serializeRules(rules: List<CryptoRule>): String = JSONArray().apply {
        for (r in rules) put(JSONObject().apply {
            put("id", r.id)
            put("name", r.name)
            put("urlPattern", r.urlPattern)
            put("isRegex", r.isRegex)
            put("enabled", r.enabled)
            put("scope", r.scope.name)
            put("mode", r.mode.name)
            put("key", r.key)
            put("keyEncoding", r.keyEncoding.name)
            put("iv", r.iv)
            put("ivEncoding", r.ivEncoding.name)
            put("ivFromPrefix", r.ivFromPrefix)
            put("inputEncoding", r.inputEncoding.name)
            put("jsonFieldPath", r.jsonFieldPath)
        })
    }.toString()

    fun deserializeRules(json: String): List<CryptoRule> = JSONArray(json).mapObjects {
        CryptoRule(id = it.getString("id"), name = it.getString("name"), urlPattern = it.getString("urlPattern"),
            isRegex = it.optBoolean("isRegex"), enabled = it.optBoolean("enabled", true),
            scope = CryptoScope.valueOf(it.optString("scope", CryptoScope.BOTH.name)),
            mode = AesMode.valueOf(it.optString("mode", AesMode.CBC_PKCS7.name)), key = it.getString("key"),
            keyEncoding = CryptoEncoding.valueOf(it.optString("keyEncoding", CryptoEncoding.UTF8.name)),
            iv = it.optString("iv"), ivEncoding = CryptoEncoding.valueOf(it.optString("ivEncoding", CryptoEncoding.UTF8.name)),
            ivFromPrefix = it.optBoolean("ivFromPrefix"),
            inputEncoding = CryptoEncoding.valueOf(it.optString("inputEncoding", CryptoEncoding.BASE64.name)),
            jsonFieldPath = it.optString("jsonFieldPath"))
    }
}
