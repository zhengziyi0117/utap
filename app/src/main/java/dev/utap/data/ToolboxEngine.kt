package dev.utap.data

import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Base64
import java.util.Locale
import java.util.regex.Pattern
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class HashAlgorithm(val label: String, val jcaName: String) {
    MD5("MD5", "MD5"), SHA1("SHA-1", "SHA-1"), SHA256("SHA-256", "SHA-256"),
    SHA512("SHA-512", "SHA-512"), HMAC_SHA256("HMAC-SHA256", "HmacSHA256")
}

data class JwtDecoded(val headerJson: String, val payloadJson: String, val signature: String,
    val issuedAt: String?, val expiresAt: String?, val expired: Boolean?)
data class RegexMatchItem(val index: Int, val range: IntRange, val value: String, val groups: List<String>)
data class RegexTestResult(val matches: List<RegexMatchItem>, val replaced: String?)
data class QueryParam(val name: String, val value: String)

object ToolboxEngine {
    private val localFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private val utcFormat = DateTimeFormatterBuilder().appendInstant(3).toFormatter(Locale.ROOT)
    private val unicodeSequence = Regex("""\\u([0-9a-fA-F]{4})""")
    private fun hex(bytes: ByteArray): String = buildString {
        for (b in bytes) {
            val n = b.toInt() and 255
            append("0123456789abcdef"[n ushr 4])
            append("0123456789abcdef"[n and 15])
        }
    }

    fun digest(input: String, algorithm: HashAlgorithm, hmacKey: String = ""): Result<String> = runCatching {
        val bytes = input.toByteArray()
        val result = if (algorithm == HashAlgorithm.HMAC_SHA256) {
            // HMAC zero-pads short keys. JCA requires a nonempty SecretKeySpec.
            val key = if (hmacKey.isEmpty()) byteArrayOf(0) else hmacKey.toByteArray()
            Mac.getInstance(algorithm.jcaName).run {
                init(SecretKeySpec(key, algorithm.jcaName))
                doFinal(bytes)
            }
        } else MessageDigest.getInstance(algorithm.jcaName).digest(bytes)
        hex(result)
    }

    fun decodeJwt(token: String, nowMs: Long = System.currentTimeMillis()): Result<JwtDecoded> = runCatching {
        val parts = token.trim().replaceFirst(Regex("""(?i)^Bearer\s+"""), "").split('.')
        require(parts.size == 3) { AppI18n.jwtThreeParts() }
        fun json(part: String) = JSONObject(Base64.getUrlDecoder().decode(part).toString(Charsets.UTF_8))
        val header = json(parts[0])
        val payload = json(parts[1])
        fun claim(name: String): Instant? = (payload.opt(name) as? Number)?.let {
            val seconds = it.toString().toBigDecimal()
            val whole = seconds.toBigInteger().toString().toLong()
            Instant.ofEpochSecond(whole, seconds.remainder(java.math.BigDecimal.ONE).movePointRight(9).toLong())
        }
        val issued = claim("iat")
        val expires = claim("exp")
        JwtDecoded(header.toString(2), payload.toString(2), parts[2], issued?.toString(), expires?.toString(),
            expires?.isBefore(Instant.ofEpochMilli(nowMs)))
    }

    fun timestampToDate(input: String): Result<String> = runCatching {
        val raw = input.trim()
        val value = raw.toLongOrNull() ?: error(AppI18n.timestampMustBeInt())
        val digits = raw.removePrefix("-").removePrefix("+").length
        val instant = if (digits <= 10) Instant.ofEpochSecond(value) else Instant.ofEpochMilli(value)
        localFormat.format(instant.atZone(ZoneId.systemDefault())) + "\n" + utcFormat.format(instant)
    }

    fun dateToTimestamp(input: String): Result<Pair<Long, Long>> = runCatching {
        val text = input.trim().replace(' ', 'T')
        val zone = ZoneId.systemDefault()
        val instant = when {
            'T' !in text -> LocalDate.parse(text).atStartOfDay(zone).toInstant()
            else -> runCatching { OffsetDateTime.parse(text).toInstant() }
                .getOrElse { LocalDateTime.parse(text).atZone(zone).toInstant() }
        }
        instant.epochSecond to instant.toEpochMilli()
    }

    fun unicodeEscape(input: String): String = buildString {
        for (c in input) if (c.code <= 127) append(c)
        else append("\\u").append(c.code.toString(16).padStart(4, '0'))
    }

    fun unicodeUnescape(input: String): String =
        unicodeSequence.replace(input) { it.groupValues[1].toInt(16).toChar().toString() }

    fun testRegex(pattern: String, input: String, ignoreCase: Boolean = true, multiline: Boolean = false,
        dotAll: Boolean = false, replacement: String? = null): Result<RegexTestResult> = runCatching {
        var flags = if (ignoreCase) Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE else 0
        if (multiline) flags = flags or Pattern.MULTILINE
        if (dotAll) flags = flags or Pattern.DOTALL
        val matcher = Pattern.compile(pattern, flags).matcher(input)
        val matches = mutableListOf<RegexMatchItem>()
        val output = replacement?.let { StringBuffer() }
        while (matches.size < 500 && matcher.find()) {
            matches.add(RegexMatchItem(matches.size, matcher.start() until matcher.end(), matcher.group(),
                (1..matcher.groupCount()).map { matcher.group(it).orEmpty() }))
            if (output != null) matcher.appendReplacement(output, replacement!!)
        }
        RegexTestResult(matches, output?.let { matcher.appendTail(it).toString() })
    }

    private fun rule(mode: AesMode, key: String, keyEncoding: CryptoEncoding, iv: String,
        ivEncoding: CryptoEncoding, prefix: Boolean = false) =
        CryptoRule(id = "", name = "", urlPattern = "", mode = mode, key = key,
            keyEncoding = keyEncoding, iv = iv, ivEncoding = ivEncoding, ivFromPrefix = prefix)

    fun aesEncrypt(plaintext: String, mode: AesMode, key: String, keyEncoding: CryptoEncoding, iv: String,
        ivEncoding: CryptoEncoding, outputEncoding: CryptoEncoding): Result<String> = runCatching {
        val bytes = RequestCryptoEngine.encryptBytes(plaintext.toByteArray(), rule(mode, key, keyEncoding, iv, ivEncoding)).getOrThrow()
        when (outputEncoding) {
            CryptoEncoding.BASE64 -> BodyPreview.base64(bytes)
            CryptoEncoding.HEX -> hex(bytes)
            CryptoEncoding.UTF8 -> error(AppI18n.cipherOutputEncodingError())
        }
    }

    fun aesDecrypt(ciphertext: String, mode: AesMode, key: String, keyEncoding: CryptoEncoding, iv: String,
        ivEncoding: CryptoEncoding, inputEncoding: CryptoEncoding, ivFromPrefix: Boolean = false): Result<String> = runCatching {
        val bytes = RequestCryptoEngine.decodeKeyOrIv(ciphertext, inputEncoding)
        RequestCryptoEngine.decryptBytes(bytes, rule(mode, key, keyEncoding, iv, ivEncoding, ivFromPrefix))
            .getOrThrow().toString(Charsets.UTF_8)
    }

    fun parseUrlQueryParams(url: String): List<QueryParam> =
        decodeFormUrlEncoded(url.substringBefore('#').substringAfter('?', ""))

    fun applyUrlQueryParams(url: String, params: List<QueryParam>): String {
        val base = url.substringBefore('#')
        val query = if (params.isEmpty()) "" else "?" + encodeFormUrlEncoded(params).replace("+", "%20")
        return base.substringBefore('?') + query + url.substring(base.length)
    }

    fun encodeFormUrlEncoded(params: List<QueryParam>): String = params.joinToString("&") {
        URLEncoder.encode(it.name, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
    }

    fun decodeFormUrlEncoded(body: String): List<QueryParam> {
        fun decode(value: String) = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        if (body.isEmpty()) return emptyList()
        return body.split('&').map { QueryParam(decode(it.substringBefore('=')), decode(it.substringAfter('=', ""))) }
    }
}
