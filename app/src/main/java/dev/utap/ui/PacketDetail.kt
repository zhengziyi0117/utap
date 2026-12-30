package dev.utap.ui

import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.WrapText
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.annotation.StringRes
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.utap.R
import dev.utap.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Base64

private enum class DetailTab(@get:StringRes val labelRes: Int) {
    REQUEST(R.string.detail_tab_request),
    RESPONSE(R.string.detail_tab_response),
    WEBSOCKET(R.string.detail_tab_ws),
    COOKIES(R.string.detail_tab_cookies),
    RAW(R.string.detail_tab_raw),
    INFO(R.string.detail_tab_info),
}

private enum class BodyViewMode(@get:StringRes val labelRes: Int?) {
    PREVIEW(R.string.common_preview),
    TEXT(R.string.common_text),
    HEX(R.string.common_hex),
    BASE64(null),
}

@Composable private fun BodyViewMode.displayLabel(): String = labelRes?.let { stringResource(it) } ?: "Base64"

private data class RenderedBody(val text: String, val structured: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun PacketDetail(
    packet: Packet, onClose: () -> Unit, onDomain: (String, Boolean) -> Unit = { _, _ -> },
    isFavorited: Boolean = false, onToggleFavorite: (() -> Unit)? = null,
    cryptoRules: List<CryptoRule> = emptyList(),
    onExportSingleHar: ((Packet) -> Unit)? = null,
    onSaveBodyBytes: ((suggestedName: String, mimeType: String, bytes: ByteArray) -> Unit)? = null,
    expanded: Boolean = false,
) {
    val isWebSocket = packet.webSocketMessages.isNotEmpty() || packet.protocol.equals("WSS", true)
    val cookies = remember(packet.requestHeaders, packet.responseHeaders) { CookieParser.parse(packet) }
    val tabs = remember(isWebSocket, cookies.totalCount > 0) {
        DetailTab.entries.filter {
            when (it) {
                DetailTab.WEBSOCKET -> isWebSocket
                DetailTab.COOKIES -> cookies.totalCount > 0
                else -> true
            }
        }
    }
    // Live response and WebSocket updates must not take the reader off the current tab.
    var selection by rememberSaveable(packet.id) {
        mutableStateOf(when {
            packet.webSocketMessages.isNotEmpty() -> DetailTab.WEBSOCKET
            packet.response.isNotBlank() -> DetailTab.RESPONSE
            else -> DetailTab.REQUEST
        })
    }
    val tab = selection.takeIf { it in tabs } ?: DetailTab.REQUEST
    val tabState = key(packet.id) { rememberSaveableStateHolder() }
    var domainMenu by remember(packet.id) { mutableStateOf(false) }
    var showReplay by remember(packet.id) { mutableStateOf(false) }
    var tools by remember(packet.id) { mutableStateOf<String?>(null) }
    var copiedKey by remember(packet.id, tab) { mutableStateOf("") }
    var codeMenu by remember(packet.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val appDisplay = displayAppName(packet)
    val hostDisplay = displayHost(packet.host)
    val pathDisplay = displayPath(packet, includeStreamId = true)
    val directionDisplay = displayDirection(packet.direction)
    LaunchedEffect(copiedKey) {
        if (copiedKey.isNotEmpty()) {
            delay(1800)
            copiedKey = ""
        }
    }
    fun copy(key: String, clipLabel: String, text: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(clipLabel, text)))
            copiedKey = key
        }
    }
    fun withCode(language: CodeLanguage, action: (String) -> Unit) {
        scope.launch {
            val code = withContext(Dispatchers.Default) { runCatching { CodeGenerator.generate(packet, language) } }
            code.mapCatching(action).onFailure {
                Toast.makeText(context, it.localizedMessage ?: context.getString(R.string.action_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }
    if (showReplay) ReplayDialog(packet) { showReplay = false }
    tools?.let { initial ->
        ModalBottomSheet(
            onDismissRequest = { tools = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.surface,
        ) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(horizontal = 16.dp)) {
                ToolsWorkbench(initial, wide = false, onBack = { tools = null })
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(hostDisplay, Modifier.weight(1f),
                style = if (expanded) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (onToggleFavorite != null) IconButton(onClick = onToggleFavorite) {
                Icon(if (isFavorited) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    stringResource(if (isFavorited) R.string.packet_unfavorite else R.string.packet_favorite),
                    tint = if (isFavorited) LocalUTapColors.current.warning else colors.onSurfaceVariant)
            }
            if (expanded) IconButton(onClick = { showReplay = true }) {
                Icon(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.packet_edit_replay))
            }
            Box {
                IconButton(onClick = { domainMenu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.detail_more_actions), Modifier.size(22.dp)) }
                DropdownMenu(expanded = domainMenu, onDismissRequest = { domainMenu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.detail_copy_code)) }, onClick = {
                        domainMenu = false
                        codeMenu = true
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.packet_only_domain)) }, onClick = { domainMenu = false; onDomain(packet.host, false) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.packet_exclude_domain)) }, onClick = { domainMenu = false; onDomain(packet.host, true) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.packet_copy_url)) }, onClick = {
                        domainMenu = false
                        copy("url", "URL", PacketActions.url(packet))
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.detail_share_system)) }, onClick = {
                        domainMenu = false
                        withCode(CodeLanguage.CURL) { curl ->
                            val summary = "$appDisplay · ${packet.method} · ${packet.status ?: directionDisplay}"
                            val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, "$summary\n${PacketActions.url(packet)}\n\n$curl")
                            context.startActivity(Intent.createChooser(intent, context.getString(R.string.detail_share_title)))
                        }
                    })
                    if (onExportSingleHar != null) DropdownMenuItem(text = { Text(stringResource(R.string.detail_export_single_har)) }, onClick = {
                        domainMenu = false
                        onExportSingleHar(packet)
                    })
                }
                DropdownMenu(expanded = codeMenu, onDismissRequest = { codeMenu = false }) {
                    CodeLanguage.entries.forEach { language ->
                        DropdownMenuItem(text = { Text(language.label) }, onClick = {
                            codeMenu = false
                            withCode(language) { copy("code:${language.name}", language.label, it) }
                        })
                    }
                }
            }
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, stringResource(R.string.detail_close), Modifier.size(22.dp)) }
        }
        AnimatedVisibility(visible = !expanded) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tag(packet.method, methodColor(packet.method))
                    SelectionContainer {
                        Text(pathDisplay, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tag(packet.status?.toString() ?: directionDisplay, statusColor(packet.status))
                    SmallLabel(listOfNotNull(packet.protocol, packet.durationMs?.let { "${it} ms" }, formatBytes(packet.bytes))
                        .joinToString("  ·  "), maxLines = 1)
                }
            }
        }
        PrimaryScrollableTabRow(edgePadding = 0.dp, selectedTabIndex = tabs.indexOf(tab), containerColor = Color.Transparent) {
            tabs.forEach { item ->
                val count = when (item) {
                    DetailTab.WEBSOCKET -> packet.webSocketMessages.size
                    DetailTab.COOKIES -> cookies.totalCount
                    else -> 0
                }
                val base = stringResource(item.labelRes)
                val label = if (count > 0) "$base ($count)" else base
                Tab(selected = tab == item, onClick = { selection = item }, text = { Text(label, maxLines = 1) },
                    selectedContentColor = colors.primary, unselectedContentColor = colors.onSurfaceVariant)
            }
        }
        tabState.SaveableStateProvider("${packet.id}:${tab.name}") {
            val scroll = when (tab) {
                DetailTab.REQUEST, DetailTab.RESPONSE, DetailTab.RAW -> Modifier
                else -> Modifier.verticalScroll(rememberScrollState())
            }
            Column(Modifier.fillMaxWidth().weight(1f).then(scroll)) {
                when (tab) {
                    DetailTab.INFO -> PacketInfo(packet)
                    DetailTab.COOKIES -> PacketCookiesTab(cookies, ::copy)
                    DetailTab.WEBSOCKET -> PacketWebSocketTab(packet.webSocketMessages, ::copy)
                    DetailTab.REQUEST, DetailTab.RESPONSE, DetailTab.RAW ->
                        PacketBody(packet, tab, copiedKey, cryptoRules, onSaveBodyBytes, onTools = { tools = it }, onCopy = ::copy)
                }
            }
        }
        AnimatedVisibility(visible = !expanded) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(modifier = Modifier.weight(1f), onClick = {
                    withCode(CodeLanguage.CURL) { copy("code:CURL", "cURL", it) }
                }) {
                    Text(stringResource(if (copiedKey == "code:CURL") R.string.detail_code_copied else R.string.packet_copy_curl))
                }
                Button(modifier = Modifier.weight(1f), onClick = { showReplay = true }) {
                    Text(stringResource(R.string.packet_edit_replay))
                }
            }
        }
    }
}

@Composable private fun PacketWebSocketTab(messages: List<WebSocketMessage>, onCopy: (String, String, String) -> Unit) {
    var outgoing by remember { mutableStateOf<Boolean?>(null) }
    var query by remember { mutableStateOf("") }
    val clock = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    val visible = remember(messages, outgoing, query) {
        val needle = query.trim()
        messages.withIndex().filter { (_, msg) ->
            (outgoing == null || outgoing == msg.outgoing) &&
                (msg.textPreview.contains(needle, ignoreCase = true) || msg.opcodeName.contains(needle, ignoreCase = true))
        }.sortedBy { it.value.timestamp }.takeLast(200)
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                null to R.string.detail_ws_all,
                true to R.string.detail_ws_send,
                false to R.string.detail_ws_recv,
            ).forEach { (direction, labelRes) ->
                FilterChip(selected = outgoing == direction, onClick = { outgoing = direction }, label = { Text(stringResource(labelRes)) })
            }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.detail_ws_search)) })
        if (messages.isEmpty()) EmptyState(Icons.Outlined.SyncAlt, stringResource(R.string.detail_ws_empty_title), stringResource(R.string.detail_ws_empty_desc))
        else if (visible.isEmpty()) SmallLabel(stringResource(R.string.detail_ws_no_match))
        visible.forEach { (index, msg) ->
            key(index, msg) { WebSocketCard(msg, remember(msg.timestamp) { clock.format(Date(msg.timestamp)) }, onCopy) }
        }
    }
}

private fun webSocketPayload(msg: WebSocketMessage, hex: Boolean, badBase64Msg: String, preview: Boolean = false): String {
    if (!hex && msg.textPreview.isNotEmpty() && preview) return msg.textPreview.take(512)
    val encoded = if (preview) msg.payloadBase64.take(64) else msg.payloadBase64
    val bytes = try {
        Base64.getDecoder().decode(encoded)
    } catch (_: IllegalArgumentException) {
        return badBase64Msg
    }
    if (hex) {
        val digits = "0123456789abcdef"
        return buildString {
            bytes.forEachIndexed { index, byte ->
                if (index > 0) append(if (index % 16 == 0) '\n' else ' ')
                val value = byte.toInt() and 255
                append(digits[value ushr 4]).append(digits[value and 15])
            }
        }
    }
    val text = if (msg.opcode == 8 || bytes.isEmpty()) msg.textPreview else bytes.toString(Charsets.UTF_8)
    return if (!preview && text.trimStart().firstOrNull() in listOf('{', '['))
        runCatching { BodyInspection.pretty(text) }.getOrDefault(text) else text
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun WebSocketCard(msg: WebSocketMessage, time: String, onCopy: (String, String, String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var hex by remember { mutableStateOf(msg.opcode != 1 && msg.textPreview.isEmpty()) }
    val badBase64Msg = stringResource(R.string.detail_ws_bad_b64)
    val content = remember(msg, expanded, hex, badBase64Msg) { webSocketPayload(msg, hex, badBase64Msg, preview = !expanded) }
    Card(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Tag(stringResource(if (msg.outgoing) R.string.detail_ws_send else R.string.detail_ws_recv),
                        if (msg.outgoing) TagTone.Info else TagTone.Success)
                    Tag(msg.opcodeName, TagTone.Neutral)
                    SmallLabel(time)
                    SmallLabel(formatBytes(msg.byteCount.toLong()))
                    if (msg.truncated) Tag(stringResource(R.string.detail_ws_truncated), TagTone.Warning)
                }
                IconButton(onClick = { onCopy("ws", "WebSocket", if (expanded) content else webSocketPayload(msg, hex, badBase64Msg)) }) {
                    Icon(Icons.Outlined.ContentCopy, stringResource(R.string.detail_ws_copy_frame), Modifier.size(18.dp))
                }
            }
            if (expanded) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(!hex, { hex = false }, label = { Text(stringResource(R.string.common_text)) })
                    FilterChip(hex, { hex = true }, label = { Text(stringResource(R.string.common_hex)) })
                }
            }
            Text(content.ifEmpty { stringResource(R.string.detail_ws_empty_payload) }, fontFamily = Mono, style = MaterialTheme.typography.bodySmall,
                maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun PacketCookiesTab(cookies: PacketCookies, onCopy: (String, String, String) -> Unit) {
    if (cookies.totalCount == 0) {
        EmptyState(Icons.Outlined.Cookie, stringResource(R.string.detail_cookies_empty_title), stringResource(R.string.detail_cookies_empty_desc))
        return
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.detail_cookies_req, cookies.request.size), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(enabled = cookies.request.isNotEmpty(), onClick = {
                        onCopy("cookie", "Cookie", cookies.request.joinToString("; ") { "${it.name}=${it.value}" })
                    }) { Text(stringResource(R.string.detail_cookies_copy_all)) }
                }
                cookies.request.forEach { cookie ->
                    CookieRow(cookie.name, cookie.value) { onCopy("cookie:${cookie.name}", cookie.name, "${cookie.name}=${cookie.value}") }
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(stringResource(R.string.detail_cookies_resp, cookies.response.size), style = MaterialTheme.typography.titleSmall)
                cookies.response.forEach { cookie ->
                    CookieRow(cookie.name, cookie.value) { onCopy("set_cookie:${cookie.name}", "Set-Cookie", cookie.raw) }
                    val attrs = buildList {
                        listOf("Domain" to cookie.domain, "Path" to cookie.path, "Max-Age" to cookie.maxAge,
                            "Expires" to cookie.expires, "SameSite" to cookie.sameSite).forEach { (key, value) ->
                            if (value.isNotBlank()) add("$key=$value")
                        }
                        if (cookie.httpOnly) add("HttpOnly")
                        if (cookie.secure) add("Secure")
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        attrs.forEach { attr ->
                            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                                Text(attr, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun CookieRow(name: String, value: String, copy: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            SelectionContainer { Text("$name = $value", style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono)) }
        }
        IconButton(onClick = copy) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.action_copy_label, name), Modifier.size(18.dp)) }
    }
}

@Composable private fun PacketInfo(packet: Packet) {
    val colors = MaterialTheme.colorScheme
    val appDisplay = displayAppName(packet)
    val appLabel = stringResource(R.string.detail_info_app)
    val pkgLabel = stringResource(R.string.detail_info_pkg)
    val unidentified = stringResource(R.string.detail_info_unidentified)
    val threadLabel = stringResource(R.string.detail_info_thread)
    val timeLabel = stringResource(R.string.detail_info_time)
    val protocolLabel = stringResource(R.string.detail_info_protocol)
    val tlsConnLabel = stringResource(R.string.detail_info_tls_conn)
    val transferLabel = stringResource(R.string.detail_info_transfer_state)
    val reqState = stringResource(if (packet.requestComplete) R.string.detail_state_complete else R.string.detail_state_open)
    val respState = stringResource(if (packet.responseComplete) R.string.detail_state_complete else R.string.detail_state_open)
    val transferVal = stringResource(R.string.detail_info_transfer_val, reqState, respState)
    val fields = remember(packet, appDisplay, appLabel, pkgLabel, unidentified, threadLabel, timeLabel, protocolLabel, tlsConnLabel, transferLabel, transferVal) {
        buildList {
            add(appLabel to appDisplay)
            add(pkgLabel to packet.packageName.ifBlank { unidentified })
            add("UID / PID" to "${packet.uid ?: "?"} / ${packet.pid}")
            add(threadLabel to packet.threadName)
            add(timeLabel to timeOf(packet.timestamp))
            add(protocolLabel to packet.protocol)
            add(tlsConnLabel to packet.connectionId.ifBlank { packet.nativeUuid })
            packet.streamId?.let {
                add("HTTP/2 stream" to it.toString())
                add(transferLabel to transferVal)
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PacketNotice(packet)
        Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                fields.forEachIndexed { index, (label, value) ->
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                        SmallLabel(label, Modifier.weight(.36f))
                        Box(Modifier.weight(.64f)) {
                            SelectionContainer { Text(value.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun PacketNotice(packet: Packet) {
    if (!packet.truncated && packet.decodingNote.isBlank()) return
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.errorContainer, contentColor = colors.onErrorContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (packet.truncated) Text(stringResource(R.string.detail_truncated_notice), style = MaterialTheme.typography.bodySmall)
            if (packet.decodingNote.isNotBlank()) Text(packet.decodingNote, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable private fun PacketBody(packet: Packet, tab: DetailTab, copiedKey: String,
    cryptoRules: List<CryptoRule>, onSaveBodyBytes: ((String, String, ByteArray) -> Unit)?, onTools: (String) -> Unit, onCopy: (String, String, String) -> Unit) {
    val raw = tab == DetailTab.RAW
    val body64 = when (tab) { DetailTab.REQUEST -> packet.requestBodyBase64; DetailTab.RESPONSE -> packet.responseBodyBase64; else -> packet.payloadBase64 }
    val headers = when (tab) { DetailTab.REQUEST -> packet.requestHeaders; DetailTab.RESPONSE -> packet.responseHeaders; else -> "" }
    val fallback = when (tab) { DetailTab.REQUEST -> packet.request; DetailTab.RESPONSE -> packet.response; else -> "" }
    val bytes = remember(body64) { runCatching { Base64.getDecoder().decode(body64) }.getOrNull() }
    var view by rememberSaveable { mutableStateOf(if (raw) BodyViewMode.HEX else BodyViewMode.PREVIEW) }
    var overrideKind by rememberSaveable { mutableStateOf<BodyKind?>(null) }
    var menu by remember { mutableStateOf(false) }
    // Keep pasted payloads out of the saved state without limiting live searches.
    var find by rememberSaveable(stateSaver = Saver<String, String>(
        save = { if (it.length <= 4096) it else "" }, restore = { it },
    )) { mutableStateOf("") }
    var showFind by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current

    val alreadyDecoded = if (tab == DetailTab.REQUEST) packet.requestBodyDecoded else packet.responseBodyDecoded
    val prepared = key(bytes, headers, alreadyDecoded) {
        produceState<PreparedBody?>(null) {
            if (!raw && bytes != null && bytes.isNotEmpty()) value = withContext(Dispatchers.Default) { BodyPreview.prepare(bytes, headers, alreadyDecoded) }
        }.value
    }
    val matchedRule = remember(packet, tab, cryptoRules) {
        if (raw) null else RequestCryptoEngine.findMatchingRule(PacketActions.url(packet), isResponse = tab == DetailTab.RESPONSE, rules = cryptoRules)
    }
    val decryptResult = key(prepared, matchedRule, headers) {
        produceState<Result<DecryptedBodyResult>?>(null) {
            if (matchedRule != null && bytes != null && bytes.isNotEmpty() && prepared != null) {
                value = withContext(Dispatchers.Default) { RequestCryptoEngine.decryptPayload(prepared.bytes, headers, matchedRule) }
            }
        }.value
    }
    var showDecrypted by rememberSaveable(packet.id, tab, matchedRule?.id) { mutableStateOf(true) }
    val decrypted = decryptResult?.getOrNull()
    val plaintext = decrypted?.plaintext?.takeIf { showDecrypted }
    val kind = overrideKind ?: prepared?.kind
    val kindLabel = kind?.displayLabel()
    val badB64Text = stringResource(R.string.detail_bad_b64)
    val notCapturedText = stringResource(R.string.detail_not_captured)
    val emptyBodyText = stringResource(R.string.common_empty_body)
    val renderedBody = if (plaintext != null) RenderedBody(plaintext, structured = false) else key(bytes, headers, fallback, view, prepared, kind, kindLabel, badB64Text, notCapturedText, emptyBodyText) {
        produceState<RenderedBody?>(null) {
            value = withContext(Dispatchers.Default) {
                when {
                    view == BodyViewMode.BASE64 -> RenderedBody(body64, structured = false)
                    bytes == null -> RenderedBody(badB64Text, structured = false)
                    bytes.isEmpty() -> RenderedBody(if (headers.isBlank()) fallback.ifBlank { notCapturedText } else emptyBodyText, structured = false)
                    view == BodyViewMode.HEX -> RenderedBody(BodyInspection.hex(bytes), structured = false)
                    prepared == null || kind == null -> null
                    prepared.error.isNotBlank() -> RenderedBody(prepared.error + "\n\n" + BodyInspection.hex(bytes), structured = false)
                    view == BodyViewMode.TEXT -> RenderedBody(prepared.text, structured = false)
                    else -> runCatching { RenderedBody(BodyPreview.format(prepared, headers, kind), structured = true) }
                        .getOrElse {
                            val label = kindLabel ?: kind.label
                            RenderedBody(context.getString(R.string.detail_parse_failed, label, it.message.orEmpty(), prepared.text), structured = false)
                        }
                }
            }
        }.value
    }
    val rendered = renderedBody?.text
    var wordWrap by rememberSaveable { mutableStateOf(false) }
    var caseSensitive by rememberSaveable { mutableStateOf(false) }
    var useRegex by rememberSaveable { mutableStateOf(false) }
    val pattern = remember(find, caseSensitive, useRegex) {
        if (find.isEmpty()) null else compileSearchRegex(if (useRegex) find else Regex.escape(find), caseSensitive)
    }
    val matches = key(pattern, rendered) {
        produceState<List<IntRange>>(emptyList()) {
            val regex = pattern?.getOrNull()
            if (regex != null && rendered != null) value = withContext(Dispatchers.Default) {
                regex.findAll(rendered).take(2000).map { it.range }.toList()
            }
        }.value
    }
    var activeMatchIdx by remember(find, useRegex, caseSensitive, rendered) { mutableIntStateOf(0) }
    var navigationRequest by remember(find, useRegex, caseSensitive, rendered) { mutableIntStateOf(0) }
    fun moveMatch(delta: Int) {
        if (matches.isEmpty()) return
        focus.clearFocus()
        activeMatchIdx = (activeMatchIdx + delta + matches.size) % matches.size
        navigationRequest++
    }
    val activeLine = remember(rendered, matches, activeMatchIdx) {
        matches.getOrNull(activeMatchIdx)?.let { match ->
            var line = 1
            if (rendered != null) for (i in 0 until match.first) if (rendered[i] == '\n') line++
            line
        }
    }
    val contentClipLabel = stringResource(R.string.detail_content_label)
    val onlyMetadata = !raw && bytes?.isEmpty() == true && headers.isNotBlank()
    if (!onlyMetadata && !showFind) Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            val viewLabel = when {
                plaintext != null -> stringResource(R.string.detail_decrypted)
                view == BodyViewMode.PREVIEW && kindLabel != null -> kindLabel
                else -> view.displayLabel()
            }
            FilterChip(selected = false, enabled = plaintext == null, onClick = { menu = true },
                label = { Text(viewLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { Icon(Icons.Outlined.ExpandMore, null, Modifier.requiredSize(16.dp)) })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                val views = if (raw) listOf(BodyViewMode.HEX, BodyViewMode.BASE64)
                    else listOf(BodyViewMode.PREVIEW, BodyViewMode.TEXT, BodyViewMode.HEX, BodyViewMode.BASE64)
                views.forEach { mode ->
                    val label = if (mode == BodyViewMode.PREVIEW && kindLabel != null) {
                        stringResource(R.string.detail_preview_kind, kindLabel)
                    } else mode.displayLabel()
                    DropdownMenuItem(text = { Text(label) }, onClick = { view = mode; menu = false },
                        trailingIcon = { if (view == mode) Icon(Icons.Outlined.Check, stringResource(R.string.action_selected), Modifier.requiredSize(18.dp)) })
                }
                if (!raw) {
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.detail_auto_detect)) }, onClick = { view = BodyViewMode.PREVIEW; overrideKind = null; menu = false },
                        trailingIcon = { if (view == BodyViewMode.PREVIEW && overrideKind == null) Icon(Icons.Outlined.Check, stringResource(R.string.action_selected), Modifier.requiredSize(18.dp)) })
                    BodyKind.entries.forEach { choice ->
                        DropdownMenuItem(text = { Text(stringResource(R.string.detail_preview_as, choice.displayLabel())) }, onClick = { view = BodyViewMode.PREVIEW; overrideKind = choice; menu = false },
                            trailingIcon = { if (view == BodyViewMode.PREVIEW && overrideKind == choice) Icon(Icons.Outlined.Check, stringResource(R.string.action_selected), Modifier.requiredSize(18.dp)) })
                    }
                }
            }
        }
        SmallLabel(bytes?.let { formatBytes(it.size.toLong()) } ?: "—", maxLines = 1)
        IconButton(onClick = { showFind = true }) {
            Icon(Icons.Outlined.Search, stringResource(R.string.detail_find_body))
        }
        IconButton(onClick = { rendered?.let { onCopy("content", contentClipLabel, if (headers.isBlank()) it else "$headers\n\n$it") } }, enabled = rendered != null) {
            Icon(if (copiedKey == "content") Icons.Outlined.Check else Icons.Outlined.ContentCopy, stringResource(R.string.detail_copy_packet))
        }
        Box {
            var more by remember { mutableStateOf(false) }
            val dismiss = { more = false }
            IconButton(onClick = { more = true }) {
                Icon(Icons.Outlined.MoreVert, stringResource(R.string.replay_more_actions))
            }
            DropdownMenu(expanded = more, onDismissRequest = dismiss) {
                DropdownMenuItem(text = { Text(stringResource(R.string.detail_word_wrap)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.WrapText, null) },
                    trailingIcon = { Checkbox(checked = wordWrap, onCheckedChange = null) },
                    onClick = { dismiss(); wordWrap = !wordWrap })
                ActionMenuItem(stringResource(R.string.detail_open_tools), Icons.Outlined.DataObject, dismiss, !rendered.isNullOrBlank()) {
                    rendered?.let(onTools)
                }
                if (onSaveBodyBytes != null && bytes != null && bytes.isNotEmpty()) {
                    ActionMenuItem(stringResource(R.string.detail_save_attachment), Icons.Outlined.SaveAlt, dismiss, raw || prepared != null) {
                        val mime = prepared?.mime.orEmpty().takeIf { it.isNotBlank() && prepared?.error.isNullOrEmpty() }
                            ?: when (prepared?.takeIf { it.error.isEmpty() }?.kind) {
                                BodyKind.JSON -> "application/json"
                                BodyKind.TEXT -> "text/plain"
                                else -> "application/octet-stream"
                            }
                        val ext = when {
                            mime == "image/jpeg" -> "jpg"
                            mime.endsWith("+json") -> "json"
                            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
                        }
                        onSaveBodyBytes("utap-${packet.id}.$ext", mime, prepared?.bytes ?: bytes)
                    }
                }
            }
        }
    }
    if (showFind) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.detail_find_body)) },
            trailingIcon = {
                IconButton(onClick = { focus.clearFocus(); showFind = false; find = "" }) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.action_close))
                }
            },
            isError = pattern?.isFailure == true)
        pattern?.exceptionOrNull()?.let { Text(stringResource(R.string.common_invalid_regex_msg, it.message.orEmpty()), color = colors.error) }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(caseSensitive, { caseSensitive = !caseSensitive }, label = { Text("Aa") })
            FilterChip(useRegex, { useRegex = !useRegex }, label = { Text(".*") })
            SmallLabel(if (matches.isEmpty()) stringResource(R.string.detail_match_zero)
                else stringResource(R.string.detail_match_pos, activeMatchIdx + 1, matches.size, activeLine ?: 1))
            IconButton(enabled = matches.isNotEmpty(), onClick = { moveMatch(-1) }) {
                Icon(Icons.Outlined.KeyboardArrowUp, stringResource(R.string.detail_prev_match))
            }
            IconButton(enabled = matches.isNotEmpty(), onClick = { moveMatch(1) }) {
                Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.detail_next_match))
            }
        }
    }
    // A short loading frame would clamp the parent scroll offset before new bytes are ready.
    var lastHeight by rememberSaveable { mutableIntStateOf(0) }
    val loading = renderedBody == null
    val stableHeight = Modifier.layout { measurable, constraints ->
        val body = measurable.measure(constraints)
        if (!loading) lastHeight = body.height
        val height = if (loading) lastHeight.coerceIn(body.height, constraints.maxHeight) else body.height
        layout(body.width, height) { body.placeRelative(0, 0) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).then(stableHeight)
        .padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PacketNotice(packet)
        if (tab == DetailTab.REQUEST && '?' in packet.path) {
            val query = remember(packet.path) { packet.path.substringAfter('?').substringBefore('#') }
            val count = remember(query) { if (query.isBlank()) 0 else 1 + query.count { it == '&' } }
            val title = stringResource(R.string.detail_query_params)
            InspectorSection(title, "$title · $count", onCopy = { onCopy("query", title, query) }, copied = copiedKey == "query", initiallyExpanded = onlyMetadata) {
                FieldRows(remember(query) { BodyPreview.parameters(query) })
            }
        }
        if (headers.isNotBlank()) {
            val fields = remember(headers) { headerRows(headers) }
            val count = remember(fields) { fields.count { it.name.isNotEmpty() } }
            val headerKey = if (tab == DetailTab.REQUEST) "req_headers" else "resp_headers"
            val title = stringResource(if (tab == DetailTab.REQUEST) R.string.detail_req_headers else R.string.detail_resp_headers)
            InspectorSection(title, "$title · $count", onCopy = { onCopy(headerKey, title, headers) }, copied = copiedKey == headerKey, initiallyExpanded = onlyMetadata) {
                prepared?.let { body ->
                    val details = listOfNotNull(
                        body.mime.takeIf { it.isNotEmpty() }, body.charset.takeIf { it.isNotEmpty() },
                        if (body.bytes.size != bytes?.size) stringResource(R.string.detail_decompressed_size, formatBytes(body.bytes.size.toLong())) else null,
                    ).joinToString(" · ")
                    if (details.isNotEmpty()) SmallLabel(details, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                }
                FieldRows(fields)
            }
        }
        if (!raw && packet.streamId != null && !(if (tab == DetailTab.REQUEST) packet.requestComplete else packet.responseComplete)) {
            SmallLabel(stringResource(R.string.detail_stream_incomplete))
        }
        if (decrypted != null) {
            Surface(color = colors.tertiaryContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.LockOpen, null)
                        Text(stringResource(R.string.detail_decrypted_with, decrypted.rule.name) +
                            decrypted.fieldPath.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(showDecrypted, { showDecrypted = true }, label = { Text(stringResource(R.string.detail_decrypted)) })
                        FilterChip(!showDecrypted, { showDecrypted = false }, label = { Text(stringResource(R.string.detail_original_content)) })
                    }
                }
            }
        }
        decryptResult?.exceptionOrNull()?.let { err ->
            var dismissed by remember(decryptResult) { mutableStateOf(false) }
            if (!dismissed) Row(verticalAlignment = Alignment.CenterVertically) {
                SmallLabel(stringResource(R.string.detail_decrypt_failed, matchedRule?.name.orEmpty(), err.message.orEmpty()), Modifier.weight(1f))
                IconButton(onClick = { dismissed = true }) { Icon(Icons.Outlined.Close, stringResource(R.string.detail_dismiss_decrypt_hint)) }
            }
        }
        when {
            onlyMetadata -> Unit
            renderedBody == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            plaintext == null && renderedBody.structured && !wordWrap && !showFind && prepared != null && kind != null ->
                StructuredBody(prepared, headers, kind, renderedBody.text)
            else -> CodeBlock(renderedBody.text, matches, activeMatchIdx, wordWrap, navigationRequest)
        }
    }
}

// Keep the HTTP/1 start line visible, and count HTTP/2 pseudo-headers and repeated fields individually.
private fun headerRows(headers: String): List<BodyPreview.Field> = headers.lineSequence().filter(String::isNotBlank).map { line ->
    val separator = line.indexOf(':', startIndex = 1)
    val name = line.take(separator.coerceAtLeast(0))
    if (name.isNotEmpty() && name.none(Char::isWhitespace)) BodyPreview.Field(name, line.substring(separator + 1).trimStart())
    else BodyPreview.Field("", line)
}.toList()

@Composable private fun InspectorSection(
    copyLabel: String, title: String, onCopy: () -> Unit, copied: Boolean,
    initiallyExpanded: Boolean, content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val colors = MaterialTheme.colorScheme
    val stateDesc = stringResource(if (expanded) R.string.action_expanded else R.string.action_collapsed)
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable { expanded = !expanded }.semantics {
                    stateDescription = stateDesc
                }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
                        Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                    Text(title, style = MaterialTheme.typography.titleSmall)
                }
                if (expanded) IconButton(onClick = onCopy) {
                    Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                        if (copied) stringResource(R.string.action_copied) else stringResource(R.string.action_copy_label, copyLabel), Modifier.size(18.dp))
                }
            }
            if (expanded) {
                HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = colors.outlineVariant.copy(alpha = 0.5f))
                content()
            }
        }
    }
}

@Composable internal fun CodeBlock(text: String, find: String) {
    val matches = remember(text, find) {
        if (find.isEmpty()) emptyList() else Regex(Regex.escape(find), RegexOption.IGNORE_CASE)
            .findAll(text).take(2000).map { it.range }.toList()
    }
    CodeBlock(text, matches, -1, false)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable private fun CodeBlock(
    text: String, matches: List<IntRange>, activeMatchIndex: Int, wordWrap: Boolean, navigationRequest: Int = 0,
) {
    val colors = MaterialTheme.colorScheme
    val active = matches.getOrNull(activeMatchIndex)
    val styled = remember(text, matches, active, colors) {
        buildAnnotatedString {
            append(text)
            val highlight = SpanStyle(background = colors.primaryContainer, color = colors.onPrimaryContainer)
            matches.forEach { addStyle(highlight, it.first, it.last + 1) }
            active?.let { addStyle(SpanStyle(background = colors.tertiary, color = colors.onTertiary), it.first, it.last + 1) }
        }
    }
    // Split only on line boundaries so long documents don't need one huge paragraph layout.
    val starts = remember(text) {
        buildList {
            add(0)
            while (last() + 4096 < text.length) {
                val newline = text.indexOf('\n', last() + 4096)
                if (newline < 0) break
                add(newline + 1)
            }
        }
    }
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
        SelectionContainer {
            val scrolling = if (wordWrap) Modifier else Modifier.horizontalScroll(rememberScrollState())
            val style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono, lineHeight = 20.sp)
            Column(Modifier.fillMaxWidth().then(scrolling).padding(12.dp)) {
                starts.forEachIndexed { index, start ->
                    val end = starts.getOrNull(index + 1)?.minus(1) ?: text.length
                    val chunk = remember(styled, start, end) { styled.subSequence(start, end) }
                    if (active != null && active.first in start..end && navigationRequest > 0) {
                        val requester = remember { BringIntoViewRequester() }
                        var layout by remember(chunk, wordWrap) { mutableStateOf<TextLayoutResult?>(null) }
                        LaunchedEffect(navigationRequest) {
                            val result = snapshotFlow { layout }.first { it != null } ?: return@LaunchedEffect
                            requester.bringIntoView(result.getCursorRect(active.first - start))
                        }
                        Text(chunk, Modifier.bringIntoViewRequester(requester), style = style,
                            softWrap = wordWrap, onTextLayout = { layout = it })
                    } else Text(chunk, style = style, softWrap = wordWrap)
                }
            }
        }
    }
}
