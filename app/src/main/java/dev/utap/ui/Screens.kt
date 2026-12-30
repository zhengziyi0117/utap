package dev.utap.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.utap.*
import dev.utap.data.*

import kotlinx.coroutines.launch

enum class ExportFormat { HAR, JSON }

internal class CaptureDomainGroup(val domain: String, val rows: List<Packet>) {
    val bytes = rows.sumOf { it.bytes }
    val latest = rows.maxOf { it.timestamp }
    val hasIssues = rows.any(RequestFilter::hasIssue)
}

internal fun groupCapturePackets(filtered: List<Packet>, order: RequestOrder): List<CaptureDomainGroup> {
    val groups = filtered.groupBy { RequestFilter.domain(it.host) }.map { (domain, rows) ->
        CaptureDomainGroup(domain, rows)
    }
    val byLatest = compareByDescending<CaptureDomainGroup> { it.latest }.thenBy { it.domain }
    val comparator = if (order == RequestOrder.SIZE) compareByDescending<CaptureDomainGroup> { it.bytes }.then(byLatest) else byLatest
    return groups.sortedWith(comparator)
}

private val ExpandedDomainsSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })

private val SelectedIdsSaver = listSaver<Set<Long>, Long>(save = { it.toList() }, restore = { it.toSet() })

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable fun CaptureScreen(
    source: List<Packet>,
    filtered: List<Packet>,
    captureActive: Boolean,
    paused: Boolean,
    onTogglePause: () -> Unit,
    wide: Boolean,
    selected: Long?,
    onPacket: (Packet) -> Unit,
    onReplay: (Packet) -> Unit,
    onCopyUrl: (Packet) -> Unit,
    onCopyCurl: (Packet) -> Unit,
    onDomain: (String, Boolean) -> Unit,
    onExport: (ExportFormat) -> Unit,
    preparingExport: Boolean,
    onClear: () -> Unit,
    criteria: RequestFilter,
    onCriteria: (RequestFilter) -> Unit,
    activeHistorySession: CaptureSessionMeta? = null,
    onExitHistory: () -> Unit = {},
    favorites: List<FavoriteItem> = emptyList(),
    onToggleFavorite: (Packet) -> Unit = {},
    highlightRules: List<HighlightRule> = emptyList(),
    manualHighlights: Map<Long, HighlightColor> = emptyMap(),
    autoMarkRead: Boolean = false,
    readPacketIds: Set<Long> = emptySet(),
    onSetManualHighlight: (Long, HighlightColor?) -> Unit = { _, _ -> },
    onDeletePackets: (Set<Long>) -> Unit = {},
    onExportPackets: (List<Packet>, ExportFormat) -> Unit = { _, format -> onExport(format) },
    multiSelectTrigger: Int = 0,
    onComparePackets: ((Packet, Packet) -> Unit)? = null,
    onBlockDomain: ((String) -> Unit)? = null,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var multiSelectMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable(stateSaver = SelectedIdsSaver) { mutableStateOf(emptySet<Long>()) }
    fun finishSelection() {
        multiSelectMode = false
        selectedIds = emptySet()
    }
    LaunchedEffect(multiSelectTrigger) {
        if (multiSelectTrigger > 0) {
            multiSelectMode = !multiSelectMode
            if (!multiSelectMode) selectedIds = emptySet()
        }
    }
    LaunchedEffect(activeHistorySession?.id, source.isEmpty()) { finishSelection() }
    val visibleIds = remember(multiSelectMode, filtered) {
        if (multiSelectMode) filtered.mapTo(mutableSetOf()) { it.id } else emptySet<Long>()
    }
    LaunchedEffect(visibleIds) {
        if (multiSelectMode) selectedIds = selectedIds.intersect(visibleIds)
    }
    val favoriteIds = remember(favorites) {
        buildSet { favorites.forEach { add(it.packetId); add(it.packet.id) } }
    }
    val favoriteUuids = remember(favorites) {
        favorites.mapNotNullTo(mutableSetOf()) { it.packet.nativeUuid.takeIf(String::isNotBlank) }
    }
    var domainPicker by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var exportMenu by remember { mutableStateOf(false) }
    var groupByDomain by rememberSaveable { mutableStateOf(false) }
    var expandedDomains by rememberSaveable(stateSaver = ExpandedDomainsSaver) { mutableStateOf(emptySet<String>()) }
    val groups = remember(filtered, criteria.order, groupByDomain) {
        if (groupByDomain) groupCapturePackets(filtered, criteria.order) else emptyList()
    }
    val totalBytes = remember(filtered) { filtered.sumOf { it.bytes } }
    val margin = if (wide) 20.dp else 16.dp
    val colors = MaterialTheme.colorScheme
    if (domainPicker) DomainPicker(source, criteria, onCriteria) { domainPicker = false }
    if (advanced) AdvancedFilters(criteria, onCriteria) { advanced = false }
    val requestRow: @Composable (Packet) -> Unit = { packet ->
        PacketRow(packet, wide, selected == packet.id,
            onClick = { onPacket(packet) }, onReplay = { onReplay(packet) },
            onCopyUrl = { onCopyUrl(packet) }, onCopyCurl = { onCopyCurl(packet) },
            onOnlyDomain = { onDomain(packet.host, false) }, onExcludeDomain = { onDomain(packet.host, true) },
            onBlockDomain = onBlockDomain?.let { cb -> { cb(packet.host) } },
            highlight = HighlightEngine.resolve(packet, manualHighlights, highlightRules),
            dimmedAsRead = autoMarkRead && packet.id in readPacketIds,
            isFavorited = packet.id in favoriteIds || packet.nativeUuid in favoriteUuids,
            multiSelectMode = multiSelectMode, checked = packet.id in selectedIds,
            onToggleCheck = { selectedIds = if (packet.id in selectedIds) selectedIds - packet.id else selectedIds + packet.id },
            onToggleFavorite = { onToggleFavorite(packet) },
            onSetHighlight = { onSetManualHighlight(packet.id, it) },
            onEnterMultiSelect = { multiSelectMode = true; selectedIds = setOf(packet.id) },
            onDelete = { onDeletePackets(setOf(packet.id)) },
        )
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
        stickyHeader {
            Surface(color = colors.surface) {
                Column(
                    Modifier.fillMaxWidth().padding(start = margin, end = margin, top = 4.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (activeHistorySession != null) {
                        Surface(color = colors.secondaryContainer, shape = RoundedCornerShape(14.dp)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Outlined.History, null, Modifier.size(18.dp))
                                Text("历史会话 · ${activeHistorySession.name}", Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                TextButton(onClick = onExitHistory) { Text("返回实时") }
                            }
                        }
                    }
                    CaptureSearch(criteria, onCriteria, onAdvanced = { advanced = true })
                    if (criteria.useRegex && criteria.query.isNotBlank() && criteria.regexError.isNotBlank()) {
                        Text("正则无效：${criteria.regexError}", color = colors.error, style = MaterialTheme.typography.labelSmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        listOf("全部请求", "域名列表").forEachIndexed { index, label ->
                            val grouped = index == 1
                            SegmentedButton(selected = groupByDomain == grouped, onClick = {
                                if (groupByDomain == grouped) scope.launch { listState.animateScrollToItem(0) }
                                else groupByDomain = grouped
                            }, shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(label) }
                        }
                    }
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
                        val opaqueTlsCount = remember(source) { source.count(RequestFilter::isOpaqueTls) }
                        FilterChip(
                            selected = criteria.hideUnknownTls,
                            onClick = { onCriteria(criteria.copy(hideUnknownTls = !criteria.hideUnknownTls)) },
                            label = { Text(if (opaqueTlsCount > 0) "隐藏原始 TLS · $opaqueTlsCount" else "隐藏原始 TLS") },
                        )
                        if (criteria != RequestFilter()) TextButton(onClick = { onCriteria(RequestFilter()) }) { Text("重置") }
                    }
                    if (multiSelectMode) {
                        Surface(color = colors.secondaryContainer, shape = RoundedCornerShape(14.dp)) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("已选 ${selectedIds.size} 项", style = MaterialTheme.typography.labelLarge)
                                val allSelected = visibleIds.isNotEmpty() && selectedIds == visibleIds
                                TextButton(onClick = { selectedIds = if (allSelected) emptySet() else visibleIds }) {
                                    Text(if (allSelected) "清除选择" else "全选")
                                }
                                if (onComparePackets != null && selectedIds.size == 2) {
                                    FilledTonalButton(onClick = {
                                        val pair = filtered.filter { it.id in selectedIds }.sortedBy { it.timestamp }
                                        if (pair.size == 2) {
                                            onComparePackets(pair[0], pair[1])
                                            finishSelection()
                                        }
                                    }) { Text("对比") }
                                }
                                IconButton(enabled = selectedIds.isNotEmpty() && !preparingExport, onClick = {
                                    onExportPackets(filtered.filter { it.id in selectedIds }, ExportFormat.HAR)
                                }) { Icon(Icons.Outlined.FileDownload, "导出所选 HAR") }
                                IconButton(enabled = selectedIds.isNotEmpty(), onClick = {
                                    onDeletePackets(selectedIds)
                                    finishSelection()
                                }) { Icon(Icons.Outlined.DeleteOutline, "删除所选请求") }
                                TextButton(onClick = ::finishSelection) { Text("完成") }
                            }
                        }
                    } else Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmallLabel("${filtered.size} 条 · ${formatBytes(totalBytes)}${if (paused) " · 已暂停" else ""}", Modifier.weight(1f), maxLines = 1)
                        val action = Modifier.size(width = 48.dp, height = 32.dp)
                        IconButton(onClick = onTogglePause, enabled = activeHistorySession == null, modifier = action) {
                            Icon(if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                                if (paused) "恢复实时显示" else "暂停实时显示", Modifier.requiredSize(20.dp))
                        }
                        Box {
                            IconButton(onClick = { exportMenu = true }, enabled = filtered.isNotEmpty() && !preparingExport, modifier = action) {
                                if (preparingExport) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Outlined.FileDownload, "导出筛选结果", Modifier.requiredSize(20.dp))
                            }
                            DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                                DropdownMenuItem(text = { Text("导出 HAR 1.2") }, onClick = { exportMenu = false; onExport(ExportFormat.HAR) })
                                DropdownMenuItem(text = { Text("导出 JSON") }, onClick = { exportMenu = false; onExport(ExportFormat.JSON) })
                            }
                        }
                        IconButton(onClick = onClear, enabled = activeHistorySession == null && source.isNotEmpty(), modifier = action) {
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
                    activeHistorySession != null -> "此历史会话没有请求"
                    paused -> "恢复实时显示以查看新记录"
                    captureActive -> "操作目标应用以产生请求"
                    else -> "点击右下角「开始抓包」"
                },
            )
        }
        if (groupByDomain) {
            groups.forEach { group ->
                val expanded = group.domain in expandedDomains
                item(key = "domain:${group.domain}", contentType = "domain") {
                    DomainGroupRow(group, expanded, margin, Modifier.animateItem()) {
                        expandedDomains = if (expanded) expandedDomains - group.domain else expandedDomains + group.domain
                    }
                }
                if (expanded) packetRows(group.rows, indented = true, requestRow)
            }
        } else packetRows(filtered, indented = false, requestRow)
    }
}

@Composable private fun DomainGroupRow(
    group: CaptureDomainGroup, expanded: Boolean, margin: Dp, modifier: Modifier, onClick: () -> Unit,
) {
    val first = group.rows.first()
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (expanded) "收起域名" else "展开域名", onClick = onClick)
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .padding(horizontal = margin, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppAvatar(first.app, 32.dp, first.packageName)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(first.host.ifBlank { "未知目标" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallLabel("${group.rows.size} 条 · ${formatBytes(group.bytes)}", maxLines = 1)
                if (group.hasIssues) Icon(Icons.Outlined.WarningAmber, "含异常请求", Modifier.size(16.dp), tint = LocalUTapColors.current.warning)
            }
        }
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
            Modifier.size(20.dp), tint = colors.onSurfaceVariant)
    }
}

private fun LazyListScope.packetRows(rows: List<Packet>, indented: Boolean, content: @Composable (Packet) -> Unit) {
    itemsIndexed(rows, key = { _, packet -> packet.id }, contentType = { _, _ -> "request" }) { index, packet ->
        val colors = MaterialTheme.colorScheme
        val indent = if (indented) Modifier.background(colors.surfaceContainerLow.copy(alpha = .45f)).padding(start = 16.dp) else Modifier
        Column(Modifier.animateItem().then(indent)) {
            content(packet)
            if (index < rows.lastIndex) HorizontalDivider(
                Modifier.padding(start = 64.dp, end = 16.dp), color = colors.outlineVariant.copy(alpha = .5f), thickness = .5.dp,
            )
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
        HorizontalDivider(color = colors.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("AMOLED 纯黑模式", style = MaterialTheme.typography.titleSmall)
                SmallLabel("深色模式下使用纯黑背景")
            }
            Switch(checked = state.amoledBlack, onCheckedChange = vm::setAmoledBlack,
                modifier = Modifier.semantics { contentDescription = "AMOLED 纯黑模式" })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun SettingsScreen(
    state: UiState,
    vm: CaptureViewModel,
    wide: Boolean = false,
    onOpenCryptoRules: (() -> Unit)? = null,
    onOpenBlockRules: (() -> Unit)? = null,
    onOpenWebInspector: () -> Unit,
) {
    var help by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    AdaptiveColumns(wide, Modifier.fillMaxSize(), spacing = 16.dp, primary = {
        PageHeading("设置", compact = true)
        AppearanceSettings(state, vm)
        SettingsCard {
            Text("自动保留历史", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HistoryRetention.entries.forEach { retention ->
                    FilterChip(state.historyRetention == retention, { vm.setHistoryRetention(retention) }, { Text(retention.label) })
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("查看后自动标记已读", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Switch(checked = state.autoMarkRead, onCheckedChange = vm::setAutoMarkRead,
                    modifier = Modifier.semantics { contentDescription = "查看后自动标记已读" })
            }
            if (onOpenCryptoRules != null) {
                HorizontalDivider(color = colors.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("自动解密规则 (AES)", style = MaterialTheme.typography.titleSmall)
                        SmallLabel("已启用 ${state.cryptoRules.count { it.enabled }} / ${state.cryptoRules.size} 条")
                    }
                    FilledTonalButton(onClick = onOpenCryptoRules) { Text("管理") }
                }
            }
            if (onOpenBlockRules != null) {
                HorizontalDivider(color = colors.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("域名拦截屏蔽 (Root)", style = MaterialTheme.typography.titleSmall)
                        SmallLabel("${if (state.blockEnabled) "生效中" else "未启用"} · ${state.blockRules.count { it.enabled }} 条规则")
                    }
                    FilledTonalButton(onClick = onOpenBlockRules) { Text("管理") }
                }
            }
        }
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("抓包时切后台自动画中画", style = MaterialTheme.typography.titleSmall)
                    SmallLabel("返回桌面或切到目标应用时自动浮窗监控最新请求")
                }
                Switch(state.autoPipWhileCapturing, vm::setAutoPipWhileCapturing,
                    modifier = Modifier.semantics { contentDescription = "抓包时切后台自动画中画" })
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
