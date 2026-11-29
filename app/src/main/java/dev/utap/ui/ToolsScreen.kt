package dev.utap.ui

import android.content.ClipData
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.utap.data.BodyInspection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable fun ToolsScreen(initial: String = "", wide: Boolean = false) {
    var composeRequest by remember { mutableStateOf(false) }
    var input by remember(initial) { mutableStateOf(initial) }
    var menu by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf(BodyInspection.tools.first()) }
    var result by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme

    if (composeRequest) ReplayDialog(packet = null) { composeRequest = false }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageHeading("工具", compact = true) {
            FilledTonalButton(onClick = { composeRequest = true }) { Text("OkHttp 请求") }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.weight(1f)) {
                FilterChip(
                    selected = false, enabled = !busy, onClick = { menu = true },
                    label = { Text(tool, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = { Icon(Icons.Outlined.ExpandMore, null, Modifier.requiredSize(16.dp)) },
                )
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    BodyInspection.tools.forEach { name ->
                        DropdownMenuItem(text = { Text(name) }, onClick = { tool = name; menu = false },
                            trailingIcon = { if (tool == name) Icon(Icons.Outlined.Check, "已选", Modifier.requiredSize(18.dp)) })
                    }
                }
            }
            Button(onClick = {
                focus.clearFocus()
                busy = true
                val selectedTool = tool
                val source = input
                scope.launch {
                    try {
                        val converted = withContext(Dispatchers.Default) { runCatching { BodyInspection.transform(selectedTool, source) } }
                        error = converted.isFailure
                        result = converted.getOrElse { "无法转换：${it.message}" }
                    } finally {
                        busy = false
                    }
                }
            }, enabled = input.isNotEmpty() && !busy, contentPadding = PaddingValues(horizontal = 16.dp)) {
                Text(if (busy) "转换中" else "转换", maxLines = 1)
            }
            TextButton(onClick = { input = ""; result = null; focus.clearFocus() }, enabled = !busy && (input.isNotEmpty() || result != null)) {
                Text("清空", maxLines = 1)
            }
        }
        AdaptiveColumns(wide, Modifier.weight(1f).fillMaxWidth(), spacing = 14.dp, primary = {
            val inputLabel = when (tool) {
                "Gzip 解压", "Brotli 解压", "Protobuf", "Base64 解码" -> "Base64 输入"
                "Hex → 文本" -> "Hex 输入"
                else -> "输入内容"
            }
            OutlinedTextField(
                input, { input = it.take(262144) }, Modifier.fillMaxWidth().heightIn(max = 260.dp),
                readOnly = busy, minLines = 5, maxLines = 10, label = { Text(inputLabel) },
                shape = RoundedCornerShape(16.dp), textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
            )
        }) {
            result?.let { output ->
                Surface(color = colors.surfaceContainerLow, shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("解析结果", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            if (output.isNotEmpty()) {
                                if (!error) TextButton(onClick = { input = output; result = null }, enabled = !busy) {
                                    Text("用作输入")
                                }
                                IconButton(onClick = {
                                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("解析结果", output))) }
                                }) { Icon(Icons.Outlined.ContentCopy, "复制结果", Modifier.requiredSize(20.dp)) }
                            }
                        }
                        SelectionContainer {
                            Text(output.ifEmpty { "（空结果）" }, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                                color = if (error) colors.error else colors.onSurface)
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
