package dev.utap.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder
import java.util.Base64

object CurlParser {
    private val curlStart = Regex("""^curl\s""")

    fun looksLikeCurl(text: String): Boolean {
        val trimmed = text.trim()
        return curlStart.containsMatchIn(trimmed) || ('|' in trimmed && runCatching {
            val stages = tokenize(trimmed)
            stages.size > 1 && stages.last().firstOrNull() == "curl" && stages.last().size > 1
        }.getOrDefault(false))
    }

    // Return literal arguments grouped by unquoted pipes. Never invoke a shell.
    private fun tokenize(command: String): List<List<String>> {
        val stages = mutableListOf<List<String>>()
        var args = mutableListOf<String>()
        val word = StringBuilder()
        var started = false
        var quote = '\u0000'
        var ansi = false
        var i = 0
        fun finishWord() {
            if (started) args.add(word.toString())
            word.setLength(0)
            started = false
        }
        while (i < command.length) {
            val c = command[i++]
            if (c == '\\' && (quote != '\'' || ansi)) {
                require(i < command.length) { AppI18n.curlMissingEscapeAtEnd() }
                val escaped = command[i++]
                if (escaped == '\n') continue
                if (escaped == '\r' && command.getOrNull(i) == '\n') {
                    i++
                    continue
                }
                started = true
                if (ansi && (escaped in "xuU" || escaped in '0'..'7')) {
                    val octal = escaped in '0'..'7'
                    val radix = if (octal) 8 else 16
                    val start = if (octal) i - 1 else i
                    val width = when (escaped) { 'x' -> 2; 'u' -> 4; 'U' -> 8; else -> 3 }
                    while (i < command.length && i - start < width && command[i].digitToIntOrNull(radix) != null) i++
                    require(i > start) { AppI18n.curlInvalidAnsiEscape() }
                    word.appendCodePoint(command.substring(start, i).toInt(radix))
                } else if (quote == '\u0000') word.append(escaped)
                else when (escaped) {
                    'n' -> word.append('\n')
                    't' -> word.append('\t')
                    '\\', '"', '$', '\u0060' -> word.append(escaped)
                    else -> {
                        val special = if (ansi) ansiEscapes[escaped] else null
                        if (special == null) word.append('\\').append(escaped) else word.append(special)
                    }
                }
            } else if (quote != '\u0000') {
                if (c == quote) {
                    quote = '\u0000'
                    ansi = false
                } else word.append(c)
            } else when {
                c.isWhitespace() -> finishWord()
                c == '|' -> {
                    finishWord()
                    stages.add(args)
                    args = mutableListOf()
                }
                c == '\'' || c == '"' -> { started = true; quote = c }
                c == '$' && command.getOrNull(i) == '\'' -> {
                    started = true
                    ansi = true
                    quote = command[i++]
                }
                else -> { started = true; word.append(c) }
            }
        }
        require(quote == '\u0000') { AppI18n.curlUnclosedQuote() }
        finishWord()
        stages.add(args)
        return stages
    }

    private val ansiEscapes = mapOf('\'' to '\'', 'r' to '\r', 'a' to '\u0007', 'b' to '\b',
        'e' to '\u001b', 'E' to '\u001b', 'f' to '\u000c', 'v' to '\u000b', '?' to '?')

    fun parse(command: String): Result<ReplayRequest> = runCatching {
        val stages = tokenize(command)
        val args = stages.last()
        require(args.firstOrNull() == "curl") { AppI18n.curlExpectedCommand() }
        val stdin = if (stages.size == 1) null else {
            require(stages.size == 3 && stages[0].size == 3 && stages[0].take(2) == listOf("printf", "%s") &&
                stages[1] == listOf("base64", "-d")) { AppI18n.curlUnsupportedPipe() }
            stages[0][2].also { Base64.getDecoder().decode(it) }
        }
        val headers = mutableListOf<String>()
        val suppressedHeaders = mutableSetOf<String>()
        val data = mutableListOf<String>()
        var url = ""
        var method: String? = null
        var get = false
        var json = false
        var binary = false
        var i = 1
        while (i < args.size) {
            val arg = args[i++]
            val flag = when {
                arg.startsWith("--") -> arg.substringBefore('=')
                arg.startsWith("-") && arg.length > 2 && arg[1] in "XHdAebu" -> arg.take(2)
                else -> arg
            }
            fun value(): String = when {
                arg != flag -> arg.substring(flag.length).let { if (flag.startsWith("--")) it.drop(1) else it }
                i < args.size -> args[i++]
                else -> error(AppI18n.curlFlagMissingArg(flag))
            }
            when (flag) {
                "-X", "--request" -> method = value().uppercase()
                "--url" -> url = value()
                "-H", "--header" -> {
                    val header = value()
                    require('\r' !in header && '\n' !in header) { AppI18n.curlHeaderNewline() }
                    when {
                        header.endsWith(';') && ':' !in header -> headers += header.dropLast(1) + ":"
                        ':' in header && header.substringAfter(':').isBlank() ->
                            suppressedHeaders += header.substringBefore(':').trim().lowercase()
                        else -> headers += header
                    }
                }
                "-A", "--user-agent" -> headers += "User-Agent: " + value()
                "-e", "--referer" -> headers += "Referer: " + value()
                "-b", "--cookie" -> headers += "Cookie: " + value()
                "-u", "--user" -> headers += "Authorization: Basic " + BodyPreview.base64(value().toByteArray())
                "-G", "--get" -> get = true
                "-I", "--head" -> method = "HEAD"
                "--json", "-d", "--data", "--data-raw", "--data-binary", "--data-urlencode" -> {
                    val raw = value()
                    when {
                        flag == "--data-binary" && raw == "@-" -> {
                            require(stdin != null && !binary) { AppI18n.curlMissingOrDuplicatePipeBody() }
                            binary = true
                        }
                        flag != "--data-raw" && raw.startsWith('@') -> error(AppI18n.curlExternalFileUnsupported())
                        flag == "--data-urlencode" -> {
                            val name = raw.substringBefore('=', "")
                            val encoded = URLEncoder.encode(raw.substringAfter('='), "UTF-8").replace("+", "%20")
                            data += if (name.isEmpty()) encoded else "$name=$encoded"
                        }
                        else -> data += raw
                    }
                    if (flag == "--json") json = true
                }
                "--insecure", "--silent", "--location", "--compressed", "--globoff", "--http1.1", "--http2" -> Unit
                else -> when {
                    arg.startsWith('-') && arg.drop(1).all { it in "ksSLvi" } -> Unit
                    arg.startsWith('-') -> error(AppI18n.curlUnsupportedArg(arg))
                    else -> url = arg
                }
            }
        }
        require((url.startsWith("https://", true) || url.startsWith("http://", true)) &&
            url.toHttpUrlOrNull() != null) { AppI18n.curlInvalidUrl() }
        require(headers.all { ':' in it && '\r' !in it && '\n' !in it }) { AppI18n.curlInvalidHeader() }
        require(!binary || (data.isEmpty() && !get)) { AppI18n.curlCannotCombinePipeBody() }
        if (json) for (name in listOf("Content-Type", "Accept")) {
            if (name.lowercase() !in suppressedHeaders && headers.none { it.substringBefore(':').trim().equals(name, true) })
                headers += "$name: application/json"
        }
        val body = data.joinToString("&")
        if (get && body.isNotEmpty()) {
            val base = url.substringBefore('#')
            val separator = when { '?' !in base -> "?"; base.endsWith('?') || base.endsWith('&') -> ""; else -> "&" }
            url = base + separator + body + url.substring(base.length)
        }
        ReplayRequest(if (get) "GET" else method ?: if (binary || data.isNotEmpty()) "POST" else "GET",
            url, headers.joinToString("\n"), if (get) "" else body,
            if (binary) stdin.orEmpty() else "", if (binary) ReplayBodyMode.BASE64 else ReplayBodyMode.TEXT)
    }
}
