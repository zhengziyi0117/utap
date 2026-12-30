package dev.utap.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.utap.AppLanguage
import dev.utap.R
import dev.utap.data.*

@StringRes
fun ThemeMode.labelRes(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.theme_system
    ThemeMode.LIGHT -> R.string.theme_light
    ThemeMode.DARK -> R.string.theme_dark
}

@StringRes
fun HistoryRetention.labelRes(): Int = when (this) {
    HistoryRetention.MANUAL -> R.string.retention_manual
    HistoryRetention.DAYS_7 -> R.string.retention_7d
    HistoryRetention.DAYS_30 -> R.string.retention_30d
    HistoryRetention.FOREVER -> R.string.retention_forever
}

@StringRes
fun SearchArea.labelRes(): Int = when (this) {
    SearchArea.URL -> R.string.search_area_url
    SearchArea.HEADERS -> R.string.search_area_headers
    SearchArea.BODY -> R.string.search_area_body
    SearchArea.ALL -> R.string.search_area_all
}

@StringRes
fun RequestOrder.labelRes(): Int = when (this) {
    RequestOrder.NEWEST -> R.string.order_newest
    RequestOrder.OLDEST -> R.string.order_oldest
    RequestOrder.SIZE -> R.string.order_size
}

@StringRes
fun BodyKind.labelRes(): Int? = when (this) {
    BodyKind.IMAGE -> R.string.body_kind_image
    BodyKind.FORM -> R.string.body_kind_form
    BodyKind.TEXT -> R.string.body_kind_text
    BodyKind.BINARY -> R.string.body_kind_binary
    else -> null
}

@Composable
fun BodyKind.displayLabel(): String = labelRes()?.let { stringResource(it) } ?: label

@StringRes
fun HighlightColor.labelRes(): Int = when (this) {
    HighlightColor.RED -> R.string.highlight_red
    HighlightColor.AMBER -> R.string.highlight_amber
    HighlightColor.BLUE -> R.string.highlight_blue
    HighlightColor.GREEN -> R.string.highlight_green
    HighlightColor.GRAY -> R.string.highlight_gray
}

@StringRes
fun ReplayBodyMode.labelRes(): Int = when (this) {
    ReplayBodyMode.TEXT -> R.string.replay_body_text
    ReplayBodyMode.BASE64 -> R.string.replay_body_base64
}

@StringRes
fun ReplayProtocolMode.labelRes(): Int = when (this) {
    ReplayProtocolMode.AUTO -> R.string.replay_proto_auto
    ReplayProtocolMode.HTTP_1_1 -> R.string.replay_proto_h1
}

@StringRes
fun ReplayTaskStatus.labelRes(): Int = when (this) {
    ReplayTaskStatus.RUNNING -> R.string.task_status_running
    ReplayTaskStatus.PAUSED -> R.string.task_status_paused
    ReplayTaskStatus.COMPLETED -> R.string.task_status_completed
    ReplayTaskStatus.CANCELLED -> R.string.task_status_cancelled
}

@Composable
fun CryptoEncoding.displayLabel(): String = when (this) {
    CryptoEncoding.UTF8 -> stringResource(R.string.crypto_enc_utf8)
    CryptoEncoding.BASE64 -> "Base64"
    CryptoEncoding.HEX -> "Hex"
}

@StringRes
fun CryptoScope.labelRes(): Int = when (this) {
    CryptoScope.BOTH -> R.string.crypto_scope_both
    CryptoScope.REQUEST -> R.string.crypto_scope_req
    CryptoScope.RESPONSE -> R.string.crypto_scope_resp
}

@StringRes
fun BodyTransformTool.labelRes(): Int = when (this) {
    BodyTransformTool.JSON_FORMAT -> R.string.transform_json_format
    BodyTransformTool.BASE64_DECODE -> R.string.transform_b64_decode
    BodyTransformTool.BASE64_ENCODE -> R.string.transform_b64_encode
    BodyTransformTool.URL_DECODE -> R.string.transform_url_decode
    BodyTransformTool.URL_ENCODE -> R.string.transform_url_encode
    BodyTransformTool.TEXT_TO_HEX -> R.string.transform_text_to_hex
    BodyTransformTool.HEX_TO_TEXT -> R.string.transform_hex_to_text
    BodyTransformTool.GZIP_DECOMPRESS -> R.string.transform_gzip
    BodyTransformTool.BROTLI_DECOMPRESS -> R.string.transform_brotli
    BodyTransformTool.PROTOBUF -> R.string.transform_protobuf
}

@Composable
fun AppLanguage.displayName(): String =
    if (this == AppLanguage.SYSTEM) stringResource(R.string.language_follow_system) else nativeName

@Composable
fun displayHost(host: String): String =
    if (AppI18n.isUnknownHost(host)) stringResource(R.string.common_unknown_host) else host

@Composable
fun displayPath(path: String): String =
    if (AppI18n.isUnknownTlsPath(path)) stringResource(R.string.common_unknown_tls_path) else path

@Composable
fun displayPath(packet: Packet, includeStreamId: Boolean = false): String {
    if (AppI18n.isUnknownTlsPath(packet.path)) return stringResource(R.string.common_unknown_tls_path)
    if (AppI18n.isPlaceholderHttp2Path(packet.path)) {
        val kind = RequestFilter.responseKind(packet) ?: RequestFilter.requestKind(packet)
        val kindLabel = kind?.displayLabel()
        val base = if (!kindLabel.isNullOrBlank()) {
            stringResource(R.string.common_missing_path_kind, kindLabel)
        } else {
            stringResource(R.string.common_missing_path)
        }
        val streamId = packet.streamId ?: AppI18n.placeholderHttp2StreamId(packet.path)
        return if (includeStreamId && streamId != null) {
            stringResource(R.string.common_missing_path_stream, base, streamId)
        } else {
            base
        }
    }
    return packet.path
}

@Composable
fun displayHostLine(packet: Packet): String {
    val host = displayHost(packet.host)
    if (AppI18n.isPlaceholderHttp2Path(packet.path)) {
        val streamId = packet.streamId ?: AppI18n.placeholderHttp2StreamId(packet.path)
        if (streamId != null) {
            return "$host · ${stringResource(R.string.common_stream_tag, streamId)}"
        }
    }
    return host
}

@Composable
fun displayHostAndPath(packet: Packet): String {
    val host = displayHost(packet.host)
    val path = displayPath(packet)
    return if (path.startsWith("/") || path.startsWith("?")) "$host$path" else "$host · $path"
}

@Composable
fun displayDirection(direction: String): String = AppI18n.displayDirection(direction)

@Composable
fun displayAppName(packet: Packet): String =
    if (AppI18n.isUnknownAppWithPid(packet.app)) stringResource(R.string.common_unknown_app_pid, packet.pid)
    else packet.app
