package dev.utap.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.utap.data.*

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
    status: CaptureState,
    elapsed: Int,
    showApp: Boolean,
    groupByDomain: Boolean,
    onGroup: (Boolean) -> Unit,
    paused: Boolean,
    onTogglePause: () -> Unit,
    wide: Boolean,
    selected: Long?,
    onPacket: (Packet) -> Unit,
    onReplay: (Packet) -> Unit,
    onCopyUrl: (Packet) -> Unit,
    onCopyCurl: (Packet) -> Unit,
    onDomain: (String, Boolean) -> Unit,
    preparingExport: Boolean,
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
    onExportPackets: (List<Packet>, ExportFormat) -> Unit,
    multiSelectMode: Boolean,
    onMultiSelect: (Boolean) -> Unit,
    onComparePackets: ((Packet, Packet) -> Unit)? = null,
    onBlockDomain: ((String) -> Unit)? = null,
) {
    val listState = key(criteria, groupByDomain, activeHistorySession?.id) { rememberLazyListState() }
    var selectedIds by rememberSaveable(stateSaver = SelectedIdsSaver) { mutableStateOf(emptySet<Long>()) }
    fun finishSelection() {
        onMultiSelect(false)
        selectedIds = emptySet()
    }
    BackHandler(enabled = multiSelectMode, onBack = ::finishSelection)
    val visibleIds = remember(multiSelectMode, filtered) {
        if (multiSelectMode) filtered.mapTo(mutableSetOf()) { it.id } else emptySet<Long>()
    }
    LaunchedEffect(visibleIds) {
        selectedIds = selectedIds.intersect(visibleIds)
    }
    val favoriteIds = remember(favorites) {
        buildSet { favorites.forEach { add(it.packetId); add(it.packet.id) } }
    }
    val favoriteUuids = remember(favorites) {
        favorites.mapNotNullTo(mutableSetOf()) { it.packet.nativeUuid.takeIf(String::isNotBlank) }
    }
    var advanced by rememberSaveable(activeHistorySession?.id) { mutableStateOf(false) }
    var expandedDomains by rememberSaveable(stateSaver = ExpandedDomainsSaver) { mutableStateOf(emptySet<String>()) }
    val groups = remember(filtered, criteria.order, groupByDomain) {
        if (groupByDomain) groupCapturePackets(filtered, criteria.order) else emptyList()
    }
    val margin = if (wide) 20.dp else 16.dp
    val colors = MaterialTheme.colorScheme
    val activeFilters = remember(criteria) { criteria.activeFilters() }
    if (advanced) AdvancedFilters(criteria, source, activeHistorySession != null, onCriteria) { advanced = false }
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
            onEnterMultiSelect = { onMultiSelect(true); selectedIds = setOf(packet.id) },
            onDelete = { onDeletePackets(setOf(packet.id)) },
            showApp = showApp, compact = groupByDomain,
        )
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        stickyHeader {
            Surface(color = colors.surface) {
                Column(
                    Modifier.fillMaxWidth().padding(start = margin, end = margin, top = 4.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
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
                    if (activeFilters.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            activeFilters.forEach { (rawLabel, cleared) ->
                                val label = if (criteria.app.isNotBlank() && cleared.app.isBlank()) {
                                    remember(source, criteria.app) {
                                        source.firstOrNull { it.packageName == criteria.app }?.app?.takeIf { it.isNotBlank() } ?: rawLabel
                                    }
                                } else rawLabel
                                InputChip(
                                    selected = true, onClick = { onCriteria(cleared) }, modifier = Modifier.widthIn(max = 200.dp),
                                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    trailingIcon = { Icon(Icons.Outlined.Close, "移除筛选", Modifier.size(16.dp)) },
                                )
                            }
                            if (activeFilters.size > 1) TextButton(onClick = { onCriteria(RequestFilter(query = criteria.query)) }) {
                                Text("重置筛选")
                            }
                        }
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
                    } else {
                        CaptureSummary(
                            grouped = groupByDomain, onGroup = onGroup,
                            status = status, elapsed = elapsed, paused = paused, onResume = onTogglePause,
                            count = filtered.size, total = source.size, filtered = activeFilters.isNotEmpty() || criteria.query.isNotBlank(),
                            inHistory = activeHistorySession != null, preparingExport = preparingExport,
                        )
                    }
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = .5f))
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
                    status == CaptureState.STARTING -> "正在挂载抓包引擎…"
                    status == CaptureState.RUNNING -> "操作目标应用以产生请求"
                    status == CaptureState.ERROR -> "请在设置 › 高级设置中检查引擎日志"
                    else -> "选择目标应用，点右上角「开始」"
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
                if (expanded) {
                    val preview = !multiSelectMode && group.domain.isNotBlank()
                    packetRows(if (preview) group.rows.take(3) else group.rows, indented = true, requestRow)
                    if (preview) item(key = "only:${group.domain}") {
                        Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(start = margin + 16.dp)) {
                            TextButton(onClick = { onDomain(group.domain, false) }) {
                                Text("只看此域名")
                                Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        } else packetRows(filtered, indented = false, requestRow)
    }
}

@Composable private fun CaptureSummary(
    grouped: Boolean, onGroup: (Boolean) -> Unit,
    status: CaptureState, elapsed: Int, paused: Boolean, onResume: () -> Unit,
    count: Int, total: Int, filtered: Boolean, inHistory: Boolean, preparingExport: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    var viewMenu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            Row(Modifier.clickable(role = Role.Button, onClickLabel = "切换列表视图") { viewMenu = true }
                .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (grouped) "按域名" else "全部请求", style = MaterialTheme.typography.titleSmall)
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp))
            }
            DropdownMenu(expanded = viewMenu, onDismissRequest = { viewMenu = false }) {
                ActionMenuItem("全部请求", Icons.AutoMirrored.Outlined.List, { viewMenu = false }) { onGroup(false) }
                ActionMenuItem("按域名", Icons.Outlined.Language, { viewMenu = false }) { onGroup(true) }
            }
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                paused -> TextButton(onClick = onResume, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp))
                    Text("恢复显示", maxLines = 1)
                }
                status == CaptureState.RUNNING -> {
                    Box(Modifier.size(7.dp).background(LocalUTapColors.current.success, CircleShape))
                    SmallLabel("抓包中 · %02d:%02d".format(elapsed / 60, elapsed % 60), maxLines = 1)
                }
                status == CaptureState.STARTING -> SmallLabel("挂载中")
                status == CaptureState.ERROR -> Text("引擎异常", style = MaterialTheme.typography.labelMedium, color = colors.error)
                !inHistory && total > 0 -> SmallLabel("已停止")
            }
        }
        if (preparingExport) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        SmallLabel(if (filtered) "$count / $total 条" else "$total 条", maxLines = 1)
    }
}

@Composable private fun DomainGroupRow(
    group: CaptureDomainGroup, expanded: Boolean, margin: Dp, modifier: Modifier, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().background(if (expanded) colors.surfaceContainerLow else colors.surface)
            .clickable(role = Role.Button, onClickLabel = if (expanded) "收起域名" else "展开域名", onClick = onClick)
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .padding(horizontal = margin, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight, null,
            Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(group.domain.ifBlank { "未知目标" }, style = MaterialTheme.typography.titleMedium,
                color = if (expanded) colors.primary else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            SmallLabel(formatBytes(group.bytes), maxLines = 1)
        }
        if (group.hasIssues) Icon(Icons.Outlined.WarningAmber, "含异常请求", Modifier.size(16.dp), tint = LocalUTapColors.current.warning)
        SmallLabel("${group.rows.size} 条")
    }
    HorizontalDivider(Modifier.padding(horizontal = margin), color = colors.outlineVariant.copy(alpha = .5f), thickness = .5.dp)
}

private fun LazyListScope.packetRows(rows: List<Packet>, indented: Boolean, content: @Composable (Packet) -> Unit) {
    itemsIndexed(rows, key = { _, packet -> packet.id }, contentType = { _, _ -> "request" }) { index, packet ->
        val colors = MaterialTheme.colorScheme
        val indent = if (indented) Modifier.background(colors.surfaceContainerLow).padding(start = 16.dp) else Modifier
        Column(Modifier.animateItem().then(indent)) {
            content(packet)
            if (index < rows.lastIndex) HorizontalDivider(
                Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant.copy(alpha = .5f), thickness = .5.dp,
            )
        }
    }
}

@Composable private fun CaptureSearch(criteria: RequestFilter, onCriteria: (RequestFilter) -> Unit, onAdvanced: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val placeholder = if (criteria.area == SearchArea.URL) "搜索域名、路径或应用" else "搜索${criteria.area.label}"
    Surface(color = colors.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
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
            VerticalDivider(Modifier.height(20.dp), color = colors.outline)
            TextButton(onClick = onAdvanced, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Icon(Icons.Outlined.Tune, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("筛选")
            }
        }
    }
}
