package dev.utap.data

import java.util.Locale

enum class AppLang(val tag: String) {
    EN("en"),
    ZH_CN("zh-CN"),
    ZH_TW("zh-TW"),
    JA("ja"),
}

/**
 * Zero-Android-dependency localization helper for pure-Kotlin parsers, engines, and notifications.
 *
 * Defaults to [AppLang.ZH_CN] when uninitialized so JVM unit tests remain deterministic regardless
 * of host locale. On Android, [dev.utap.AppLocaleManager] syncs [current] to the active locale on
 * startup and whenever the user changes the app or system language.
 */
object AppI18n {
    @Volatile
    var current: AppLang = AppLang.ZH_CN

    private val unknownApps = setOf("Unknown app", "未知应用", "未知應用程式", "不明なアプリ")
    private val unknownHosts = setOf("未知目标", "未知目標", "Unknown target", "不明なホスト")
    private val unknownTlsPaths = setOf("未识别 TLS 明文", "未識別 TLS 明文", "Unrecognized TLS plaintext", "未識別 TLS 平文")
    private val requestDirections = setOf("请求", "請求", "Request", "リクエスト")
    private val responseDirections = setOf("响应", "回應", "Response", "レスポンス")
    private val sendDirections = setOf("发送", "傳送", "Send", "送信")
    private val receiveDirections = setOf("接收", "接收", "Receive", "受信")
    private val binaryBodyPrefixes = setOf("二进制正文", "二進位內文", "Binary body", "バイナリ本文")

    @JvmStatic
    fun resolve(locale: Locale?): AppLang {
        if (locale == null) return AppLang.EN
        val language = locale.language.lowercase(Locale.ROOT)
        return when (language) {
            "zh" -> {
                val script = locale.script
                val country = locale.country.uppercase(Locale.ROOT)
                if (script.equals("Hant", ignoreCase = true) || country in setOf("TW", "HK", "MO")) {
                    AppLang.ZH_TW
                } else {
                    AppLang.ZH_CN
                }
            }
            "ja" -> AppLang.JA
            else -> AppLang.EN
        }
    }

    @JvmStatic
    fun sync(locale: Locale?) {
        current = resolve(locale)
    }

    inline fun <T> withLang(lang: AppLang, block: () -> T): T {
        val previous = current
        current = lang
        return try {
            block()
        } finally {
            current = previous
        }
    }

    fun pick(en: String, zhCn: String, zhTw: String, ja: String): String = when (current) {
        AppLang.EN -> en
        AppLang.ZH_CN -> zhCn
        AppLang.ZH_TW -> zhTw
        AppLang.JA -> ja
    }

    // --- Canonical Sentinels & Cross-Language Checks ---
    fun unknownHost(): String = pick("Unknown target", "未知目标", "未知目標", "不明なホスト")
    fun isUnknownHost(host: String): Boolean = host.isBlank() || host in unknownHosts

    private val placeholderHttp2Path = Regex("^HTTP/2 stream (\\d+)$")

    fun unknownTlsPath(): String = pick("Unrecognized TLS plaintext", "未识别 TLS 明文", "未識別 TLS 明文", "未識別 TLS 平文")
    fun isUnknownTlsPath(path: String): Boolean = path in unknownTlsPaths

    fun isPlaceholderHttp2Path(path: String): Boolean = placeholderHttp2Path.matches(path)
    fun placeholderHttp2StreamId(path: String): Int? =
        placeholderHttp2Path.matchEntire(path)?.groupValues?.get(1)?.toIntOrNull()

    fun missingPathLabel(): String = pick("Path not captured", "未捕获路径", "未擷取路徑", "パス未取得")
    fun missingPathWithKind(kindLabel: String): String = pick(
        "Path not captured · $kindLabel",
        "未捕获路径 · $kindLabel",
        "未擷取路徑 · $kindLabel",
        "パス未取得 · $kindLabel",
    )
    fun missingPathDetail(kindLabel: String?, streamId: Int?): String {
        val base = if (!kindLabel.isNullOrBlank()) missingPathWithKind(kindLabel) else missingPathLabel()
        return if (streamId != null) pick(
            "$base (HTTP/2 stream #$streamId)",
            "$base（HTTP/2 流 #$streamId）",
            "$base（HTTP/2 串流 #$streamId）",
            "$base（HTTP/2 ストリーム #$streamId）",
        ) else base
    }
    fun displayPacketPath(packet: Packet, includeStreamId: Boolean = false): String {
        if (isUnknownTlsPath(packet.path)) return unknownTlsPath()
        if (isPlaceholderHttp2Path(packet.path)) {
            val kind = RequestFilter.responseKind(packet) ?: RequestFilter.requestKind(packet)
            val streamId = packet.streamId ?: placeholderHttp2StreamId(packet.path)
            return if (includeStreamId) missingPathDetail(kind?.label, streamId)
            else kind?.let { missingPathWithKind(it.label) } ?: missingPathLabel()
        }
        return packet.path
    }

    fun unknownApp(): String = pick("Unknown app", "未知应用", "未知應用程式", "不明なアプリ")
    fun isUnknownApp(app: String) = app.isBlank() || app in unknownApps
    fun unknownApp(pid: Int): String = pick(
        "Unknown app · PID $pid",
        "未知应用 · PID $pid",
        "未知應用程式 · PID $pid",
        "不明なアプリ · PID $pid",
    )

    fun isUnknownAppWithPid(app: String): Boolean =
        app.startsWith("未知应用 · PID ") ||
            app.startsWith("未知應用程式 · PID ") ||
            app.startsWith("Unknown app · PID ") ||
            app.startsWith("不明なアプリ · PID ")

    fun isBinaryBodySample(sample: String): Boolean = binaryBodyPrefixes.any { sample.startsWith(it) }

    fun allApps(): String = pick("All apps", "全部应用", "全部應用程式", "すべてのアプリ")
    fun directionRequest(): String = pick("Request", "请求", "請求", "リクエスト")
    fun directionResponse(): String = pick("Response", "响应", "回應", "レスポンス")
    fun directionSend(): String = pick("Send", "发送", "傳送", "送信")
    fun directionReceive(): String = pick("Receive", "接收", "接收", "受信")

    fun displayDirection(raw: String): String = when {
        raw in requestDirections -> directionRequest()
        raw in responseDirections -> directionResponse()
        raw in sendDirections -> directionSend()
        raw in receiveDirections -> directionReceive()
        else -> raw
    }

    // --- Live Island / Notification ---
    fun captureLiveChip(): String = pick("Live", "抓包中", "抓包中", "記録中")
    fun captureCountChip(count: Int): String = pick("$count", "${count}条", "${count}筆", "${count}件")
    fun captureNotificationDefaultTitle(): String = pick("Traffic Capture", "网络抓包", "網路抓包", "通信キャプチャ")
    fun captureAttachingProbes(): String = pick("Attaching probes…", "正在挂载探针…", "正在掛載探針…", "プローブ接続中…")
    fun captureAttachingChip(): String = pick("Init", "挂载中", "掛載中", "準備中")
    fun captureNotificationSummary(count: Int, bytes: String): String = pick(
        "Captured $count · $bytes",
        "已捕获 $count 条 · $bytes",
        "已擷取 $count 筆 · $bytes",
        "$count 件取得 · $bytes",
    )

    // --- Body Inspection & Preview ---
    fun unsupportedCompression(encoding: String): String = pick(
        "Unsupported compression format: $encoding",
        "不支持的压缩格式：$encoding",
        "不支援的壓縮格式：$encoding",
        "未対応の圧縮形式: $encoding",
    )
    fun decompressedTooLarge(): String = pick("Decompressed data exceeds 1 MB", "解压结果超过 1 MB", "解壓結果超過 1 MB", "展開結果が 1 MB を超えています")
    fun notJsonObjectOrArray(): String = pick("Content is not a JSON object or array", "内容不是 JSON 对象或数组", "內容不是 JSON 物件或陣列", "内容は JSON オブジェクトまたは配列ではありません")
    fun hexTruncated(): String = pick("\n… Hex preview shows first 16 KB only", "\n… 十六进制预览仅显示前 16 KB", "\n… 十六進位預覽僅顯示前 16 KB", "\n… 16進数プレビューは先頭 16 KB のみ表示")
    fun emptyBody(): String = pick("(Empty body)", "（正文为空）", "（內容為空）", "（本文なし）")
    fun decompressFailedOrIncomplete(message: String?): String = pick(
        "Decompression failed or body incomplete: $message",
        "解压失败或正文尚未完整：$message",
        "解壓失敗或內文尚未完整：$message",
        "展開失敗または本文が不完全です: $message",
    )
    fun binaryBodyHeader(size: Int): String = pick(
        "Binary body · $size bytes",
        "二进制正文 · $size bytes",
        "二進位內文 · $size bytes",
        "バイナリ本文 · $size bytes",
    )
    fun grpcGzipRequired(): String = pick(
        "Compressed gRPC message requires grpc-encoding: gzip\n",
        "压缩 gRPC 消息需要 grpc-encoding: gzip\n",
        "壓縮 gRPC 訊息需要 grpc-encoding: gzip\n",
        "圧縮 gRPC メッセージには grpc-encoding: gzip が必要です\n",
    )
    fun grpcDecompressFailed(message: String?): String = pick(
        "gRPC decompression failed: $message\n",
        "gRPC 解压失败：$message\n",
        "gRPC 解壓失敗：$message\n",
        "gRPC 展開に失敗しました: $message\n",
    )
    fun grpcMessageHeader(index: Int, size: Int): String = pick(
        "gRPC message $index · $size bytes\n",
        "gRPC 消息 $index · $size bytes\n",
        "gRPC 訊息 $index · $size bytes\n",
        "gRPC メッセージ $index · $size bytes\n",
    )
    fun grpcRemaining(remaining: Int): String = pick(
        "$remaining bytes remaining: message incomplete or unknown format\n",
        "剩余 $remaining 字节：消息未完整或格式未知\n",
        "剩餘 $remaining 位元組：訊息未完整或格式未知\n",
        "残り $remaining バイト: メッセージが不完全または不明な形式です\n",
    )
    fun grpcEmpty(): String = pick("gRPC body is empty", "gRPC 正文为空", "gRPC 內容為空", "gRPC 本文が空です")
    fun protobufHeader(): String = pick(
        "Protobuf field numbers (schema-less)\n",
        "Protobuf 字段编号（无 schema）\n",
        "Protobuf 欄位編號（無 schema）\n",
        "Protobuf フィールド番号（スキーマなし）\n",
    )
    fun protobufIncompleteVarint(): String = pick("Incomplete varint", "不完整 varint", "不完整 varint", "不完全な varint")
    fun protobufVarintTooLong(): String = pick("Varint too long", "varint 太长", "varint 過長", "varint が長すぎます")
    fun protobufInvalidField(): String = pick("Invalid field", "无效字段", "無效欄位", "無効なフィールド")
    fun protobufUnknownWireType(): String = pick("Unknown wire type", "未知 wire type", "未知 wire type", "不明な wire type")
    fun protobufFieldLine(field: Long, value: String): String = pick(
        "Field $field: $value\n",
        "字段 $field: $value\n",
        "欄位 $field: $value\n",
        "フィールド $field: $value\n",
    )
    fun protobufFieldLimit(): String = pick("… Field preview limit is 256\n", "… 字段预览上限 256\n", "… 欄位預覽上限 256\n", "… フィールドプレビュー上限 256\n")
    fun bodyDecompressFailed(message: String?): String = pick(
        "Body decompression failed or incomplete: $message",
        "正文解压失败或不完整：$message",
        "內文解壓失敗或不完整：$message",
        "本文の展開に失敗または不完全です: $message",
    )
    fun missingMultipartBoundary(): String = pick("Missing Multipart boundary", "缺少 Multipart boundary", "缺少 Multipart boundary", "Multipart boundary がありません")
    fun boundaryTooLong(): String = pick("Boundary too long", "boundary 过长", "boundary 過長", "boundary が長すぎます")
    fun unnamedField(): String = pick("Unnamed field", "未命名字段", "未命名欄位", "名前なしフィールド")
    fun xmlNoDtd(): String = pick("XML preview does not parse DTD or external entities", "XML 预览不解析 DTD 或外部实体", "XML 預覽不解析 DTD 或外部實體", "XML プレビューでは DTD および外部エンティティを解析しません")
    fun sseEventTitle(index: Int): String = pick("Event $index", "事件 $index", "事件 $index", "イベント $index")

    // --- HTTP/2 & TLS Stream Parser ---
    @JvmStatic
    fun http2HeaderTooLarge(): String = pick(
        "Decompressed HPACK header list exceeds 4 MB",
        "HPACK 解压后的头列表超过 4 MB",
        "HPACK 解壓後的標頭清單超過 4 MB",
        "HPACK 展開後のヘッダー一覧が 4 MB を超えています",
    )
    fun http2MissingDynamic(count: Int): String = pick(
        "HPACK compression context is missing $count dynamic table entries\n",
        "HPACK 压缩上下文缺少 $count 项动态表索引\n",
        "HPACK 壓縮上下文缺少 $count 項動態表索引\n",
        "HPACK 圧縮コンテキストに $count 件の動的テーブル参照が不足しています\n",
    )
    fun http2InvalidHeaderBlock(): String = pick(
        "Invalid HPACK header block; raw frame retained\n",
        "HPACK 头块无效，保留原始帧\n",
        "HPACK 標頭區塊無效，保留原始訊框\n",
        "HPACK ヘッダーブロックが無効です。生フレームを保持しました\n",
    )
    fun http2RemainingFragment(count: Int): String = pick(
        "$count bytes remaining may be cross-event fragments and were not reassembled\n",
        "剩余 $count 字节可能为跨事件分片，未重组\n",
        "剩餘 $count 位元組可能為跨事件分片，未重組\n",
        "残り $count バイトはイベント間フラグメントの可能性があり未再構成です\n",
    )
    fun tlsCaptureGap(): String = pick("Capture gap", "捕获缺片", "擷取缺片", "キャプチャ欠損")
    fun tlsGapHpackNote(): String = pick(
        "Capture loss: HPACK compression context may be incomplete",
        "捕获丢失：HPACK 压缩上下文可能不完整",
        "擷取遺失：HPACK 壓縮上下文可能不完整",
        "キャプチャ欠損: HPACK 圧縮コンテキストが不完全な可能性があります",
    )
    fun tlsHttp1GapBodyNote(): String = pick(
        "HTTP/1 capture gap; body may be incomplete",
        "HTTP/1 捕获缺片，正文可能不完整",
        "HTTP/1 擷取缺片，內文可能不完整",
        "HTTP/1 キャプチャ欠損のため本文が不完全な可能性があります",
    )
    fun tlsOrderGapHpackReset(): String = pick(
        "Event order gap: HTTP/2 HPACK compression context reset",
        "事件顺序缺失：HTTP/2 HPACK 压缩上下文已重置",
        "事件順序缺失：HTTP/2 HPACK 壓縮上下文已重設",
        "イベント順序欠損: HTTP/2 HPACK 圧縮コンテキストをリセットしました",
    )
    fun tlsReadFailed(missing: Int): String = pick(
        "TLS plaintext read failed, missing $missing bytes",
        "TLS 明文读取失败，缺少 $missing 字节",
        "TLS 明文讀取失敗，缺少 $missing 位元組",
        "TLS 平文読み取り失敗（$missing バイト欠損）",
    )
    fun tlsGapPrefaceIncomplete(): String = pick(
        "TLS gap: connection preface incomplete",
        "TLS 缺片，连接前言不完整",
        "TLS 缺片，連線前言不完整",
        "TLS 欠損により接続プリフェイスが不完全です",
    )
    fun tlsGapStartIncomplete(): String = pick(
        "TLS gap: protocol start incomplete",
        "TLS 缺片，协议起始位置不完整",
        "TLS 缺片，協定起始位置不完整",
        "TLS 欠損によりプロトコル開始位置が不完全です",
    )
    fun http1BufferExceeded(): String = pick(
        "HTTP/1 reassembly buffer exceeded 512 KB",
        "HTTP/1 重组缓冲超过 512 KB",
        "HTTP/1 重組緩衝超過 512 KB",
        "HTTP/1 再構成バッファが 512 KB を超えました",
    )
    fun http2FrameResync(): String = pick(
        "HTTP/2 frame boundary resynced: bytes before offset retained, HPACK context reset",
        "HTTP/2 帧边界重同步：已保留偏移前原始字节，HPACK 上下文已重置",
        "HTTP/2 訊框邊界重同步：已保留偏移前原始位元組，HPACK 上下文已重設",
        "HTTP/2 フレーム境界を再同期しました: オフセット前の生バイトを保持し HPACK をリセット",
    )
    fun http2InvalidFrameHeader(): String = pick(
        "Invalid HTTP/2 frame header or exceeds negotiated limit; HPACK context reset",
        "HTTP/2 帧头无效或超过协商上限，HPACK 上下文已重置",
        "HTTP/2 訊框標頭無效或超過協商上限，HPACK 上下文已重設",
        "HTTP/2 フレームヘッダーが無効または上限超過のため HPACK をリセットしました",
    )
    fun http2MissingContinuation(): String = pick(
        "Missing CONTINUATION; HPACK header block cannot be decoded completely",
        "CONTINUATION 缺失，HPACK 头块无法完整解码",
        "CONTINUATION 缺失，HPACK 標頭區塊無法完整解碼",
        "CONTINUATION が欠損しているため HPACK ヘッダーブロックを完全にデコードできません",
    )
    fun http2InvalidDataPadding(): String = pick("Invalid DATA padding", "DATA padding 无效", "DATA padding 無效", "DATA padding が無効です")
    fun http2InvalidHeadersBlock(): String = pick(
        "HPACK header block too large or invalid HEADERS padding / priority",
        "HPACK 头块过大或 HEADERS padding / priority 无效",
        "HPACK 標頭區塊過大或 HEADERS padding / priority 無效",
        "HPACK ヘッダーブロック過大、または HEADERS padding / priority が無効です",
    )
    fun http2ContinuationError(): String = pick(
        "HPACK header block too large or missing HEADERS for CONTINUATION",
        "HPACK 头块过大或缺少 HEADERS，无法拼接 CONTINUATION",
        "HPACK 標頭區塊過大或缺少 HEADERS，無法拼接 CONTINUATION",
        "HPACK ヘッダーブロック過大、または CONTINUATION 用の HEADERS が欠損しています",
    )
    fun http2RstStream(): String = pick(
        "RST_STREAM: cancelled or reset by peer",
        "RST_STREAM：对端取消或重置",
        "RST_STREAM：對端取消或重設",
        "RST_STREAM: 対向によりキャンセルまたはリセットされました",
    )
    fun tlsMissingHpackBytes(missing: Int): String = pick(
        "TLS plaintext missing $missing bytes; subsequent HPACK header blocks may lack context",
        "TLS 明文缺少 $missing 字节，后续 HPACK 头块可能缺少上下文",
        "TLS 明文缺少 $missing 位元組，後續 HPACK 標頭區塊可能缺少上下文",
        "TLS 平文が $missing バイト欠損しているため、後続の HPACK コンテキストが不足する可能性があります",
    )
    fun tlsPlaintextLabel(): String = pick("TLS plaintext", "TLS 明文", "TLS 明文", "TLS 平文")
    fun wsCaptureGap(): String = pick(
        "WebSocket capture gap; stopped parsing affected direction",
        "WebSocket 捕获缺片，已停止解析缺片方向",
        "WebSocket 擷取缺片，已停止解析缺片方向",
        "WebSocket キャプチャ欠損のため該当方向の解析を停止しました",
    )
    fun wsUnsupportedFrame(): String = pick(
        "WebSocket contains oversized or unsupported frame",
        "WebSocket 含超限或不支持的帧",
        "WebSocket 含超限或不支援的訊框",
        "WebSocket に上限超過または未対応フレームが含まれています",
    )
    fun http1PrefixResync(): String = pick(
        "Unrecognized bytes before HTTP/1 start; prefix retained and resync attempted",
        "HTTP/1 起始位置前存在未识别字节；已保留前缀并尝试重同步",
        "HTTP/1 起始位置前存在未識別位元組；已保留前綴並嘗試重同步",
        "HTTP/1 開始前に未識別のバイトがあります。プレフィックスを保持して再同期を試みました",
    )
    fun tlsNoProtocolStart(): String = pick(
        "Protocol start not captured; content kept per connection and direction. Re-establish connection after starting capture",
        "未取得协议起始位置；内容按连接及方向保留。请在开始抓包后重新建立连接",
        "未取得協定起始位置；內容依連線與方向保留。請在開始抓包後重新建立連線",
        "プロトコル開始位置が未取得のため接続・方向ごとに保持しています。キャプチャ開始後に再接続してください",
    )
    fun http1NonStandardPrefixResync(): String = pick(
        "Non-standard HTTP/1 prefix; prefix retained and resync attempted",
        "非标准 HTTP/1 前缀；已保留前缀并尝试重同步",
        "非標準 HTTP/1 前綴；已保留前綴並嘗試重同步",
        "非標準の HTTP/1 プレフィックスです。プレフィックスを保持して再同期を試みました",
    )
    fun http1NonStandardMessage(): String = pick(
        "Non-standard HTTP/1 message; raw plaintext retained per connection and direction",
        "非标准 HTTP/1 报文；原始明文已按连接及方向保留",
        "非標準 HTTP/1 封包；原始明文已依連線與方向保留",
        "非標準の HTTP/1 メッセージです。生の平文を接続・方向ごとに保持しました",
    )
    fun http1ResponsePath(): String = pick("HTTP/1 response", "HTTP/1 响应", "HTTP/1 回應", "HTTP/1 レスポンス")
    fun hostFromSniNoRequest(): String = pick(
        "Host comes from this connection's TLS SNI; HTTP/1 request not yet captured",
        "目标来自本连接的 TLS SNI，尚未取得此连接的 HTTP/1 请求",
        "目標來自此連線的 TLS SNI，尚未取得此連線的 HTTP/1 請求",
        "ホストはこの接続の TLS SNI に基づきます（HTTP/1 リクエスト未取得）",
    )
    fun hostFromPeerNoRequest(): String = pick(
        "Host comes from this connection's peer address (no domain or SNI); HTTP/1 request not yet captured",
        "目标来自本连接的对端地址（未取得域名或 SNI），尚未取得此连接的 HTTP/1 请求",
        "目標來自此連線的對端位址（未取得網域或 SNI），尚未取得此連線的 HTTP/1 請求",
        "ホストはこの接続の対向アドレスです（ドメイン/SNI 未取得、HTTP/1 リクエスト未取得）",
    )
    fun hostFromSniNoHostHeader(): String = pick(
        "Host comes from this connection's TLS SNI; request did not include a Host header",
        "目标来自本连接的 TLS SNI，请求未携带 Host 头",
        "目標來自此連線的 TLS SNI，請求未攜帶 Host 標頭",
        "ホストはこの接続の TLS SNI に基づきます（リクエストに Host ヘッダーなし）",
    )
    fun hostFromPeerNoHostHeader(): String = pick(
        "Host comes from this connection's peer address (no domain or SNI); request did not include a Host header",
        "目标来自本连接的对端地址（未取得域名或 SNI），请求未携带 Host 头",
        "目標來自此連線的對端位址（未取得網域或 SNI），請求未攜帶 Host 標頭",
        "ホストはこの接続の対向アドレスです（ドメイン/SNI 未取得、Host ヘッダーなし）",
    )
    fun http1InvalidChunkSeparator(): String = pick("Invalid HTTP/1 chunk separator", "HTTP/1 chunk 分隔符无效", "HTTP/1 chunk 分隔符無效", "HTTP/1 チャンク区切りが無効です")
    fun http1InvalidChunkLength(): String = pick("Invalid HTTP/1 chunk length", "HTTP/1 chunk 长度无效", "HTTP/1 chunk 長度無效", "HTTP/1 チャンク長が無効です")
    fun http1CallExceeded(): String = pick(
        "TLS call exceeded 192 KB; HTTP/1 body incomplete",
        "TLS 调用超过 192 KB，HTTP/1 正文不完整",
        "TLS 呼叫超過 192 KB，HTTP/1 內文不完整",
        "TLS 呼び出しが 192 KB を超えたため HTTP/1 本文が不完全です",
    )
    fun hpackHistoryMissing(): String = pick("Historical HPACK compression context missing", "历史 HPACK 压缩上下文缺失", "歷史 HPACK 壓縮上下文缺失", "過去の HPACK 圧縮コンテキストが欠損しています")
    fun midConnectionPrefix(): String = pick("Captured mid-connection", "从连接中途捕获", "從連線中途擷取", "接続途中からキャプチャ")
    fun hpackStandaloneNote(prefix: String): String = pick(
        "$prefix: current header block decoded independently, historical HPACK context unknown",
        "$prefix：当前头块可独立解码，历史 HPACK 上下文未知",
        "$prefix：目前標頭區塊可獨立解碼，歷史 HPACK 上下文未知",
        "$prefix: 現在のヘッダーブロックは単独デコード可能ですが、過去の HPACK コンテキストは不明です",
    )
    fun hpackPartialMissingDynamic(count: Int): String = pick(
        "Decoded static and literal headers only; missing $count HPACK dynamic table entries",
        "仅解码静态及字面量头，缺少 $count 项 HPACK 动态表索引",
        "僅解碼靜態與字面標頭，缺少 $count 項 HPACK 動態表索引",
        "静的およびリテラルヘッダーのみデコード済み（HPACK 動的テーブル参照 $count 件不足）",
    )
    fun hpackPartialIncompleteCheck(): String = pick(
        "HPACK header block failed full validation; showing static and literal headers only",
        "HPACK 头块未通过完整校验，仅显示静态及字面量头",
        "HPACK 標頭區塊未通過完整校驗，僅顯示靜態與字面標頭",
        "HPACK ヘッダーブロックが完全検証に失敗したため、静的/リテラルヘッダーのみ表示しています",
    )
    fun hpackDecodeFailed(message: String?): String = pick(
        "HPACK decode failed: $message",
        "HPACK 解码失败：$message",
        "HPACK 解碼失敗：$message",
        "HPACK デコードに失敗しました: $message",
    )
    fun http2ServerPush(): String = pick("HTTP/2 server push", "HTTP/2 服务端推送", "HTTP/2 伺服器推送", "HTTP/2 サーバープッシュ")
    fun hostFromSniStream(): String = pick(
        "Host comes from this connection's TLS SNI; request host for this stream not yet captured",
        "目标来自本连接的 TLS SNI，尚未取得此流的请求主机名",
        "目標來自此連線的 TLS SNI，尚未取得此串流的請求主機名稱",
        "ホストはこの接続の TLS SNI に基づきます（このストリームのホスト名未取得）",
    )
    fun hostFromPeerStream(): String = pick(
        "Host comes from this connection's peer address (no domain or SNI)",
        "目标来自本连接的对端地址（未取得域名或 SNI）",
        "目標來自此連線的對端位址（未取得網域或 SNI）",
        "ホストはこの接続の対向アドレスです（ドメイン/SNI 未取得）",
    )
    fun ecaptureHttp2FramePath(): String = pick("HTTP/2 frame", "HTTP/2 协议帧", "HTTP/2 協定訊框", "HTTP/2 フレーム")
    fun ecaptureTlsEventPath(): String = pick("TLS plaintext event", "TLS 明文事件", "TLS 明文事件", "TLS 平文イベント")

    // --- RootCapture ---
    fun rootBatteryExemptTimeout(): String = pick("Could not refresh temporary battery exemption", "无法刷新临时省电豁免", "無法重新整理暫時省電豁免", "一時的な電池最適化除外を更新できませんでした")
    fun rootBatteryExemptFailed(detail: String): String = pick(
        "Temporary battery exemption not applied: $detail",
        "临时省电豁免未生效：$detail",
        "暫時省電豁免未生效：$detail",
        "一時的な電池最適化除外が適用されませんでした: $detail",
    )
    fun rootAbsolutePathsRequired(): String = pick(
        "Engine and TLS library must use absolute paths",
        "引擎和 TLS 库必须使用绝对路径",
        "引擎與 TLS 函式庫必須使用絕對路徑",
        "エンジンと TLS ライブラリには絶対パスが必要です",
    )
    fun rootAuthTimeout(): String = pick(
        "Root authorization timed out; allow uTap in your Root manager",
        "Root 授权超时，请在 Root 管理器中允许 uTap",
        "Root 授權逾時，請在 Root 管理器中允許 uTap",
        "Root 権限の許可がタイムアウトしました。Root マネージャーで uTap を許可してください",
    )
    fun rootDenied(output: String): String = pick("Root not granted: $output", "未获得 Root：$output", "未取得 Root：$output", "Root 権限がありません: $output")
    fun rootBinaryNotExecutable(path: String): String = pick("eCapture not executable: $path", "eCapture 不可执行：$path", "eCapture 無法執行：$path", "eCapture が実行できません: $path")
    fun rootLibraryNotReadable(path: String): String = pick("TLS library not readable: $path", "TLS 库不可读取：$path", "TLS 函式庫無法讀取：$path", "TLS ライブラリを読み取れません: $path")
    fun rootInspectSummary(kernel: String?, nonCore: Boolean): String = pick(
        "Root: granted\nKernel: $kernel\neCapture: v2.11.0 · executable\nTLS library: readable\nBTF: ${if (nonCore) "unavailable, using non-CO-RE" else "available, using CO-RE"}",
        "Root：已授权\n内核：$kernel\neCapture：v2.11.0 · 可执行\nTLS 库：可读取\nBTF：${if (nonCore) "无，使用 non-CO-RE" else "可用，使用 CO-RE"}",
        "Root：已授權\n核心：$kernel\neCapture：v2.11.0 · 可執行\nTLS 函式庫：可讀取\nBTF：${if (nonCore) "無，使用 non-CO-RE" else "可用，使用 CO-RE"}",
        "Root: 許可済み\nカーネル: $kernel\neCapture: v2.11.0 · 実行可能\nTLS ライブラリ: 読み取り可能\nBTF: ${if (nonCore) "なし（non-CO-RE 使用）" else "利用可能（CO-RE 使用）"}",
    )
    fun rootInvalidPid(): String = pick("PID must be a positive integer", "PID 必须是正整数", "PID 必須為正整數", "PID は正の整数である必要があります")
    fun rootLaunchingEngine(nonCore: Boolean, sslVersion: String, library: String): String = pick(
        "Starting bundled eCapture v2.11.0 · ${if (nonCore) "non-CO-RE" else "CO-RE"} · $sslVersion · $library",
        "启动内置 eCapture v2.11.0 · ${if (nonCore) "non-CO-RE" else "CO-RE"} · $sslVersion · $library",
        "啟動內建 eCapture v2.11.0 · ${if (nonCore) "non-CO-RE" else "CO-RE"} · $sslVersion · $library",
        "内蔵 eCapture v2.11.0 を起動中 · ${if (nonCore) "non-CO-RE" else "CO-RE"} · $sslVersion · $library",
    )
    fun rootCaptureGapLine(): String = pick(
        "CAPTURE_GAP: native event buffer dropped; restart capture to restore compression context",
        "CAPTURE_GAP：原生事件缓冲丢失，请重新开始抓包恢复压缩上下文",
        "CAPTURE_GAP：原生事件緩衝遺失，請重新開始抓包以恢復壓縮上下文",
        "CAPTURE_GAP: ネイティブイベントバッファが欠損しました。キャプチャを再開して圧縮コンテキストを復元してください",
    )
    fun rootTlsDecodeError(message: String?): String = pick("TLS decode error: $message", "TLS 解码错误：$message", "TLS 解碼錯誤：$message", "TLS デコードエラー: $message")
    fun rootCollectorExitedLog(): String = pick("APK TLS: connection collector exited", "APK TLS: 连接采集器退出", "APK TLS: 連線擷取器已退出", "APK TLS: 接続コレクターが終了しました")
    fun rootCollectorExitedError(): String = pick("Connection collector exited; check logs", "连接采集器退出，请查看日志", "連線擷取器已退出，請檢視日誌", "接続コレクターが終了しました。ログを確認してください")
    fun rootEventChannelClosed(code: Int, reason: String): String = pick("Event channel closed: $code $reason", "事件通道已关闭：$code $reason", "事件通道已關閉：$code $reason", "イベントチャネルが閉じられました: $code $reason")
    fun rootWaitingEventChannel(message: String?): String = pick("Waiting for event channel: $message", "等待事件通道：$message", "等待事件通道：$message", "イベントチャネル待機中: $message")
    fun rootEventChannelInterrupted(message: String?): String = pick("eCapture event channel interrupted: $message", "eCapture 事件通道中断：$message", "eCapture 事件通道中斷：$message", "eCapture イベントチャネルが中断されました: $message")
    fun rootInvalidPackageName(pkg: String): String = pick("Invalid package name: $pkg", "无效包名：$pkg", "無效套件名稱：$pkg", "無効なパッケージ名: $pkg")
    fun rootStopAppTimeout(): String = pick("Timed out stopping target app", "停止目标应用超时", "停止目標應用程式逾時", "対象アプリの停止がタイムアウトしました")
    fun rootStartAppFailed(): String = pick("Could not launch target app", "无法启动目标应用", "無法啟動目標應用程式", "対象アプリを起動できませんでした")

    // --- Domain Block Manager ---
    fun invalidDomain(): String = pick("Invalid domain", "无效域名", "無效網域", "無効なドメイン")
    fun blockNoActiveRules(): String = pick(
        "No enabled block rules; firewall chain cleared",
        "无启用的拦截规则，已清理防火墙链",
        "無啟用的攔截規則，已清理防火牆鏈",
        "有効なブロックルールがないためファイアウォールチェーンをクリアしました",
    )
    fun blockApplySummary(scope: String, activeRules: Int, ips: Int, dns: Int, unresolved: Int): String = pick(
        "$scope: applied $activeRules rule(s), blocked $ips IP(s), attempted $dns DNS match(es) (kernel-dependent), $unresolved unresolved domain(s)",
        "$scope：已应用 $activeRules 条规则，拦截 $ips 个 IP，尝试 $dns 条 DNS 匹配（依赖内核支持），$unresolved 个域名未解析",
        "$scope：已套用 $activeRules 條規則，攔截 $ips 個 IP，嘗試 $dns 條 DNS 符合（依核心支援），$unresolved 個網域未解析",
        "$scope: $activeRules 件のルールを適用、$ips IP をブロック、DNS 一致 $dns 件を試行（カーネル依存）、未解決ドメイン $unresolved 件",
    )
    fun blockCommandTimeout(): String = pick("Root firewall command timed out", "Root 防火墙命令超时", "Root 防火牆指令逾時", "Root ファイアウォールコマンドがタイムアウトしました")
    fun blockCommandFailed(message: String): String = pick(
        "Root firewall command failed: $message",
        "Root 防火墙命令失败：$message",
        "Root 防火牆指令失敗：$message",
        "Root ファイアウォールコマンドが失敗しました: $message",
    )

    // --- Replay & Scheduler ---
    fun invalidBase64Body(message: String?): String = pick(
        "Invalid Base64 request body: $message",
        "Base64 请求体格式无效：$message",
        "Base64 請求內文格式無效：$message",
        "Base64 リクエスト本文の形式が無効です: $message",
    )
    fun invalidHeaderLine(lineNumber: Int): String = pick(
        "Invalid header format on line $lineNumber; use Name: Value",
        "第 $lineNumber 行请求头格式无效，请使用 Name: Value",
        "第 $lineNumber 行標頭格式無效，請使用 Name: Value",
        "$lineNumber 行目のヘッダー形式が無効です（Name: Value 形式を使用）",
    )
    fun invalidUrlScheme(): String = pick(
        "URL must start with http:// or https://",
        "URL 必须以 http:// 或 https:// 开头",
        "URL 必須以 http:// 或 https:// 開頭",
        "URL は http:// または https:// で始める必要があります",
    )
    fun invalidUrlFormat(message: String?): String = pick(
        "Invalid URL format: $message",
        "URL 格式无效：$message",
        "URL 格式無效：$message",
        "URL 形式が無効です: $message",
    )
    fun bodyUnencodableCharset(charset: String): String = pick(
        "Request body contains characters that cannot be represented in $charset",
        "请求正文包含 $charset 无法表示的字符",
        "請求內文包含 $charset 無法表示的字元",
        "リクエスト本文に $charset で表現できない文字が含まれています",
    )
    fun responseInterrupted(message: String?): String = pick(
        "Response body interrupted: $message",
        "响应正文接收中断：$message",
        "回應內文接收中斷：$message",
        "レスポンス本文の受信が中断されました: $message",
    )
    fun bodyParseFailed(kindLabel: String, message: String?, fallback: String): String = pick(
        "Could not parse as $kindLabel: $message\n\n$fallback",
        "无法按 $kindLabel 解析：$message\n\n$fallback",
        "無法以 $kindLabel 解析：$message\n\n$fallback",
        "$kindLabel として解析できませんでした: $message\n\n$fallback",
    )
    fun replayRepeatMinOne(): String = pick("Repeat count must be at least 1", "重复次数至少为 1", "重複次數至少為 1", "繰り返し回数は 1 以上である必要があります")
    fun replayNegativeDelay(): String = pick("Delay cannot be negative", "延迟不能为负数", "延遲不可為負數", "遅延は負数にできません")

    // --- cURL Parser ---
    fun curlMissingEscapeAtEnd(): String = pick("Missing escape character at end of command", "命令末尾缺少转义字符", "指令結尾缺少跳脫字元", "コマンド末尾にエスケープ文字がありません")
    fun curlInvalidAnsiEscape(): String = pick("Invalid ANSI-C escape", "无效的 ANSI-C 转义", "無效的 ANSI-C 跳脫", "無効な ANSI-C エスケープ")
    fun curlUnclosedQuote(): String = pick("Unclosed quote", "引号未闭合", "引號未閉合", "引用符が閉じられていません")
    fun curlExpectedCommand(): String = pick("Enter a curl command", "请输入 curl 命令", "請輸入 curl 指令", "curl コマンドを入力してください")
    fun curlUnsupportedPipe(): String = pick("Unsupported pipe input", "不支持此管道输入", "不支援此管線輸入", "このパイプ入力は未対応です")
    fun curlFlagMissingArg(flag: String): String = pick("$flag is missing an argument", "$flag 缺少参数", "$flag 缺少參數", "$flag に引数がありません")
    fun curlHeaderNewline(): String = pick("Header cannot contain newlines", "请求头不能包含换行", "標頭不可包含換行", "ヘッダーに改行を含めることはできません")
    fun curlMissingOrDuplicatePipeBody(): String = pick("Missing or duplicate piped body", "缺少或重复使用管道正文", "缺少或重複使用管線內文", "パイプ本文が欠損または重複しています")
    fun curlExternalFileUnsupported(): String = pick("Reading external files is not supported", "不支持读取外部文件", "不支援讀取外部檔案", "外部ファイルの読み込みは未対応です")
    fun curlUnsupportedArg(arg: String): String = pick("Unsupported curl flag: $arg", "不支持的 curl 参数：$arg", "不支援的 curl 參數：$arg", "未対応の curl オプション: $arg")
    fun curlInvalidUrl(): String = pick(
        "URL must start with http:// or https:// and contain a valid host",
        "URL 必须以 http:// 或 https:// 开头并包含有效主机",
        "URL 必須以 http:// 或 https:// 開頭並包含有效主機",
        "URL は http:// または https:// で始まり有効なホストを含む必要があります",
    )
    fun curlInvalidHeader(): String = pick("Invalid header format", "请求头格式无效", "標頭格式無效", "ヘッダー形式が無効です")
    fun curlCannotCombinePipeBody(): String = pick(
        "Cannot combine piped bytes with other body or query parameters",
        "无法合并管道字节与其他正文或查询参数",
        "無法合併管線位元組與其他內文或查詢參數",
        "パイプバイトを他の本文またはクエリパラメーターと結合できません",
    )

    // --- HAR Importer / Codec / Stores ---
    fun harMissingHost(): String = pick("Request URL is missing host", "请求 URL 缺少主机", "請求 URL 缺少主機", "リクエスト URL にホストがありません")
    fun harOnlyHttpHttps(): String = pick("Only HTTP and HTTPS request URLs are supported", "仅支持 HTTP 和 HTTPS 请求 URL", "僅支援 HTTP 與 HTTPS 請求 URL", "HTTP および HTTPS のリクエスト URL のみ対応しています")
    fun harInvalidBase64(): String = pick("Invalid Base64 body encoding", "正文的 Base64 编码无效", "內文的 Base64 編碼無效", "本文の Base64 エンコードが無効です")
    fun harUnsupportedEncoding(encoding: String): String = pick("Unsupported HAR body encoding: $encoding", "不支持的 HAR 正文编码：$encoding", "不支援的 HAR 內文編碼：$encoding", "未対応の HAR 本文エンコード: $encoding")
    fun harMissingBody(): String = pick("HAR did not include body content", "HAR 未包含正文内容", "HAR 未包含內文內容", "HAR に本文が含まれていません")
    fun harUncompressedRawBody(): String = pick("HAR retained raw body that could not be decompressed", "HAR 保留了未能解压的原始正文", "HAR 保留了未能解壓的原始內文", "HAR に展開できなかった生本文が保持されています")
    fun jsonMustBeSingleObject(): String = pick("File must contain a single complete JSON object", "文件必须包含一个完整的 JSON 对象", "檔案必須包含一個完整的 JSON 物件", "ファイルには単一の完全な JSON オブジェクトが必要です")
    fun historyInvalidId(): String = pick("Invalid history record ID", "历史记录 ID 无效", "歷史記錄 ID 無效", "履歴 ID が無効です")
    fun historyNotFound(): String = pick("History record not found", "历史记录不存在", "歷史記錄不存在", "履歴が見つかりません")
    fun historyFull(): String = pick("History is full; delete manually saved records first", "历史记录已满，请先删除手动保存的记录", "歷史記錄已滿，請先刪除手動儲存的記錄", "履歴が上限に達しています。手動保存した履歴を先に削除してください")
    fun favoritesImportFailed(message: String?): String = pick("Favorite import failed: $message", "收藏导入失败：$message", "收藏匯入失敗：$message", "お気に入りのインポートに失敗しました: $message")

    // --- Crypto / Toolbox / Diff ---
    fun invalidHexEncoding(): String = pick("Invalid Hex encoding", "Hex 编码无效", "Hex 編碼無效", "無効な Hex エンコード")
    fun aesKeyLengthError(): String = pick("AES key length must be 16, 24, or 32 bytes", "AES 密钥长度必须为 16、24 或 32 字节", "AES 金鑰長度必須為 16、24 或 32 位元組", "AES 鍵長は 16・24・32 バイトである必要があります")
    fun gcmNeedsIv(): String = pick("GCM requires an IV", "GCM 需要 IV", "GCM 需要 IV", "GCM には IV が必要です")
    fun cbcIvLengthError(): String = pick("CBC IV must be 16 bytes", "CBC 的 IV 必须为 16 字节", "CBC 的 IV 必須為 16 位元組", "CBC の IV は 16 バイトである必要があります")
    fun gcmIvPrefixLengthError(): String = pick("GCM IV prefix must be 12 bytes", "GCM 的 IV 前缀必须为 12 字节", "GCM 的 IV 前綴必須為 12 位元組", "GCM の IV プレフィックスは 12 バイトである必要があります")
    fun ciphertextIvPrefixIncomplete(): String = pick("IV prefix in ciphertext is incomplete", "密文中的 IV 前缀不完整", "密文中的 IV 前綴不完整", "暗号文内の IV プレフィックスが不完全です")
    fun jsonBodyIncomplete(): String = pick("JSON body is incomplete or contains trailing content", "JSON 正文不完整或含有额外内容", "JSON 內文不完整或包含額外內容", "JSON 本文が不完全または余分な内容を含んでいます")
    fun jsonPathInvalid(): String = pick("Invalid JSON field path", "JSON 字段路径无效", "JSON 欄位路徑無效", "JSON フィールドパスが無効です")
    fun jsonPathInvalidAt(pos: Int): String = pick("Invalid JSON field path (position $pos)", "JSON 字段路径无效（位置 $pos）", "JSON 欄位路徑無效（位置 $pos）", "JSON フィールドパスが無効です（位置 $pos）")
    fun jsonPathExpectsObject(): String = pick("Path requires a JSON object", "路径需要 JSON 对象", "路徑需要 JSON 物件", "パスには JSON オブジェクトが必要です")
    fun jsonPathExpectsArray(): String = pick("Path requires a JSON array", "路径需要 JSON 数组", "路徑需要 JSON 陣列", "パスには JSON 配列が必要です")
    fun jsonFieldMustBeString(): String = pick("JSON field must be a string", "JSON 字段必须为字符串", "JSON 欄位必須為字串", "JSON フィールドは文字列である必要があります")
    fun jwtThreeParts(): String = pick("JWT must have three parts", "JWT 应包含三段", "JWT 應包含三段", "JWT は 3 つのパートで構成される必要があります")
    fun timestampMustBeInt(): String = pick("Enter an integer timestamp", "请输入整数时间戳", "請輸入整數時間戳記", "整数のタイムスタンプを入力してください")
    fun cipherOutputEncodingError(): String = pick("Choose Base64 or Hex for ciphertext output", "密文输出请选择 Base64 或 Hex", "密文輸出請選擇 Base64 或 Hex", "暗号文出力には Base64 または Hex を選択してください")
    fun invalidBase64BodyDiff(encoded: String): String = pick("Invalid Base64 body\n$encoded", "Base64 正文无效\n$encoded", "Base64 內文無效\n$encoded", "Base64 本文が無効です\n$encoded")

    // --- Web Inspector Server API ---
    fun webInvalidToken(): String = pick("Invalid or missing access token", "无效或缺失访问口令 (token)", "無效或缺失存取權杖 (token)", "アクセストークンが無効または不足しています")
    fun webPacketNotFound(): String = pick("Packet not found", "未找到对应报文", "找不到對應封包", "該当パケットが見つかりません")
    fun webCodeGenFailed(): String = pick("Could not generate code", "无法生成代码", "無法產生程式碼", "コードを生成できませんでした")
}
