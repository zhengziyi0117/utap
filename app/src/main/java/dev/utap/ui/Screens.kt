package dev.utap.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.utap.*
import dev.utap.data.*

enum class ExportFormat { HAR, JSON }

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable fun CaptureScreen(
    state: UiState,
    vm: CaptureViewModel,
    wide: Boolean,
    selected: Long?,
    onPacket: (Packet) -> Unit,
    onExport: (List<Packet>, ExportFormat) -> Unit,
    onClear: () -> Unit,
    onToast: (String) -> Unit,
    criteria: RequestFilter,
    onCriteria: (RequestFilter) -> Unit,
) {
    var domainPicker by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var exportMenu by remember { mutableStateOf(false) }
    var showLibs by remember { mutableStateOf(false) }
    var frozen by remember { mutableStateOf<List<Packet>?>(null) }
    var preview by rememberSaveable { mutableStateOf(false) }
    val running = state.status == CaptureState.RUNNING
    val starting = state.status == CaptureState.STARTING
    val locked = running || starting
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(state.packets.isEmpty()) { if (state.packets.isEmpty()) frozen = null }
    val source = (frozen ?: state.packets).filter { state.config.targetPackage.isBlank() || it.packageName == state.config.targetPackage }
    val filtered = remember(source, criteria) { criteria.apply(source) }
    if (domainPicker) DomainPicker(source, criteria, onCriteria) { domainPicker = false }
    if (advanced) AdvancedFilters(criteria, onCriteria) { advanced = false }
    if (picker) AppPicker(state.config, vm::selectApp) { picker = false }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Surface(
                color = colors.surfaceContainerLow,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            onClick = { if (!locked) picker = true },
                            enabled = !locked,
                            color = colors.surface,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (state.config.targetPackage.isNotBlank()) {
                                    AppAvatar(state.config.targetLabel.ifBlank { state.config.targetPackage }, size = 28.dp, packageName = state.config.targetPackage)
                                } else {
                                    Icon(Icons.Outlined.Apps, null, Modifier.size(22.dp), tint = colors.primary)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (state.config.targetPackage.isBlank()) "全部应用" else state.config.targetLabel.ifBlank { state.config.targetPackage },
                                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    SmallLabel(
                                        if (state.config.targetPackage.isNotBlank()) state.config.targetPackage
                                        else if (locked) "运行中不可切换" else "点击选择目标应用"
                                    )
                                }
                                if (!locked) Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                            }
                        }
                        if (state.config.targetPackage.isNotBlank() && running) {
                            FilledTonalIconButton(onClick = {
                                vm.relaunchTarget { res ->
                                    onToast(if (res.isSuccess) "已冷重启目标应用" else "重启失败：${res.exceptionOrNull()?.message}")
                                }
                            }) {
                                Icon(Icons.Outlined.RestartAlt, "冷重启目标应用", Modifier.size(20.dp))
                            }
                        }
                        Button(
                            onClick = vm::toggle,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            colors = if (locked) ButtonDefaults.buttonColors(containerColor = colors.error) else ButtonDefaults.buttonColors(),
                        ) {
                            Icon(if (locked) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (starting) "挂载中" else if (running) "停止" else "开始")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusDot(running)
                        SmallLabel(
                            when (state.status) {
                                CaptureState.RUNNING -> "%02d:%02d · ${state.packets.size} 条 · ${formatBytes(state.packets.sumOf { it.bytes })} · ${formatBytes(state.rates.lastOrNull() ?: 0)}/s".format(state.elapsed / 60, state.elapsed % 60)
                                CaptureState.STARTING -> "正在挂载 TLS 探针…"
                                CaptureState.ERROR -> "引擎异常 · 请查看设置日志"
                                else -> "已停止 · 保留 ${state.packets.size} 条记录"
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (state.attachedLibs.isNotEmpty()) {
                            Surface(onClick = { showLibs = !showLibs }, color = colors.primaryContainer.copy(alpha = .6f), shape = RoundedCornerShape(6.dp)) {
                                Text("${state.attachedLibs.size} 库", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = colors.onPrimaryContainer)
                            }
                        }
                        if (running && state.config.targetPackage.isBlank()) {
                            TextButton(onClick = vm::testRequest, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("自检") }
                        }
                    }
                    if (showLibs && state.attachedLibs.isNotEmpty()) {
                        SmallLabel("已挂载 TLS 库：${state.attachedLibs.joinToString(" · ")}")
                    }
                    if (state.testResult.isNotBlank()) SmallLabel(state.testResult)
                }
            }
        }
        stickyHeader {
            Surface(color = colors.background) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        criteria.query,
                        { onCriteria(criteria.copy(query = it)) },
                        Modifier.fillMaxWidth(),
                        placeholder = { Text("搜索 · ${criteria.area.label}") },
                        leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(19.dp)) },
                        trailingIcon = {
                            if (criteria.query.isNotEmpty()) IconButton(onClick = { onCriteria(criteria.copy(query = "")) }) {
                                Icon(Icons.Outlined.Close, "清除搜索")
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                    )
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            criteria.domains.isNotEmpty() || criteria.excluded.isNotEmpty(),
                            { domainPicker = true },
                            label = { Text("域名${if (criteria.domains.isNotEmpty() || criteria.excluded.isNotEmpty()) " (${criteria.domains.size}/${criteria.excluded.size})" else ""}") },
                            leadingIcon = { Icon(Icons.Outlined.Language, null, Modifier.size(15.dp)) },
                        )
                        FilterChip(
                            criteria.count > 0,
                            { advanced = true },
                            label = { Text("筛选${if (criteria.count > 0) " (${criteria.count})" else ""}") },
                            leadingIcon = { Icon(Icons.Outlined.FilterList, null, Modifier.size(15.dp)) },
                        )
                        FilterChip(
                            BodyKind.JSON in criteria.kinds,
                            { onCriteria(criteria.copy(kinds = if (BodyKind.JSON in criteria.kinds) criteria.kinds - BodyKind.JSON else criteria.kinds + BodyKind.JSON)) },
                            label = { Text("JSON") },
                        )
                        FilterChip(
                            criteria.protocol == "HTTP/2",
                            { onCriteria(criteria.copy(protocol = if (criteria.protocol == "HTTP/2") "" else "HTTP/2")) },
                            label = { Text("HTTP/2") },
                        )
                        FilterChip(
                            criteria.onlyIssues,
                            { onCriteria(criteria.copy(onlyIssues = !criteria.onlyIssues)) },
                            label = { Text("异常") },
                        )
                        if (criteria.count > 0 || criteria.query.isNotBlank()) TextButton(onClick = { onCriteria(RequestFilter()) }) { Text("重置") }
                    }
                    if (criteria.domains.isNotEmpty() || criteria.excluded.isNotEmpty()) {
                        Text(
                            "${if (criteria.domains.isNotEmpty()) "观察：" + criteria.domains.joinToString() else "观察全部域名"}${if (criteria.excluded.isNotEmpty()) " · 排除：" + criteria.excluded.joinToString() else ""}${if (criteria.subdomains) "（含子域名）" else ""}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        SmallLabel("${filtered.size} / ${source.size} 条${if (frozen != null) " · 已暂停显示" else ""}", Modifier.weight(1f))
                        IconButton(onClick = { frozen = if (frozen == null) state.packets else null }) {
                            Icon(if (frozen == null) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, if (frozen == null) "暂停显示" else "恢复实时显示")
                        }
                        IconButton(onClick = { preview = !preview }) {
                            Icon(if (preview) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, if (preview) "收起报文预览" else "展开报文预览", tint = if (preview) colors.primary else colors.onSurfaceVariant)
                        }
                        Box {
                            IconButton(onClick = { exportMenu = true }, enabled = filtered.isNotEmpty()) {
                                Icon(Icons.Outlined.FileDownload, "导出筛选结果")
                            }
                            DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("导出标准 HAR 1.2（推荐）") },
                                    leadingIcon = { Icon(Icons.Outlined.Language, null) },
                                    onClick = { exportMenu = false; onExport(filtered, ExportFormat.HAR) },
                                )
                                DropdownMenuItem(
                                    text = { Text("导出 uTap JSON") },
                                    leadingIcon = { Icon(Icons.Outlined.DataObject, null) },
                                    onClick = { exportMenu = false; onExport(filtered, ExportFormat.JSON) },
                                )
                            }
                        }
                        IconButton(onClick = onClear, enabled = source.isNotEmpty()) {
                            Icon(Icons.Outlined.DeleteOutline, "清空记录")
                        }
                    }
                }
            }
        }
        if (filtered.isEmpty()) item {
            EmptyState(
                Icons.AutoMirrored.Outlined.ManageSearch,
                "暂无匹配记录",
                if (locked) "操作目标应用产生请求，或点上方「冷重启」重建 TLS 连接" else "选择目标应用后点击开始",
            )
        }
        items(filtered, key = { it.id }) { p ->
            Column(Modifier.animateItem()) {
                PacketRow(p, wide, p.id == selected) { onPacket(p) }
                if (preview) {
                    Text(
                        (p.response.ifBlank { p.request }).substringAfter("\n\n", "正文尚未捕获").take(240).replace("\n", " "),
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                        color = colors.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HorizontalDivider(color = colors.outlineVariant, thickness = .5.dp)
            }
        }
    }
}

@Composable fun TrafficScreen(state: UiState, onSelectDomain: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { PageHeading("流量分析", "点击任意域名可直接跳转查看该域名的所有请求") }
        item {
            Surface(shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(20.dp)) {
                    SmallLabel("累计捕获流量")
                    Text(formatBytes(state.packets.sumOf { it.bytes }), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.headlineLarge)
                    TrafficChart(state.rates, Modifier.padding(top = 20.dp), height = 180.dp)
                }
            }
        }
        item { Text("域名流量排行", style = MaterialTheme.typography.titleLarge) }
        val groups = state.packets.groupBy { it.host }
            .map { (host, list) -> Triple(host, list.size, list.sumOf { it.bytes }) }
            .sortedByDescending { it.third }
        val total = groups.sumOf { it.third }.coerceAtLeast(1)
        items(groups.take(30), key = { it.first }) { (host, count, bytes) ->
            Column(
                Modifier.fillMaxWidth().clickable { onSelectDomain(host) }.padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(host, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    SmallLabel("$count 条 · ${formatBytes(bytes)}")
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                }
                LinearProgressIndicator(progress = { bytes.toFloat() / total }, modifier = Modifier.fillMaxWidth().height(6.dp), color = colors.primary, trackColor = colors.surfaceContainerHigh, gapSize = 0.dp, drawStopIndicator = {})
            }
        }
        if (groups.isEmpty()) item { EmptyState(Icons.Outlined.BarChart, "暂无流量数据", "捕获事件后即可查看统计") }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable fun AppsScreen(state: UiState, onSelect: (String) -> Unit) {
    val groups = state.packets.groupBy { it.app }.toList().sortedByDescending { it.second.sumOf { p -> p.bytes } }
    LazyColumn {
        item { PageHeading("关联应用", "点击应用可直接跳转至抓包页按该应用筛选") }
        items(groups, key = { it.first }) { (name, packets) ->
            Surface(onClick = { onSelect(name) }, shape = RoundedCornerShape(16.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    AppAvatar(name, 42.dp, packets.first().packageName)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        SmallLabel("${packets.size} 条记录 · ${packets.map { it.host }.distinct().size} 个域名")
                    }
                    Text(formatBytes(packets.sumOf { it.bytes }), style = MaterialTheme.typography.bodyMedium)
                    Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (groups.isEmpty()) item { EmptyState(Icons.Outlined.Apps, "暂无关联应用", "捕获事件后将按进程归类展示") }
        item { SmallLabel("根据进程 PID、UID 和系统包管理器识别真实应用。", Modifier.padding(top = 12.dp)) }
    }
}

@Composable fun SettingsScreen(state: UiState, vm: CaptureViewModel, onOpenWebInspector: () -> Unit) {
    var config by remember(state.config) { mutableStateOf(state.config) }
    var saved by remember { mutableStateOf(false) }
    val locked = state.status == CaptureState.RUNNING || state.status == CaptureState.STARTING
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        PageHeading("设置", "配置抓包引擎、冷启动与电脑大屏协同")
        Surface(color = colors.surfaceContainerLow, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("就绪后自动冷重启目标应用", style = MaterialTheme.typography.titleMedium)
                        SmallLabel("开始抓包后自动结束旧连接并打开所选应用，避免 HTTP/2 压缩表残缺")
                    }
                    Switch(state.autoLaunchTarget, vm::setAutoLaunchTarget)
                }
                HorizontalDivider(color = colors.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("电脑大屏协同（Web Inspector）", style = MaterialTheme.typography.titleMedium)
                        SmallLabel(if (state.webInspectorRunning) "运行中 · 端口 ${state.webInspectorPort} · 口令 ${state.webInspectorToken}" else "在电脑浏览器实时大屏查看、搜索与导出 HAR")
                    }
                    OutlinedButton(onClick = onOpenWebInspector) { Text(if (state.webInspectorRunning) "查看地址" else "开启") }
                }
                HorizontalDivider(color = colors.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("深色外观", style = MaterialTheme.typography.titleMedium)
                        SmallLabel("为长时间分析提供更柔和的显示")
                    }
                    Switch(state.dark, vm::setDark)
                }
            }
        }
        Text("抓包引擎", style = MaterialTheme.typography.titleMedium)
        Text("内置 eCapture v2.11.0 + 自有 arm64 APK Uprobe · Root", style = MaterialTheme.typography.bodyMedium)
        SmallLabel("自动检测 BTF，兼容 non-CO-RE 内核；每方向正文上限 512 KB，解压上限 1 MB。")
        HorizontalDivider(color = colors.outlineVariant)
        Text("eCapture 高级配置", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(config.binary, { config = config.copy(binary = it); saved = false }, label = { Text("二进制路径") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !locked, shape = RoundedCornerShape(12.dp), textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono))
        OutlinedTextField(config.library, { config = config.copy(library = it); saved = false }, label = { Text("TLS 动态库路径") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !locked, shape = RoundedCornerShape(12.dp), textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono))
        OutlinedTextField(config.sslVersion, { config = config.copy(sslVersion = it); saved = false }, label = { Text("SSL 版本标识（可选）") }, supportingText = { Text("默认留空，按设备 Android 版本选择 BoringSSL 探针") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !locked, shape = RoundedCornerShape(12.dp))
        OutlinedTextField(config.pid, { config = config.copy(pid = it); saved = false }, label = { Text("目标进程 PID（可选）") }, supportingText = { Text("留空捕获匹配动态库的所有进程") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !locked, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { vm.saveConfig(config); saved = true }, enabled = !locked) { Text(if (saved) "已保存" else "保存配置") }
            OutlinedButton(onClick = { vm.saveConfig(config); vm.inspect() }, enabled = !locked) { Icon(Icons.AutoMirrored.Outlined.FactCheck, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("检查设备") }
        }
        if (state.diagnostic.isNotEmpty()) Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(14.dp)) { Text(state.diagnostic, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono)) }
        if (state.logTail.isNotBlank()) {
            Text("引擎运行日志", style = MaterialTheme.typography.titleMedium)
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(state.logTail.takeLast(10000), style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("关于 uTap", style = MaterialTheme.typography.titleMedium)
            SmallLabel("版本 0.5.0 · Jetpack Compose / Material 3")
            SmallLabel("支持标准 HAR 1.2 / JSON 导出、本地请求编辑重发、电脑大屏 Web Inspector 协同与目标应用一键冷重启。")
            SmallLabel("HTTP/2 按连接及 stream 重组头块与正文；QUIC / HTTP/3 与隐藏符号静态 TLS 库暂不覆盖。")
        }
        Spacer(Modifier.height(24.dp))
    }
}
