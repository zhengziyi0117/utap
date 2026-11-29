package dev.utap.ui

import android.content.ClipData
import androidx.compose.foundation.background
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
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import dev.utap.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Base64

@Composable fun PacketDetail(packet: Packet,onClose: () -> Unit,onDomain: (String,Boolean)->Unit = {_,_->}) {
    var tab by remember(packet.id) { mutableIntStateOf(if(packet.response.isNotBlank()) 1 else 0) }
    var view by remember(packet.id) { mutableStateOf("预览") }
    var overrideKind by remember(packet.id,tab) {mutableStateOf<BodyKind?>(null)}
    var viewerMenu by remember {mutableStateOf(false)}
    var domainMenu by remember {mutableStateOf(false)}
    var showHeaders by remember(packet.id,tab) {mutableStateOf(false)}
    var showParameters by remember(packet.id) {mutableStateOf(false)}
    var prepared by remember {mutableStateOf<PreparedBody?>(null)}
    var find by remember(packet.id) { mutableStateOf("") }
    var showFind by remember { mutableStateOf(false) }
    var tools by remember { mutableStateOf<String?>(null) }
    var showReplay by remember { mutableStateOf(false) }
    var copied by remember(packet.id) { mutableStateOf("") }
    val clipboard=LocalClipboard.current; val scope=rememberCoroutineScope(); val colors=MaterialTheme.colorScheme
    fun copy(label: String,text: String) { scope.launch {clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label,text)));copied=label} }
    val body64=if(tab==0) packet.requestBodyBase64 else if(tab==1) packet.responseBodyBase64 else packet.payloadBase64
    val bytes=remember(body64) {runCatching {Base64.getDecoder().decode(body64)}.getOrDefault(byteArrayOf())}
    val headers=if(tab==0) packet.requestHeaders else packet.responseHeaders
    val fallback=if(tab==0) packet.request else packet.response
    var rendered by remember { mutableStateOf("") }
    LaunchedEffect(bytes,headers,view,tab,fallback,overrideKind) {
        val result=withContext(Dispatchers.Default) {
            val body=BodyPreview.prepare(bytes,headers)
            val formatted=runCatching {
                when {tab==2 || view=="Hex" ->BodyInspection.hex(bytes);view=="Base64" ->body64;view=="文本" ->body.text
                    body.error.isNotBlank() ->body.error+"\n\n"+BodyInspection.hex(bytes)
                    bytes.isNotEmpty() ->BodyPreview.format(body,headers,overrideKind ?: body.kind)
                    else ->if(headers.isBlank()) fallback.ifBlank {"尚未捕获这部分内容"} else "（正文为空）"}
            }.getOrElse {"无法按${(overrideKind ?: body.kind).label}解析：${it.message}\n\n${body.text}"}
            body to formatted
        }
        prepared=result.first;rendered=result.second
    }
    if(showReplay) ReplayDialog(packet) { showReplay = false }
    tools?.let { initial -> Dialog(onDismissRequest={tools=null}) {
        Surface(shape=MaterialTheme.shapes.extraLarge,modifier=Modifier.fillMaxWidth().fillMaxHeight(.9f)) {
            Column(Modifier.padding(20.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {TextButton(onClick={tools=null}) {Text("返回报文")}}
                Box(Modifier.weight(1f)) {ToolsScreen(initial)}
            }
        }
    } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start=16.dp,end=8.dp,top=6.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            AppAvatar(packet.app,32.dp,packet.packageName)
            Column(Modifier.weight(1f)) {
                Text(packet.host,style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                SmallLabel("${packet.app} · ${formatBytes(packet.bytes)}${packet.durationMs?.let { " · ${it}ms" }.orEmpty()}")
            }
            Box {
                IconButton(onClick={domainMenu=true}) {Icon(Icons.Outlined.FilterAlt,"此域名的操作")}
                DropdownMenu(expanded=domainMenu,onDismissRequest={domainMenu=false}) {
                    DropdownMenuItem(text={Text("只看此域名")},onClick={domainMenu=false;onDomain(packet.host,false)})
                    DropdownMenuItem(text={Text("排除此域名")},onClick={domainMenu=false;onDomain(packet.host,true)})
                    DropdownMenuItem(text={Text("复制 URL")},onClick={domainMenu=false;copy("URL","https://${packet.host}${packet.path}")})
                }
            }
            IconButton(onClick=onClose) {Icon(Icons.Outlined.Close,"关闭详情")}
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { showReplay = true }) {
                    Icon(Icons.Outlined.Replay, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("重发")
                }
                TextButton(onClick = { copy("cURL", PacketActions.curl(packet)) }) {
                    Icon(if (copied == "cURL") Icons.Outlined.Check else Icons.Outlined.Terminal, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (copied == "cURL") "已复制 cURL" else "复制 cURL")
                }
            }
            Row(Modifier.padding(horizontal=16.dp).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                Tag(packet.method, methodColor(packet.method))
                Tag(packet.protocol)
                packet.status?.let { Tag(it.toString(), statusColor(it)) }
                packet.durationMs?.let { Tag("${it} ms") }
                packet.streamId?.let { Tag("stream $it") }
                if(copied.isNotBlank() && copied != "cURL") Tag("已复制 $copied", TagTone.Success)
            }
            SelectionContainer {Text(packet.path.substringBefore('?'),Modifier.padding(horizontal=16.dp,vertical=8.dp),style=MaterialTheme.typography.bodySmall.copy(fontFamily=Mono),maxLines=3)}
            PrimaryTabRow(selectedTabIndex=tab) {
                listOf("请求","响应","原始","信息").forEachIndexed { i,label -> Tab(selected=tab==i,onClick={tab=i;find=""},text={Text(label)}) }
            }
            if(tab<3) {
                if(tab<2) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf("预览","文本","Hex","Base64").forEach { v -> FilterChip(selected=view==v,onClick={view=v},label={Text(v)}) }
                }
                if(tab<2 && view=="预览") Box(Modifier.padding(horizontal=16.dp)) {
                    TextButton(onClick={viewerMenu=true}) {Text(if(overrideKind==null) "自动识别 · ${prepared?.kind?.label ?: "…"}" else "按 ${overrideKind!!.label} 查看");Icon(Icons.Outlined.ExpandMore,null)}
                    DropdownMenu(expanded=viewerMenu,onDismissRequest={viewerMenu=false}) {
                        DropdownMenuItem(text={Text("自动识别")},onClick={overrideKind=null;viewerMenu=false})
                        BodyKind.entries.forEach {kind ->DropdownMenuItem(text={Text(kind.label)},onClick={overrideKind=kind;viewerMenu=false})}
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text(if(tab==2) "TLS 原始字节" else if(view=="预览") "自动解析正文" else "正文 · $view",Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                    IconButton(onClick={showFind=!showFind}) {Icon(Icons.Outlined.Search,"查找正文",Modifier.size(20.dp))}
                    IconButton(onClick={tools=if(view=="Base64") body64 else rendered}) {Icon(Icons.Outlined.DataObject,"用工具解析",Modifier.size(20.dp))}
                    IconButton(onClick={copy("内容",if(tab==2) rendered else headers+"\n\n"+rendered)}) {Icon(if(copied=="内容") Icons.Outlined.Check else Icons.Outlined.ContentCopy,"复制报文",Modifier.size(20.dp))}
                }
                if(showFind) OutlinedTextField(find,{find=it},Modifier.fillMaxWidth().padding(horizontal=16.dp),singleLine=true,label={Text("查找正文")},supportingText={if(find.isNotBlank()) Text("${Regex(Regex.escape(find),RegexOption.IGNORE_CASE).findAll(rendered).count()} 处匹配")})
            }
            Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                if (packet.truncated || packet.decodingNote.isNotBlank()) {
                    Surface(color = colors.errorContainer, contentColor = colors.onErrorContainer, shape = MaterialTheme.shapes.medium) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (packet.truncated) Text("内容已截断：每条 TLS 调用最多 192 KB、每方向正文最多 512 KB；原始字节最多 64 KB。", style = MaterialTheme.typography.bodySmall)
                            if (packet.decodingNote.isNotBlank()) Text(packet.decodingNote, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if(tab==3) {
                    DetailValue("应用",packet.app);DetailValue("包名",packet.packageName.ifBlank {"未识别"})
                    DetailValue("UID / PID","${packet.uid ?: "?"} / ${packet.pid}")
                    DetailValue("线程",packet.threadName);DetailValue("接收时间",timeOf(packet.timestamp))
                    DetailValue("TLS 连接",packet.connectionId.ifBlank {packet.nativeUuid})
                    packet.streamId?.let {DetailValue("HTTP/2 stream",it.toString());DetailValue("传输状态","请求 ${if(packet.requestComplete) "完成" else "未结束"} · 响应 ${if(packet.responseComplete) "完成" else "未结束"}")}
                    SmallLabel(if(packet.streamId!=null) "同一 TLS 连接内按 stream 关联请求与响应，原始页保留捕获的帧字节。" else "HTTP/1 按连接与顺序关联；未识别协议按 TLS 事件保留。")
                    OutlinedButton(onClick={copy("URL","https://${packet.host}${packet.path}")}) {Text("复制 URL")}
                } else {
                    if(tab==0 && packet.path.contains('?')) {
                        TextButton(onClick={showParameters=!showParameters}) {Text("查询参数");Icon(if(showParameters) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,null)}
                        if(showParameters) FieldList(BodyPreview.parameters(packet.path.substringAfter('?')))
                    }
                    if(tab<2 && headers.isNotBlank()) {
                        TextButton(onClick={showHeaders=!showHeaders}) {Text("HEADERS");Icon(if(showHeaders) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,null)}
                        if(showHeaders) CodeBlock(headers,"")
                    }
                    if(tab<2) SmallLabel("BODY · ${bytes.size} bytes${if(packet.streamId!=null && !(if(tab==0) packet.requestComplete else packet.responseComplete)) " · 仍在接收或未观察到结束" else ""}")
                    if(tab<2) prepared?.let {body ->SmallLabel("${body.mime.ifBlank {"未标注 Content-Type"}} · ${body.charset}${if(body.bytes.size!=bytes.size) " · 解压后 ${formatBytes(body.bytes.size.toLong())}" else ""}")}
                    val body=prepared
                    if(tab<2 && view=="预览" && find.isBlank() && body!=null && body.error.isBlank() && bytes.isNotEmpty() && !rendered.startsWith("无法按")) StructuredBody(body,headers,overrideKind ?: body.kind,rendered)
                    else CodeBlock(rendered,find)
                    if(tab==2) TextButton(onClick={copy("原始 Base64",packet.payloadBase64)}) {Text("复制原始 Base64")}
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable internal fun CodeBlock(text: String,find: String) {
    val colors=MaterialTheme.colorScheme
    val styled=remember(text,find,colors.primaryContainer,colors.onPrimaryContainer) {buildAnnotatedString {
        append(text)
        if(find.isNotBlank()) Regex(Regex.escape(find),RegexOption.IGNORE_CASE).findAll(text).take(2000).forEach {m -> addStyle(SpanStyle(background=colors.primaryContainer,color=colors.onPrimaryContainer),m.range.first,m.range.last+1)}
    } }
    SelectionContainer {Text(styled,Modifier.fillMaxWidth().background(colors.surfaceContainer,MaterialTheme.shapes.small).horizontalScroll(rememberScrollState()).padding(12.dp),style=MaterialTheme.typography.bodySmall.copy(fontFamily=Mono,lineHeight=20.sp),softWrap=false)}
}
@Composable private fun DetailValue(label: String,value: String) {Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {SmallLabel(label);SelectionContainer {Text(value,style=MaterialTheme.typography.bodyMedium)}}}
