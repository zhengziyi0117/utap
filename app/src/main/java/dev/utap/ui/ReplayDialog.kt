package dev.utap.ui

import android.content.ClipData
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.utap.data.*
import kotlinx.coroutines.launch

@Composable fun ReplayDialog(packet: Packet, onClose: () -> Unit) {
    val initial = remember(packet.id) { PacketReplay.fromPacket(packet) }
    var method by remember(packet.id) { mutableStateOf(initial.method) }
    var url by remember(packet.id) { mutableStateOf(initial.url) }
    var headersText by remember(packet.id) { mutableStateOf(initial.headersText) }
    var bodyText by remember(packet.id) { mutableStateOf(initial.bodyText) }
    var tab by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ReplayResult?>(null) }
    var showRespHeaders by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val colors = MaterialTheme.colorScheme

    fun send() {
        if (sending) return
        sending = true
        copied = false
        scope.launch {
            val res = PacketReplay.execute(ReplayRequest(method, url, headersText, bodyText))
            result = res
            sending = false
            tab = 1
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier.fillMaxWidth(.95f).widthIn(max = 680.dp).fillMaxHeight(.9f),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Replay, null, tint = colors.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("编辑并重发请求", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "关闭重发") }
                }
                PrimaryTabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("编辑请求") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = {
                        Text(result?.let { if (it.error.isNotBlank()) "结果 · 失败" else "结果 · ${it.statusCode}" } ?: "重发结果")
                    })
                }
                if (tab == 0) {
                    Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SmallLabel("修改参数后由本机直接发出（不自动跟随重定向，不篡改原抓包记录）。")
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS").forEach { m ->
                                FilterChip(selected = method == m, onClick = { method = m }, label = { Text(m) })
                            }
                        }
                        OutlinedTextField(
                            url, { url = it },
                            label = { Text("请求 URL") },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 4,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                        )
                        OutlinedTextField(
                            headersText, { headersText = it },
                            label = { Text("请求头（每行 Name: Value）") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 4,
                            maxLines = 10,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                        )
                        if (method !in listOf("GET", "HEAD")) {
                            OutlinedTextField(
                                bodyText, { bodyText = it },
                                label = { Text("请求正文") },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 4,
                                maxLines = 12,
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                            )
                        }
                    }
                } else {
                    Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val res = result
                        if (res == null) {
                            EmptyState(Icons.AutoMirrored.Outlined.Send, "尚未发送", "在「编辑请求」页点击发送按钮即可发起重放请求")
                        } else if (res.error.isNotBlank()) {
                            Text("请求失败：${res.error}", color = colors.error, style = MaterialTheme.typography.bodyMedium)
                            SmallLabel("耗时 ${res.durationMs} ms")
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Tag("${res.statusCode} ${res.statusMessage}".trim(), statusColor(res.statusCode))
                                Tag(res.protocol, colors.onSurfaceVariant)
                                Tag("${res.durationMs} ms", colors.onSurfaceVariant)
                                Tag(formatBytes(res.bodyBytes.size.toLong()), colors.onSurfaceVariant)
                            }
                            if (packet.status != null && packet.status != res.statusCode) {
                                SmallLabel("与原捕获状态码对比：${packet.status} → ${res.statusCode}")
                            }
                            if (res.truncated) {
                                Text("响应正文超过 1 MB，仅保留前 1 MB。", style = MaterialTheme.typography.bodySmall, color = colors.error)
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { showRespHeaders = !showRespHeaders }) {
                                    Text("响应头")
                                    Icon(if (showRespHeaders) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                                }
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = {
                                    scope.launch {
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("重发响应", res.bodyPreview)))
                                        copied = true
                                    }
                                }) {
                                    Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (copied) "已复制" else "复制正文")
                                }
                            }
                            if (showRespHeaders && res.headersText.isNotBlank()) {
                                CodeBlock(res.headersText, "")
                            }
                            CodeBlock(res.bodyPreview, "")
                        }
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = {
                        method = initial.method; url = initial.url; headersText = initial.headersText; bodyText = initial.bodyText
                    }) { Text("还原原始") }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = ::send, enabled = !sending && url.isNotBlank()) {
                        if (sending) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.onPrimary)
                            Spacer(Modifier.width(8.dp))
                            Text("发送中…")
                        } else {
                            Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("发送请求")
                        }
                    }
                }
            }
        }
    }
}
