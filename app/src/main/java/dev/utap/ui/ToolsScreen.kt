package dev.utap.ui

import android.content.ClipData
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import dev.utap.data.BodyInspection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable fun ToolsScreen(initial: String = "", wide: Boolean = false) {
    var composeRequest by remember { mutableStateOf(false) }
    if (composeRequest) ReplayDialog(packet = null) { composeRequest = false }
    var input by remember(initial) { mutableStateOf(initial) }
    var menu by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf(BodyInspection.tools.first()) }
    var result by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope();val clipboard=LocalClipboard.current
    val keyboard=LocalSoftwareKeyboardController.current;val focus=LocalFocusManager.current
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("解析工具",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            Box {
                OutlinedButton(onClick={menu=true}) {Text(tool);Spacer(Modifier.width(12.dp));Icon(Icons.Outlined.ExpandMore,null)}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {BodyInspection.tools.forEach { name -> DropdownMenuItem(text={Text(name)},onClick={tool=name;menu=false})}}
            }
        }
        AdaptiveColumns(wide, Modifier.weight(1f).fillMaxWidth(), primary = {
            FilledTonalButton(onClick = { composeRequest = true }) {
                Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("OkHttp 构造请求")
            }
            SmallLabel(when(tool) { "Gzip 解压", "Brotli 解压" -> "输入压缩数据的 Base64，解压上限 1 MB"; "Protobuf" -> "输入二进制 Base64；按字段编号解析"; else -> "本机处理，结果可复制或作为下一步输入" })
            OutlinedTextField(input,{input=it.take(262144)},Modifier.fillMaxWidth().heightIn(max=240.dp),minLines=4,maxLines=9,label={Text("输入内容")},textStyle=MaterialTheme.typography.bodySmall.copy(fontFamily=Mono))
        }) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("解析结果",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                        TextButton(onClick={scope.launch {clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("解析结果",result)))}},enabled=result.isNotBlank()) {Icon(Icons.Outlined.ContentCopy,null,Modifier.size(16.dp));Spacer(Modifier.width(6.dp));Text("复制")}
                    }
                    SelectionContainer {Text(result.ifBlank {"转换后在这里查看结果"},Modifier.fillMaxWidth().padding(bottom=12.dp),style=MaterialTheme.typography.bodySmall.copy(fontFamily=Mono),color=if(error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)}
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(bottom=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick={keyboard?.hide();focus.clearFocus();busy=true;scope.launch {
                val converted=withContext(Dispatchers.Default) {runCatching {BodyInspection.transform(tool,input)}}
                error=converted.isFailure;result=converted.getOrElse {"无法转换：${it.message}"};busy=false
            }},enabled=input.isNotEmpty() && !busy) {Text(if(busy) "转换中…" else "转换")}
            TextButton(onClick={input="";result=""}) {Text("清空")}
            TextButton(onClick={input=result;result=""},enabled=result.isNotEmpty() && !error) {Text("结果作为输入")}
        }
    }
}
