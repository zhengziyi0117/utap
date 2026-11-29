package dev.utap.ui

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import dev.utap.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Base64

@Composable fun PacketDetail(packet: Packet, onClose: () -> Unit, onDomain: (String, Boolean) -> Unit = { _, _ -> }) {
    var tab by remember(packet.id) { mutableIntStateOf(if (packet.response.isNotBlank()) 1 else 0) }
    var domainMenu by remember(packet.id) { mutableStateOf(false) }
    var showReplay by remember(packet.id) { mutableStateOf(false) }
    var tools by remember(packet.id) { mutableStateOf<String?>(null) }
    var copied by remember(packet.id, tab) { mutableStateOf("") }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val url = "https://${packet.host}${packet.path}"
    fun copy(label: String, text: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, text)))
            copied = label
        }
    }
    if (showReplay) ReplayDialog(packet) { showReplay = false }
    tools?.let { initial ->
        Dialog(onDismissRequest = { tools = null }) {
            Surface(shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth().fillMaxHeight(.9f)) {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { tools = null }) { Text("返回报文") }
                    }
                    ToolsScreen(initial)
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppAvatar(packet.app, 34.dp, packet.packageName)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(packet.host, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                SmallLabel("${packet.method} · ${packet.status ?: packet.direction} · ${formatBytes(packet.bytes)}" +
                    packet.durationMs?.let { " · ${it}ms" }.orEmpty(), maxLines = 1)
            }
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "关闭详情", Modifier.requiredSize(22.dp)) }
        }
        val scroll = key(packet.id) { rememberScrollState() }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll)) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectionContainer {
                    Text(packet.path, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                        color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { showReplay = true }) { Text("重发") }
                    OutlinedButton(onClick = { copy("cURL", PacketActions.curl(packet)) }) {
                        if (copied == "cURL") {
                            Icon(Icons.Outlined.Check, "已复制", Modifier.requiredSize(16.dp))
                            Spacer(Modifier.width(4.dp))
                        }
                        Text("cURL")
                    }
                    Spacer(Modifier.weight(1f))
                    Box {
                        IconButton(onClick = { domainMenu = true }) { Icon(Icons.Outlined.MoreVert, "更多报文操作", Modifier.requiredSize(22.dp)) }
                        DropdownMenu(expanded = domainMenu, onDismissRequest = { domainMenu = false }) {
                            DropdownMenuItem(text = { Text("只看此域名") }, onClick = { domainMenu = false; onDomain(packet.host, false) })
                            DropdownMenuItem(text = { Text("排除此域名") }, onClick = { domainMenu = false; onDomain(packet.host, true) })
                            DropdownMenuItem(text = { Text("复制 URL") }, onClick = { domainMenu = false; copy("URL", url) })
                        }
                    }
                }
            }
            PrimaryTabRow(selectedTabIndex = tab) {
                listOf("请求", "响应", "原始", "信息").forEachIndexed { index, label ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(label, maxLines = 1) })
                }
            }
            if (tab == 3) Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PacketNotice(packet)
                DetailValue("应用", packet.app)
                DetailValue("包名", packet.packageName.ifBlank { "未识别" })
                DetailValue("UID / PID", "${packet.uid ?: "?"} / ${packet.pid}")
                DetailValue("线程", packet.threadName)
                DetailValue("接收时间", timeOf(packet.timestamp))
                DetailValue("协议", packet.protocol)
                DetailValue("TLS 连接", packet.connectionId.ifBlank { packet.nativeUuid })
                packet.streamId?.let {
                    DetailValue("HTTP/2 stream", it.toString())
                    DetailValue("传输状态", "请求 ${if (packet.requestComplete) "完成" else "未结束"} · 响应 ${if (packet.responseComplete) "完成" else "未结束"}")
                }
            } else key(packet.id, tab) {
                PacketBody(packet, tab, copied == "内容", onTools = { tools = it }, onCopy = { copy("内容", it) })
            }
        }
    }
}

@Composable private fun PacketNotice(packet: Packet) {
    if (!packet.truncated && packet.decodingNote.isBlank()) return
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.errorContainer, contentColor = colors.onErrorContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (packet.truncated) Text("内容已截断 · TLS 调用上限 192 KB，单向正文 512 KB，原始字节 64 KB。", style = MaterialTheme.typography.bodySmall)
            if (packet.decodingNote.isNotBlank()) Text(packet.decodingNote, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable private fun PacketBody(packet: Packet, tab: Int, copied: Boolean, onTools: (String) -> Unit, onCopy: (String) -> Unit) {
    val raw = tab == 2
    val body64 = when (tab) { 0 -> packet.requestBodyBase64; 1 -> packet.responseBodyBase64; else -> packet.payloadBase64 }
    val headers = when (tab) { 0 -> packet.requestHeaders; 1 -> packet.responseHeaders; else -> "" }
    val fallback = when (tab) { 0 -> packet.request; 1 -> packet.response; else -> "" }
    val bytes = remember(body64) { runCatching { Base64.getDecoder().decode(body64) }.getOrNull() }
    var view by remember { mutableStateOf(if (raw) "Hex" else "预览") }
    var overrideKind by remember { mutableStateOf<BodyKind?>(null) }
    var menu by remember { mutableStateOf(false) }
    var find by remember { mutableStateOf("") }
    var showFind by remember { mutableStateOf(false) }
    var showHeaders by remember { mutableStateOf(false) }
    var showParameters by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme

    val prepared = key(bytes, headers) {
        produceState<PreparedBody?>(null) {
            if (!raw && bytes != null && bytes.isNotEmpty()) value = withContext(Dispatchers.Default) { BodyPreview.prepare(bytes, headers) }
        }.value
    }
    val kind = overrideKind ?: prepared?.kind
    val rendered = key(bytes, headers, fallback, view, prepared, kind) {
        produceState<String?>(null) {
            value = withContext(Dispatchers.Default) {
                when {
                    view == "Base64" -> body64
                    bytes == null -> "保留的 Base64 无法解码，可切换 Base64 查看。"
                    bytes.isEmpty() -> if (headers.isBlank()) fallback.ifBlank { "尚未捕获这部分内容" } else "（正文为空）"
                    view == "Hex" -> BodyInspection.hex(bytes)
                    prepared == null || kind == null -> null
                    prepared.error.isNotBlank() -> prepared.error + "\n\n" + BodyInspection.hex(bytes)
                    view == "文本" -> prepared.text
                    else -> runCatching { BodyPreview.format(prepared, headers, kind) }
                        .getOrElse { "无法按${kind.label}解析：${it.message}\n\n${prepared.text}" }
                }
            }
        }.value
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            FilterChip(selected = false, onClick = { menu = true },
                label = { Text(if (view == "预览" && prepared != null && kind != null) "预览 · ${kind.label}" else view,
                    maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { Icon(Icons.Outlined.ExpandMore, null, Modifier.requiredSize(16.dp)) })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                val views = if (raw) listOf("Hex", "Base64") else listOf("预览", "文本", "Hex", "Base64")
                views.forEach { mode ->
                    DropdownMenuItem(text = { Text(mode) }, onClick = { view = mode; menu = false },
                        trailingIcon = { if (view == mode) Icon(Icons.Outlined.Check, "已选", Modifier.requiredSize(18.dp)) })
                }
                if (!raw) {
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("自动识别") }, onClick = { view = "预览"; overrideKind = null; menu = false },
                        trailingIcon = { if (view == "预览" && overrideKind == null) Icon(Icons.Outlined.Check, "已选", Modifier.requiredSize(18.dp)) })
                    BodyKind.entries.forEach { choice ->
                        DropdownMenuItem(text = { Text("按${choice.label}预览") }, onClick = { view = "预览"; overrideKind = choice; menu = false },
                            trailingIcon = { if (view == "预览" && overrideKind == choice) Icon(Icons.Outlined.Check, "已选", Modifier.requiredSize(18.dp)) })
                    }
                }
            }
        }
        IconButton(onClick = { showFind = !showFind; if (!showFind) find = "" }) {
            Icon(Icons.Outlined.Search, "查找正文", Modifier.requiredSize(20.dp), tint = if (showFind) colors.primary else colors.onSurfaceVariant)
        }
        IconButton(onClick = { rendered?.let(onTools) }, enabled = !rendered.isNullOrBlank()) {
            Icon(Icons.Outlined.DataObject, "用工具解析", Modifier.requiredSize(20.dp))
        }
        IconButton(onClick = { rendered?.let { onCopy(if (headers.isBlank()) it else "$headers\n\n$it") } }, enabled = rendered != null) {
            Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, "复制报文", Modifier.requiredSize(20.dp))
        }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showFind) {
            val matches = remember(find, rendered) {
                if (find.isBlank() || rendered == null) 0 else Regex(Regex.escape(find), RegexOption.IGNORE_CASE).findAll(rendered).count()
            }
            OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("查找正文") },
                trailingIcon = { if (find.isNotBlank()) SmallLabel("${matches} 处", Modifier.padding(end = 12.dp)) })
        }
        PacketNotice(packet)
        if (tab == 0 && '?' in packet.path) {
            TextButton(onClick = { showParameters = !showParameters }) {
                Text("查询参数")
                Icon(if (showParameters) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.requiredSize(18.dp))
            }
            if (showParameters) FieldList(remember(packet.path) { BodyPreview.parameters(packet.path.substringAfter('?')) })
        }
        if (headers.isNotBlank()) {
            Surface(color = colors.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                Column {
                    Row(Modifier.fillMaxWidth().clickable { showHeaders = !showHeaders }.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("HEADERS", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        Icon(if (showHeaders) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            if (showHeaders) "收起头部" else "展开头部", Modifier.requiredSize(18.dp))
                    }
                    if (showHeaders) {
                        prepared?.let { body ->
                            val encoding = listOf(body.mime, body.charset).filter(String::isNotBlank).joinToString(" · ")
                            val size = if (body.bytes.size != bytes?.size) " · 解压后 ${formatBytes(body.bytes.size.toLong())}" else ""
                            SmallLabel(encoding + size, Modifier.padding(horizontal = 14.dp))
                        }
                        CodeBlock(headers, "")
                    }
                }
            }
        }
        if (bytes != null && bytes.isNotEmpty()) SmallLabel("${if (raw) "原始字节" else "正文"} · ${formatBytes(bytes.size.toLong())}")
        if (!raw && packet.streamId != null && !(if (tab == 0) packet.requestComplete else packet.responseComplete)) SmallLabel("尚未观察到此方向结束")
        when {
            rendered == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            view == "预览" && find.isBlank() && prepared != null && kind != null && prepared.error.isBlank() && !rendered.startsWith("无法按") ->
                StructuredBody(prepared, headers, kind, rendered)
            else -> CodeBlock(rendered, find)
        }
    }
}

@Composable internal fun CodeBlock(text: String, find: String) {
    val colors = MaterialTheme.colorScheme
    val styled = remember(text, find, colors.primaryContainer, colors.onPrimaryContainer) {
        buildAnnotatedString {
            append(text)
            if (find.isNotBlank()) {
                val highlight = SpanStyle(background = colors.primaryContainer, color = colors.onPrimaryContainer)
                Regex(Regex.escape(find), RegexOption.IGNORE_CASE).findAll(text).take(2000).forEach { match ->
                    addStyle(highlight, match.range.first, match.range.last + 1)
                }
            }
        }
    }
    SelectionContainer {
        Text(styled, Modifier.fillMaxWidth().background(colors.surfaceContainer, MaterialTheme.shapes.small)
            .horizontalScroll(rememberScrollState()).padding(12.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono, lineHeight = 20.sp), softWrap = false)
    }
}

@Composable private fun DetailValue(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SmallLabel(label)
        SelectionContainer { Text(value, style = MaterialTheme.typography.bodyMedium) }
    }
}
