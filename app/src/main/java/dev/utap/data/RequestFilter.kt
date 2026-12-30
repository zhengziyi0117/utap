package dev.utap.data

import java.net.IDN

enum class SearchArea {
    URL, HEADERS, BODY, ALL;
    val label: String get() = when (this) {
        URL -> AppI18n.pick("URL / App", "URL / 应用", "URL / 應用程式", "URL / アプリ")
        HEADERS -> AppI18n.pick("Headers", "请求头 / 响应头", "請求標頭 / 回應標頭", "ヘッダー")
        BODY -> AppI18n.pick("Body", "正文", "內文", "本文")
        ALL -> AppI18n.pick("All", "全部内容", "全部內容", "すべて")
    }
}
enum class RequestOrder {
    NEWEST, OLDEST, SIZE;
    val label: String get() = when (this) {
        NEWEST -> AppI18n.pick("Newest first", "最新优先", "最新優先", "新しい順")
        OLDEST -> AppI18n.pick("Oldest first", "最早优先", "最舊優先", "古い順")
        SIZE -> AppI18n.pick("Largest first", "流量最大", "流量最大", "サイズ順")
    }
}
data class RequestFilter(
    val query: String="", val area: SearchArea=SearchArea.URL,
    val domains: Set<String> = emptySet(), val excluded: Set<String> = emptySet(), val subdomains: Boolean=false,
    val kinds: Set<BodyKind> = emptySet(), val methods: Set<String> = emptySet(), val statuses: Set<Int> = emptySet(),
    val protocol: String="",val onlyIssues: Boolean=false,val order: RequestOrder=RequestOrder.NEWEST,
    val app: String = "",
    val useRegex: Boolean = false,
    val caseSensitive: Boolean = false,
    val minDurationMs: Int? = null,
    val maxDurationMs: Int? = null,
    val minStatusCode: Int? = null,
    val maxStatusCode: Int? = null,
    val hideUnknownTls: Boolean = false,
) {
    private val regex = if (useRegex) compileSearchRegex(query, caseSensitive) else null
    val regexError: String get() = regex?.exceptionOrNull()?.message.orEmpty()

    val count get() = domains.size + excluded.size + kinds.size + methods.size + statuses.size +
        (if (protocol.isNotEmpty()) 1 else 0) + (if (onlyIssues) 1 else 0) + (if (app.isNotBlank()) 1 else 0) +
        listOfNotNull(minDurationMs, maxDurationMs, minStatusCode, maxStatusCode).size +
        (if (useRegex) 1 else 0) + (if (caseSensitive) 1 else 0) + (if (hideUnknownTls) 1 else 0)
    fun matches(p: Packet): Boolean {
        fun matchesDomain(rule: String): Boolean {val host=domain(p.host);val base=domain(rule);return host==base || (subdomains && host.endsWith(".$base"))}
        if (app.isNotBlank() && !p.packageName.equals(app, true) && !p.app.equals(app, true)) return false
        if(domains.isNotEmpty() && domains.none(::matchesDomain)) return false
        if(excluded.any(::matchesDomain)) return false
        if(methods.isNotEmpty() && p.method !in methods) return false
        if(statuses.isNotEmpty() && (p.status?.div(100) ?: 0) !in statuses) return false
        if (!within(p.durationMs, minDurationMs, maxDurationMs) || !within(p.status, minStatusCode, maxStatusCode)) return false
        if (protocol == "HTTP/3") {
            if (!isHttp3(p)) return false
        } else if (protocol.isNotEmpty() && !p.protocol.startsWith(protocol)) return false
        if (hideUnknownTls && isOpaqueTls(p)) return false
        if (onlyIssues && !hasIssue(p)) return false
        if(kinds.isNotEmpty() && responseKind(p) !in kinds && requestKind(p) !in kinds) return false
        if(query.isNotBlank()) {
            val metadata="${PacketActions.url(p)} ${p.host} ${p.path} ${AppI18n.displayPacketPath(p)} ${p.app} ${p.packageName} ${p.method} ${p.pid} ${p.uid}"
            val haystack=when(area) {SearchArea.URL -> metadata;SearchArea.HEADERS -> p.requestHeaders+"\n"+p.responseHeaders;SearchArea.BODY -> p.request.substringAfter("\n\n","")+"\n"+p.response.substringAfter("\n\n","");SearchArea.ALL -> metadata+"\n"+p.request+"\n"+p.response}
            return if (useRegex) regex?.getOrNull()?.containsMatchIn(haystack) == true
            else haystack.contains(query, ignoreCase = !caseSensitive)
        }
        return true
    }
    fun apply(packets: List<Packet>): List<Packet> {
        val matches=packets.filter(::matches)
        return when(order) {RequestOrder.NEWEST -> matches.sortedByDescending {it.timestamp};RequestOrder.OLDEST -> matches.sortedBy {it.timestamp};RequestOrder.SIZE -> matches.sortedByDescending {it.bytes}}
    }
    companion object {
        private fun within(value: Int?, min: Int?, max: Int?): Boolean =
            (min == null || (value != null && value >= min)) && (max == null || (value != null && value <= max))

        fun hasIssue(p: Packet) = p.truncated || p.decodingNote.isNotBlank() || (p.status ?: 0) >= 400

        fun isOpaqueTls(p: Packet): Boolean = p.protocol == "TLS"

        // HAR normalizes these versions, but imported uTap JSON preserves the original label.
        private fun isHttp3(p: Packet) = p.protocol.equals("HTTP/3", true) ||
            p.protocol.equals("HTTP/3.0", true) || p.protocol.equals("H3", true)

        fun http3Available(packets: List<Packet>, inHistory: Boolean) = inHistory && packets.any(::isHttp3)

        fun domain(authority: String): String {
            // Keep unknown hosts in one group across languages without converting them to punycode.
            if (authority.isNotBlank() && AppI18n.isUnknownHost(authority)) return "Unknown target"
            var value=authority.trim().lowercase().substringAfter("://").substringBefore('/').substringAfterLast('@')
            value=if(value.startsWith('[')) value.substringAfter('[').substringBefore(']') else if(value.count {it==':'}==1 && value.substringAfterLast(':').all {it.isDigit()}) value.substringBeforeLast(':') else value
            value=value.removeSuffix(".")
            return runCatching {IDN.toASCII(value)}.getOrDefault(value)
        }
        private fun contentKind(headers: String,body64: String,preview: String): BodyKind? {
            val noMime = BodyPreview.mime(headers).isBlank()
            if (noMime && body64.isBlank()) return null
            val separator = preview.indexOf("\n\n")
            val start = separator + 2
            val sample = if (separator < 0) "" else preview.substring(start, minOf(start + 256, preview.length))
            return if (noMime && AppI18n.isBinaryBodySample(sample)) BodyKind.BINARY else BodyPreview.kind(headers, sample)
        }
        fun responseKind(p: Packet)=contentKind(p.responseHeaders,p.responseBodyBase64,p.response)
        fun requestKind(p: Packet)=contentKind(p.requestHeaders,p.requestBodyBase64,p.request)
    }
}
