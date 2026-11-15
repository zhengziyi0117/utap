package dev.netguard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.netguard.*
import dev.netguard.data.*

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable fun CaptureScreen(state: UiState, vm: CaptureViewModel, wide: Boolean, selected: Long?, onPacket: (Packet) -> Unit, onExport: (List<Packet>) -> Unit, onClear: () -> Unit, criteria: RequestFilter, onCriteria: (RequestFilter) -> Unit) {
    var domainPicker by remember {mutableStateOf(false)}
    var advanced by remember {mutableStateOf(false)}
    var picker by remember { mutableStateOf(false) }
    var frozen by remember { mutableStateOf<List<Packet>?>(null) }
    var preview by rememberSaveable { mutableStateOf(false) }
    val running=state.status==CaptureState.RUNNING
    val starting=state.status==CaptureState.STARTING
    val locked=running || starting
    val colors=MaterialTheme.colorScheme
    LaunchedEffect(state.packets.isEmpty()) {if(state.packets.isEmpty()) frozen=null}
    val source=(frozen ?: state.packets).filter { state.config.targetPackage.isBlank() || it.packageName==state.config.targetPackage }
    val filtered=remember(source,criteria) {criteria.apply(source)}
    if(domainPicker) DomainPicker(source,criteria,onCriteria) {domainPicker=false}
    if(advanced) AdvancedFilters(criteria,onCriteria) {advanced=false}
    if(picker) AppPicker(state.config,vm::selectApp) {picker=false}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom=14.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("网络抓包",style=MaterialTheme.typography.headlineMedium)
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                        StatusDot(running)
                        SmallLabel(when(state.status) { CaptureState.RUNNING -> "正在捕获 · %02d:%02d".format(state.elapsed/60,state.elapsed%60); CaptureState.STARTING -> "正在挂载 TLS 探针…"; CaptureState.ERROR -> "引擎异常 · 查看设置"; else -> "已停止 · 记录保留" })
                    }
                }
                Button(onClick=vm::toggle) { Icon(if(locked) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,null,Modifier.size(20.dp));Spacer(Modifier.width(5.dp));Text(if(locked) "停止" else "开始抓包") }
            }
            OutlinedButton(onClick={picker=true},enabled=!locked,modifier=Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Apps,null,Modifier.size(19.dp));Spacer(Modifier.width(10.dp))
                Text(if(state.config.targetPackage.isBlank()) "全部应用" else state.config.targetLabel.ifBlank {state.config.targetPackage},Modifier.weight(1f),textAlign=androidx.compose.ui.text.style.TextAlign.Start)
                Text(if(locked) "停止后切换" else "选择应用",style=MaterialTheme.typography.labelSmall)
                Icon(Icons.Outlined.ExpandMore,null)
            }
            if(state.config.targetPackage.isNotBlank()) SmallLabel(state.config.targetPackage,Modifier.padding(bottom=5.dp))
            Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                SmallLabel("${state.packets.size} 条 · ${formatBytes(state.packets.sumOf {it.bytes})} · ${formatBytes(state.rates.lastOrNull() ?: 0)}/s",Modifier.weight(1f))
                TextButton(onClick=vm::testRequest,enabled=running && state.config.targetPackage.isBlank()) {Text("链路自检")}
            }
            if(state.testResult.isNotBlank()) SmallLabel(state.testResult)
        }
        stickyHeader {
            Surface(color=colors.background) {
                Column {
                    OutlinedTextField(criteria.query,{onCriteria(criteria.copy(query=it))},Modifier.fillMaxWidth(),placeholder={Text("搜索 · ${criteria.area.label}")},leadingIcon={Icon(Icons.Outlined.Search,null)},trailingIcon={if(criteria.query.isNotEmpty()) IconButton(onClick={onCriteria(criteria.copy(query=""))}) {Icon(Icons.Outlined.Close,"清除搜索")}},singleLine=true,shape=RoundedCornerShape(12.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        FilterChip(criteria.domains.isNotEmpty() || criteria.excluded.isNotEmpty(),{domainPicker=true},label={Text("域名${if(criteria.domains.isNotEmpty() || criteria.excluded.isNotEmpty()) " (${criteria.domains.size}/${criteria.excluded.size})" else ""}")},leadingIcon={Icon(Icons.Outlined.Language,null,Modifier.size(16.dp))})
                        FilterChip(criteria.count>0,{advanced=true},label={Text("筛选${if(criteria.count>0) " (${criteria.count})" else ""}")},leadingIcon={Icon(Icons.Outlined.FilterList,null,Modifier.size(16.dp))})
                        FilterChip(criteria.protocol=="HTTP/2",{onCriteria(criteria.copy(protocol=if(criteria.protocol=="HTTP/2") "" else "HTTP/2"))},label={Text("HTTP/2")})
                        FilterChip(criteria.onlyIssues,{onCriteria(criteria.copy(onlyIssues=!criteria.onlyIssues))},label={Text("异常")})
                        if(criteria.count>0 || criteria.query.isNotBlank()) TextButton(onClick={onCriteria(RequestFilter())}) {Text("清除筛选")}

                    }
                    if(criteria.domains.isNotEmpty() || criteria.excluded.isNotEmpty()) Text("${if(criteria.domains.isNotEmpty()) "观察："+criteria.domains.joinToString() else "观察全部域名"}${if(criteria.excluded.isNotEmpty()) " · 排除："+criteria.excluded.joinToString() else ""}${if(criteria.subdomains) "（含子域名）" else ""}",style=MaterialTheme.typography.bodySmall,color=colors.primary,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        SmallLabel("${filtered.size} / ${source.size} 条${if(frozen!=null) " · 已暂停显示" else ""}",Modifier.weight(1f))
                        IconButton(onClick={frozen=if(frozen==null) state.packets else null}) {Icon(if(frozen==null) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,if(frozen==null) "暂停显示" else "恢复实时显示")}
                        IconButton(onClick={preview=!preview}) {Icon(if(preview) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,if(preview) "收起报文预览" else "展开报文预览",tint=if(preview) colors.primary else colors.onSurfaceVariant)}
                        IconButton(onClick={onExport(filtered)},enabled=filtered.isNotEmpty()) {Icon(Icons.Outlined.FileDownload,"导出筛选结果")}
                        IconButton(onClick=onClear,enabled=source.isNotEmpty()) {Icon(Icons.Outlined.DeleteOutline,"清空记录")}
                    }
                }
            }
        }
        if(filtered.isEmpty()) item {EmptyState(Icons.AutoMirrored.Outlined.ManageSearch,"暂无匹配记录",if(locked) "打开目标应用并操作，或清除筛选条件" else "选择应用后开始抓包")}
        items(filtered,key={it.id}) { p ->
            Column(Modifier.animateItem()) {
                PacketRow(p,wide,p.id==selected) {onPacket(p)}
                if(preview) Text((p.response.ifBlank {p.request}).substringAfter("\n\n", "正文尚未捕获").take(240).replace("\n"," "),Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),style=MaterialTheme.typography.bodySmall.copy(fontFamily=Mono),color=colors.onSurfaceVariant,maxLines=3,overflow=TextOverflow.Ellipsis)
                HorizontalDivider(color=colors.outlineVariant,thickness=.5.dp)
            }
        }
    }
}

@Composable fun TrafficScreen(state: UiState) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item { PageHeading("流量分析", "当前会话已捕获事件的流量统计") }
        item {
            Surface(shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(24.dp)) {
                    SmallLabel("累计捕获流量")
                    Text(formatBytes(state.packets.sumOf { it.bytes }), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.headlineLarge)
                    TrafficChart(state.rates, Modifier.padding(top = 24.dp), height = 200.dp)
                }
            }
        }
        item { Text("域名流量排行", style = MaterialTheme.typography.titleLarge) }
        val groups = state.packets.groupBy { it.host }.mapValues { it.value.sumOf { p -> p.bytes } }.toList().sortedByDescending { it.second }
        val total = groups.sumOf { it.second }.coerceAtLeast(1)
        items(groups.take(20), key = { it.first }) { (host, bytes) ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(host, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatBytes(bytes), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                LinearProgressIndicator(progress = { bytes.toFloat()/total }, modifier = Modifier.fillMaxWidth().height(6.dp), color = colors.primary, trackColor = colors.surfaceContainerHigh, gapSize = 0.dp, drawStopIndicator = {})
            }
        }
        if(groups.isEmpty()) item { EmptyState(Icons.Outlined.BarChart, "暂无流量数据", "捕获事件后即可查看统计") }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable fun AppsScreen(state: UiState, onSelect: (String) -> Unit) {
    val groups = state.packets.groupBy { it.app }.toList().sortedByDescending { it.second.sumOf { p -> p.bytes } }
    LazyColumn {
        item { PageHeading("关联应用", "查看当前记录中出现的应用与进程") }
        items(groups, key = { it.first }) { (name, packets) ->
            Surface(onClick = { onSelect(name) }, shape = RoundedCornerShape(18.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    AppAvatar(name, 48.dp, packets.first().packageName)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        SmallLabel("${packets.size} 条记录 · ${packets.map { it.host }.distinct().size} 个目标")
                    }
                    Text(formatBytes(packets.sumOf { it.bytes }), style = MaterialTheme.typography.bodyMedium)
                    Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if(groups.isEmpty()) item { EmptyState(Icons.Outlined.Apps, "暂无关联应用", "捕获事件后将按进程归类展示") }
        item { SmallLabel("根据进程 PID、UID 和系统包管理器识别真实应用。", Modifier.padding(top = 12.dp)) }
    }
}

@Composable fun SettingsScreen(state: UiState, vm: CaptureViewModel) {
    var config by remember(state.config) { mutableStateOf(state.config) }
    var saved by remember { mutableStateOf(false) }
    val locked = state.status == CaptureState.RUNNING || state.status == CaptureState.STARTING
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        PageHeading("设置", "配置抓包引擎与使用偏好")
        Text("抓包引擎", style = MaterialTheme.typography.titleMedium)
        Text("内置 eCapture v2.11.0 · arm64 · Root", style = MaterialTheme.typography.bodyMedium)
        SmallLabel("自动检测 BTF，兼容当前设备的 non-CO-RE 内核。无需手动下载或安装引擎。")
        HorizontalDivider(color = colors.outlineVariant)
        Text("eCapture 配置", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(config.binary, { config = config.copy(binary = it); saved = false }, label = { Text("二进制路径") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !locked, shape = RoundedCornerShape(12.dp), textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono))
        OutlinedTextField(config.library, { config = config.copy(library = it); saved = false }, label = { Text("TLS 动态库路径") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !locked, shape = RoundedCornerShape(12.dp), textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono))
        OutlinedTextField(config.sslVersion, { config = config.copy(sslVersion = it); saved = false }, label = { Text("SSL 版本标识（可选）") }, supportingText = { Text("默认留空，按设备 Android 版本选择 BoringSSL 探针") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !locked, shape = RoundedCornerShape(12.dp))
        OutlinedTextField(config.pid, { config = config.copy(pid = it); saved = false }, label = { Text("目标进程 PID（可选）") }, supportingText = { Text("留空捕获匹配动态库的所有进程") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !locked, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { vm.saveConfig(config); saved = true }, enabled = !locked) { Text(if(saved) "已保存" else "保存配置") }
            OutlinedButton(onClick = { vm.saveConfig(config); vm.inspect() }, enabled = !locked) { Icon(Icons.AutoMirrored.Outlined.FactCheck, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("检查设备") }
        }
        if(state.diagnostic.isNotEmpty()) Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(14.dp)) { Text(state.diagnostic, Modifier.padding(18.dp), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono)) }
        if(state.logTail.isNotBlank()) {
            Text("引擎运行日志", style = MaterialTheme.typography.titleMedium)
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(state.logTail.takeLast(10000), style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) { Text("深色外观", style = MaterialTheme.typography.titleMedium); SmallLabel("为长时间分析提供更柔和的显示") }
            Switch(state.dark, vm::setDark)
        }
        HorizontalDivider(color = colors.outlineVariant)
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("关于 NetGuard", style = MaterialTheme.typography.titleMedium)
            SmallLabel("版本 0.4.0 · Jetpack Compose / Material 3")
            SmallLabel("抓包通过前台服务持续运行，切换应用不会停止。可从应用或通知停止抓包；记录可导出 JSON。")
            SmallLabel("HTTP/2 按连接及 stream 重组头块与正文。捕获中途开始、截断或缺失事件会影响压缩表；QUIC / HTTP/3 与隐藏符号库暂不覆盖。")
        }
        Spacer(Modifier.height(24.dp))
    }
}
