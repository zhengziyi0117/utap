@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.utap.ui

import android.content.ClipData
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.utap.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
fun ReplayDialog(packet: Packet? = null, onClose: () -> Unit) {
    key(packet?.id) {
        // Keep a snapshot while later capture events update the same packet.
        val original = remember { packet }
        val initial by produceState<ReplayRequest?>(if (original == null) PacketReplay.blank() else null) {
            if (original != null) value = withContext(Dispatchers.Default) { PacketReplay.fromPacket(original) }
        }
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(.96f).fillMaxHeight(.92f).imePadding(),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                val draft = initial
                if (draft == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else {
                    ReplayContent(original, draft, onClose)
                }
            }
        }
    }
}

@Composable
private fun ReplayContent(packet: Packet?, initial: ReplayRequest, onClose: () -> Unit) {
    var request by remember { mutableStateOf(initial) }
    var options by remember { mutableStateOf(ReplayOptions()) }
    // Each body editor retains its draft and its corresponding Content-Encoding.
    val originalByteEncoding = remember {
        if (initial.bodyMode == ReplayBodyMode.TEXT) BodyPreview.header(packet?.requestHeaders.orEmpty(), "content-encoding") else ""
    }
    var otherEncoding by remember { mutableStateOf(originalByteEncoding) }
    var tab by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ReplayResult?>(null) }
    var sentUrl by remember { mutableStateOf("") }
    var copied by remember(request) { mutableStateOf(false) }
    var copyError by remember(request) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val colors = MaterialTheme.colorScheme
    val target = remember(request.url) {
        request.url.trim().takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }?.toHttpUrlOrNull()
    }

    fun selectMode(mode: ReplayBodyMode) {
        if (mode == request.bodyMode) return
        val encoding = BodyPreview.header(request.headersText, "content-encoding")
        val nextHeaders = request.headersText.lineSequence()
            .filterNot { it.trimStart().startsWith("content-encoding:", true) }
            .toMutableList()
        if (otherEncoding.isNotEmpty()) nextHeaders += "Content-Encoding: $otherEncoding"
        otherEncoding = encoding
        request = request.copy(bodyMode = mode, headersText = nextHeaders.joinToString("\n").trimEnd())
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = MaterialTheme.shapes.medium, color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
                Icon(Icons.Outlined.Replay, null, Modifier.padding(8.dp).size(20.dp))
            }
            Text(
                if (packet == null) "新建 OkHttp 请求" else "编辑并重发请求",
                Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.titleLarge,
            )
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "关闭") }
        }
        PrimaryTabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("编辑请求") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("请求结果") })
        }
        key(tab) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (tab == 0) {
                    if (packet?.host == "未知目标" && target == null) ReplayNotice("捕获记录缺少目标主机，请先填写完整的请求 URL。")
                    if (packet?.truncated == true) {
                        ReplayNotice("捕获记录已截断，请在发送前核对请求正文。")
                    } else if (packet != null && !packet.requestComplete && (packet.streamId != null || packet.requestBodyBase64.isNotEmpty())) {
                        SmallLabel("捕获时尚未确认请求结束，当前草稿仅含当时已收到的内容。")
                    }
                    if (!packet?.decodingNote.isNullOrBlank()) SmallLabel(packet?.decodingNote.orEmpty())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PacketReplay.methods.forEach { method ->
                            FilterChip(selected = request.method == method, onClick = { request = request.copy(method = method) }, label = { Text(method) })
                        }
                    }
                    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono)
                    OutlinedTextField(
                        request.url, { request = request.copy(url = it) }, Modifier.fillMaxWidth(),
                        label = { Text("请求 URL") }, singleLine = true, textStyle = mono,
                    )
                    OutlinedTextField(
                        request.headersText, { request = request.copy(headersText = it) }, Modifier.fillMaxWidth(),
                        label = { Text("请求头") }, supportingText = { Text("每行一个 Name: Value") },
                        minLines = 2, maxLines = 8, textStyle = mono,
                    )
                    if (request.method !in listOf("GET", "HEAD")) {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            ReplayBodyMode.entries.forEachIndexed { index, mode ->
                                SegmentedButton(
                                    selected = request.bodyMode == mode, onClick = { selectMode(mode) },
                                    shape = SegmentedButtonDefaults.itemShape(index, ReplayBodyMode.entries.size),
                                    label = { Text(mode.label) },
                                )
                            }
                        }
                        val binary = request.bodyMode == ReplayBodyMode.BASE64
                        OutlinedTextField(
                            if (binary) request.bodyBase64 else request.bodyText,
                            { request = if (binary) request.copy(bodyBase64 = it) else request.copy(bodyText = it) },
                            Modifier.fillMaxWidth(), label = { Text(if (binary) "请求正文 · Base64" else "请求正文 · 文本") },
                            supportingText = { Text("两个模式分别保留草稿，发送当前模式的正文。") },
                            minLines = 3, maxLines = 10, textStyle = mono,
                        )
                    }
                    ReplayOptionControls(options) { options = it }
                    if (copyError.isNotEmpty()) ReplayNotice(copyError)
                } else if (sending) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    SmallLabel("正在等待响应…")
                } else {
                    ReplayResponse(result, sentUrl, packet?.status)
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (packet != null) TextButton(onClick = {
                request = initial
                options = ReplayOptions()
                otherEncoding = originalByteEncoding
                tab = 0
            }) { Text("还原原始") }
            TextButton(enabled = target != null, onClick = {
                val draft = request
                scope.launch {
                    val exported = withContext(Dispatchers.Default) { runCatching { PacketReplay.toCurl(draft) } }
                    exported.onSuccess {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("cURL", it)))
                        copied = true
                    }.onFailure {
                        copyError = it.message ?: "无法导出 cURL"
                        tab = 0
                    }
                }
            }) { Text(if (copied) "已复制" else "复制 cURL") }
            Button(enabled = !sending && target != null, onClick = {
                val draft = request
                val settings = options
                sentUrl = target.toString()
                sending = true
                tab = 1
                scope.launch {
                    try {
                        result = PacketReplay.execute(draft, settings)
                    } finally {
                        sending = false
                    }
                }
            }) {
                if (sending) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.onPrimary)
                else Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (sending) "发送中…" else "发送请求")
            }
        }
    }
}

@Composable
private fun ReplayOptionControls(options: ReplayOptions, onChange: (ReplayOptions) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            ReplayDisclosure("OkHttp 选项", expanded) { expanded = !expanded }
            if (expanded) {
                Row(
                    Modifier.fillMaxWidth().toggleable(options.followRedirects, role = Role.Switch) {
                        onChange(options.copy(followRedirects = it))
                    }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("跟随重定向", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = options.followRedirects, onCheckedChange = null)
                }
                SmallLabel("协议版本")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReplayProtocolMode.entries.forEach { mode ->
                        FilterChip(selected = mode == options.protocolMode, onClick = { onChange(options.copy(protocolMode = mode)) }, label = { Text(mode.label) })
                    }
                }
                SmallLabel("超时")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(10, 20, 45).forEach { seconds ->
                        FilterChip(selected = seconds == options.timeoutSec, onClick = { onChange(options.copy(timeoutSec = seconds)) }, label = { Text("${seconds}s") })
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplayDisclosure(title: String, expanded: Boolean, toggle: () -> Unit) {
    TextButton(onClick = toggle, modifier = Modifier.fillMaxWidth()) {
        Text(title, Modifier.weight(1f))
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (expanded) "收起" else "展开")
    }
}

@Composable
private fun ReplayNotice(text: String) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = colors.errorContainer, contentColor = colors.onErrorContainer) {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ReplayResponse(result: ReplayResult?, sentUrl: String, originalStatus: Int?) {
    if (result == null) {
        EmptyState(Icons.AutoMirrored.Outlined.Send, "尚未发送", "填写请求并点击「发送请求」后，可在此查看响应。")
        return
    }
    if (result.error.isNotEmpty()) ReplayNotice(result.error)
    if (result.statusCode == 0) {
        SmallLabel("耗时 ${result.durationMs} ms")
        return
    }

    val colors = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Tag("${result.statusCode} ${result.statusMessage}".trim(), statusColor(result.statusCode))
        Tag(result.protocol)
        if (result.tlsVersion.isNotEmpty()) Tag(result.tlsVersion, TagTone.Primary)
        Tag("${result.durationMs} ms")
        Tag(formatBytes(result.bodyBytes.size.toLong()))
    }
    if (result.finalUrl.isNotEmpty() && result.finalUrl != sentUrl) {
        SmallLabel("重定向目标")
        CodeBlock(result.finalUrl, "")
    }
    if (originalStatus != null) SmallLabel("原始状态码 $originalStatus → 本次 ${result.statusCode}")
    if (result.cipherSuite.isNotEmpty()) SmallLabel(result.cipherSuite)
    if (result.truncated && result.error.isEmpty()) ReplayNotice("响应正文超过 1 MB，仅保留前 1 MB。")

    listOf("响应头" to result.headersText, "实际发出请求头" to result.sentHeadersText).forEach { (label, headers) ->
        var expanded by remember(result) { mutableStateOf(false) }
        ReplayDisclosure(label, expanded) { expanded = !expanded }
        if (expanded) CodeBlock(headers.ifEmpty { "（无可用记录）" }, "")
    }
    HorizontalDivider(color = colors.outlineVariant)
    var view by remember(result) { mutableStateOf("预览") }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(result, view) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("响应正文", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        TextButton(onClick = {
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("响应正文预览", result.bodyPreview)))
                copied = true
            }
        }) { Text(if (copied) "已复制" else "复制预览") }
    }
    if (result.bodyBytes.isEmpty()) {
        SmallLabel("（正文为空）")
        return
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("预览", "文本", "Hex").forEach { label ->
            FilterChip(selected = view == label, onClick = { view = label }, label = { Text(label) })
        }
    }
    if (view == "Hex") {
        val hex by produceState<String?>(null, result) {
            value = withContext(Dispatchers.Default) { BodyInspection.hex(result.bodyBytes) }
        }
        hex?.let { CodeBlock(it, "") } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        val prepared by produceState<PreparedBody?>(null, result) {
            value = withContext(Dispatchers.Default) { BodyPreview.prepare(result.bodyBytes, result.headersText) }
        }
        val body = prepared
        when {
            body == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            body.error.isNotEmpty() -> CodeBlock(result.bodyPreview, "")
            view == "文本" -> CodeBlock(body.text, "")
            result.bodyPreview.startsWith("无法按 ") -> CodeBlock(result.bodyPreview, "")
            else -> StructuredBody(body, result.headersText, body.kind, result.bodyPreview)
        }
    }
}
