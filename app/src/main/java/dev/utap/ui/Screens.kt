package dev.utap.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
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
    val margin = if (wide) 20.dp else 16.dp
    val running = state.status == CaptureState.RUNNING
    val starting = state.status == CaptureState.STARTING
    val locked = running || starting
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(state.packets.isEmpty()) { if (state.packets.isEmpty()) frozen = null }
    val snapshot = frozen ?: state.packets
    val source = remember(snapshot, state.config.targetPackage) { state.packetsForTarget(snapshot) }
    val filtered = remember(source, criteria) { criteria.apply(source) }
    if (domainPicker) DomainPicker(source, criteria, onCriteria) { domainPicker = false }
    if (advanced) AdvancedFilters(criteria, onCriteria) { advanced = false }
    if (picker) AppPicker(state.config, vm::selectApp) { picker = false }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(start = margin, end = margin, bottom = 12.dp),
                color = colors.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val target = state.config.targetPackage
                    val targetName = if (target.isBlank()) "全部应用" else state.config.targetLabel.ifBlank { target }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !locked, onClickLabel = "选择目标应用") { picker = true }
                                .padding(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (target.isNotBlank()) AppAvatar(targetName, 32.dp, target)
                            else Box(
                                Modifier.requiredSize(32.dp).background(colors.primaryContainer, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Outlined.Apps, null, Modifier.requiredSize(20.dp), tint = colors.onPrimaryContainer)
                            }
                            Text(targetName, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!locked) Icon(Icons.Outlined.ExpandMore, null, Modifier.requiredSize(18.dp), tint = colors.onSurfaceVariant)
                        }
                        if (running && target.isNotBlank()) {
                            FilledTonalIconButton(onClick = {
                                vm.relaunchTarget { result ->
                                    onToast(if (result.isSuccess) "已冷重启目标应用" else "重启失败：${result.exceptionOrNull()?.message}")
                                }
                            }) { Icon(Icons.Outlined.RestartAlt, "冷重启目标应用", Modifier.requiredSize(20.dp)) }
                        }
                        Button(
                            onClick = vm::toggle,
                            colors = if (locked) ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                                else ButtonDefaults.buttonColors(),
                        ) { Text(if (starting) "挂载中" else if (running) "停止" else "开始", maxLines = 1) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusDot(running)
                        val totalBytes = remember(state.packets) { state.packets.sumOf { it.bytes } }
                        SmallLabel(
                            when (state.status) {
                                CaptureState.RUNNING -> "%02d:%02d · ${state.packets.size} 条 · ${formatBytes(totalBytes)}".format(state.elapsed / 60, state.elapsed % 60)
                                CaptureState.STARTING -> "正在挂载探针…"
                                CaptureState.ERROR -> "引擎异常"
                                CaptureState.IDLE -> "就绪 · ${state.packets.size} 条"
                            }, Modifier.weight(1f), maxLines = 1,
                        )
                        if (state.attachedLibs.isNotEmpty()) {
                            Surface(onClick = { showLibs = !showLibs }, color = colors.secondaryContainer, shape = CircleShape) {
                                Text("${state.attachedLibs.size} 库", Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (running && target.isBlank()) {
                            TextButton(onClick = vm::testRequest, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("自检") }
                        }
                    }
                    if (showLibs && state.attachedLibs.isNotEmpty()) SmallLabel(state.attachedLibs.joinToString(" · "))
                    if (state.testResult.isNotBlank()) SmallLabel(state.testResult)
                }
            }
        }
        stickyHeader {
            Surface(color = colors.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = margin)) {
                    CaptureSearch(criteria, onCriteria, onAdvanced = { advanced = true })
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (criteria.app.isNotBlank()) {
                            val label = remember(source, criteria.app) {
                                source.firstOrNull { it.packageName == criteria.app }?.app?.takeIf { it.isNotBlank() } ?: criteria.app
                            }
                            InputChip(
                                selected = true, onClick = { onCriteria(criteria.copy(app = "")) },
                                modifier = Modifier.widthIn(max = 200.dp),
                                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                trailingIcon = { Icon(Icons.Outlined.Close, "清除应用筛选", Modifier.requiredSize(16.dp)) },
                            )
                        }
                        val domainCount = criteria.domains.size + criteria.excluded.size
                        FilterChip(domainCount > 0, { domainPicker = true },
                            label = { Text(if (domainCount > 0) "域名 · $domainCount" else "域名") })
                        FilterChip(criteria.protocol == "HTTP/2",
                            { onCriteria(criteria.copy(protocol = if (criteria.protocol == "HTTP/2") "" else "HTTP/2")) },
                            label = { Text("HTTP/2") })
                        FilterChip(BodyKind.JSON in criteria.kinds,
                            { onCriteria(criteria.copy(kinds = if (BodyKind.JSON in criteria.kinds) criteria.kinds - BodyKind.JSON else criteria.kinds + BodyKind.JSON)) },
                            label = { Text("JSON") })
                        FilterChip(criteria.onlyIssues, { onCriteria(criteria.copy(onlyIssues = !criteria.onlyIssues)) }, label = { Text("异常") })
                        if (criteria != RequestFilter()) TextButton(onClick = { onCriteria(RequestFilter()) }) { Text("重置") }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmallLabel("${filtered.size} 条${if (frozen != null) " · 已暂停" else ""}", Modifier.weight(1f), maxLines = 1)
                        val action = Modifier.size(width = 48.dp, height = 36.dp)
                        IconButton(onClick = { frozen = if (frozen == null) state.packets else null }, modifier = action) {
                            Icon(if (frozen == null) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                if (frozen == null) "暂停显示" else "恢复实时显示", Modifier.requiredSize(20.dp))
                        }
                        Box {
                            IconButton(onClick = { exportMenu = true }, enabled = filtered.isNotEmpty(), modifier = action) {
                                Icon(Icons.Outlined.FileDownload, "导出筛选结果", Modifier.requiredSize(20.dp))
                            }
                            DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                                DropdownMenuItem(text = { Text("导出 HAR 1.2") }, onClick = { exportMenu = false; onExport(filtered, ExportFormat.HAR) })
                                DropdownMenuItem(text = { Text("导出 JSON") }, onClick = { exportMenu = false; onExport(filtered, ExportFormat.JSON) })
                            }
                        }
                        IconButton(onClick = onClear, enabled = source.isNotEmpty(), modifier = action) {
                            Icon(Icons.Outlined.DeleteOutline, "清空记录", Modifier.requiredSize(20.dp))
                        }
                    }
                }
            }
        }
        if (filtered.isEmpty()) item {
            EmptyState(
                Icons.AutoMirrored.Outlined.ManageSearch,
                if (source.isEmpty()) "暂无抓包记录" else "暂无匹配记录",
                when {
                    source.isNotEmpty() -> "试试其他关键词，或重置筛选"
                    frozen != null -> "恢复实时显示以查看新记录"
                    locked -> "操作目标应用以产生请求"
                    else -> "选择目标应用后点击开始"
                },
            )
        }
        items(filtered, key = { it.id }) { p ->
            Column(Modifier.animateItem()) {
                PacketRow(p, wide, p.id == selected) { onPacket(p) }
                HorizontalDivider(color = colors.outlineVariant, thickness = .5.dp)
            }
        }
    }
}

@Composable private fun CaptureSearch(criteria: RequestFilter, onCriteria: (RequestFilter) -> Unit, onAdvanced: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val placeholder = if (criteria.area == SearchArea.URL) "搜索域名、路径或应用" else "搜索${criteria.area.label}"
    Surface(color = colors.surfaceContainerHigh, shape = CircleShape) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(start = 14.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = criteria.query, onValueChange = { onCriteria(criteria.copy(query = it)) },
                modifier = Modifier.weight(1f).semantics { contentDescription = placeholder },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                decorationBox = { inner ->
                    Row(Modifier.heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Outlined.Search, null, Modifier.requiredSize(20.dp), tint = colors.onSurfaceVariant)
                        Box(Modifier.weight(1f)) {
                            if (criteria.query.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            inner()
                        }
                    }
                },
            )
            if (criteria.query.isNotEmpty()) IconButton(onClick = { onCriteria(criteria.copy(query = "")) }, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Outlined.Close, "清除搜索", Modifier.requiredSize(18.dp))
            }
            IconButton(onClick = onAdvanced, modifier = Modifier.size(44.dp)) {
                BadgedBox(badge = { if (criteria.count > 0) Badge() }) {
                    Icon(Icons.Outlined.Tune, if (criteria.count > 0) "高级筛选，已选 ${criteria.count} 项" else "高级筛选",
                        Modifier.requiredSize(20.dp))
                }
            }
        }
    }
}

@Composable private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
    }
}

@Composable private fun AppearanceSettings(state: UiState, vm: CaptureViewModel) {
    val colors = MaterialTheme.colorScheme
    val supported = supportsDynamicColor()
    SettingsCard {
        Text("外观模式", style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ThemeMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = state.themeMode == mode, onClick = { vm.setThemeMode(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                ) { Text(mode.label, maxLines = 1) }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("莫奈动态取色", style = MaterialTheme.typography.titleSmall)
                SmallLabel(if (supported) "跟随系统壁纸配色" else "需要 Android 12+")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf(colors.primary, colors.secondary, colors.tertiary, colors.primaryContainer).forEach { swatch ->
                    Spacer(Modifier.requiredSize(8.dp).background(swatch, CircleShape))
                }
            }
            Switch(
                checked = state.dynamicColor && supported, onCheckedChange = vm::setDynamicColor, enabled = supported,
                modifier = Modifier.semantics { contentDescription = "莫奈动态取色" },
            )
        }
    }
}

@Composable fun SettingsScreen(state: UiState, vm: CaptureViewModel, wide: Boolean = false, onOpenWebInspector: () -> Unit) {
    var help by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    AdaptiveColumns(wide, Modifier.fillMaxSize(), spacing = 16.dp, primary = {
        PageHeading("设置", compact = true)
        AppearanceSettings(state, vm)
        SettingsCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("自动冷重启目标应用", style = MaterialTheme.typography.titleSmall)
                    SmallLabel("默认关闭 · 抓包时可手动冷重启", maxLines = 1)
                }
                Switch(state.autoLaunchTarget, vm::setAutoLaunchTarget,
                    modifier = Modifier.semantics { contentDescription = "自动冷重启目标应用" })
            }
            HorizontalDivider(color = colors.outlineVariant)
            LiveNotificationSettings()
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("电脑大屏协同", style = MaterialTheme.typography.titleSmall)
                    SmallLabel(if (state.webInspectorRunning) "运行中 · 端口 ${state.webInspectorPort}" else "尚未开启")
                }
                FilledTonalButton(onClick = onOpenWebInspector) { Text(if (state.webInspectorRunning) "查看" else "开启") }
            }
        }
    }) {
        EngineSettings(state, vm)
        SettingsCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("uTap v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                    SmallLabel("Root eBPF TLS 抓包 · Material 3")
                }
                TextButton(onClick = { help = true }) { Text("使用说明") }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    if (help) AlertDialog(
        onDismissRequest = { help = false },
        title = { Text("使用说明") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("在抓包页选择应用并点「开始」。自动冷重启默认关闭。抓包时可点目标应用旁的重启按钮，也可在设置中开启自动冷重启。")
                Text("点记录查看请求、响应和原始字节。右上角可以新建 OkHttp 请求或开启电脑协同。")
                SmallLabel("支持 HTTP/1 和 HTTP/2。QUIC / HTTP/3 与隐藏符号的静态 TLS 库暂不覆盖。")
            }
        },
        confirmButton = { TextButton(onClick = { help = false }) { Text("知道了") } },
    )
}

@Composable private fun LiveNotificationSettings() {
    val context = LocalContext.current
    var canPostPromoted by remember(context) { mutableStateOf<Boolean?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canPostPromoted = CaptureLiveIsland.canPostPromoted(context)
    }
    val subtitle = when (canPostPromoted) {
        true -> "已授权 Android 实况通知 · 抓包时自动上岛"
        false -> "需在系统设置中开启「实时更新」权限"
        null -> if (Build.VERSION.SDK_INT < 36) "已接入实况通知参数（视系统桌面支持）" else "暂无法读取实况通知授权状态"
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("实况通知 / 灵动岛", style = MaterialTheme.typography.titleSmall)
            SmallLabel(subtitle, maxLines = 1)
        }
        OutlinedButton(onClick = { CaptureLiveIsland.openLiveNotificationSettings(context) }) { Text("去设置") }
    }
}

@Composable private fun EngineSettings(state: UiState, vm: CaptureViewModel) {
    var config by remember(state.config) { mutableStateOf(state.config) }
    var saved by remember { mutableStateOf(false) }
    val needsAttention = state.status == CaptureState.ERROR || state.diagnostic.isNotBlank()
    var expanded by rememberSaveable { mutableStateOf(needsAttention) }
    var logs by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.status, state.diagnostic) { if (needsAttention) expanded = true }
    val locked = state.status == CaptureState.RUNNING || state.status == CaptureState.STARTING
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainerLow, shape = RoundedCornerShape(20.dp)) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("高级引擎配置", style = MaterialTheme.typography.titleMedium)
                    SmallLabel("eCapture v2.11.0 · Root")
                }
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    if (expanded) "收起引擎配置" else "展开引擎配置", Modifier.requiredSize(20.dp))
            }
            if (expanded) Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val update: (CaptureConfig) -> Unit = { config = it; saved = false }
                EngineField("二进制路径", config.binary, !locked, { update(config.copy(binary = it)) })
                EngineField("TLS 动态库路径", config.library, !locked, { update(config.copy(library = it)) })
                EngineField("SSL 版本标识（可选）", config.sslVersion, !locked, { update(config.copy(sslVersion = it)) })
                EngineField("目标进程 PID（可选）", config.pid, !locked, { update(config.copy(pid = it)) }, KeyboardType.Number)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.saveConfig(config); saved = true }, enabled = !locked) { Text(if (saved) "已保存" else "保存配置") }
                    OutlinedButton(onClick = { vm.saveConfig(config); vm.inspect() }, enabled = !locked) { Text("检查设备") }
                }
                if (state.diagnostic.isNotBlank()) SelectionContainer {
                    Text(state.diagnostic,
                        Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(12.dp)).padding(12.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
                }
                if (state.logTail.isNotBlank()) {
                    HorizontalDivider(color = colors.outlineVariant)
                    Row(Modifier.fillMaxWidth().clickable { logs = !logs }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("引擎日志", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Icon(if (logs) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            if (logs) "收起日志" else "展开日志", Modifier.requiredSize(20.dp))
                    }
                    if (logs) SelectionContainer { Text(state.logTail.takeLast(10000), style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono)) }
                }
            }
        }
    }
}

@Composable private fun EngineField(
    label: String, value: String, enabled: Boolean, onChange: (String) -> Unit, keyboard: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(label) }, shape = RoundedCornerShape(12.dp), textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard))
}
