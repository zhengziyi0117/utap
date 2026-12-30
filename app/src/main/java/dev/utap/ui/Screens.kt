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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.utap.R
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
    val activeFilters = remember(criteria, LocalConfiguration.current) { criteria.activeFilters() }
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
                                Text(stringResource(R.string.capture_history_banner, activeHistorySession.name), Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                TextButton(onClick = onExitHistory) { Text(stringResource(R.string.capture_back_to_live)) }
                            }
                        }
                    }
                    CaptureSearch(criteria, onCriteria, onAdvanced = { advanced = true })
                    if (criteria.useRegex && criteria.query.isNotBlank() && criteria.regexError.isNotBlank()) {
                        Text(stringResource(R.string.common_invalid_regex_detail, criteria.regexError), color = colors.error, style = MaterialTheme.typography.labelSmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (activeFilters.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            activeFilters.forEach { (rawLabel, cleared) ->
                                val label = if (criteria.app.isNotBlank() && cleared.app.isBlank()) {
                                    val packet = remember(source, criteria.app) {
                                        source.firstOrNull { it.packageName.ifBlank { it.app } == criteria.app }
                                    }
                                    when {
                                        AppI18n.isUnknownApp(rawLabel) -> AppI18n.unknownApp()
                                        packet == null || AppI18n.isUnknownApp(packet.app) -> rawLabel
                                        else -> displayAppName(packet)
                                    }
                                } else rawLabel
                                InputChip(
                                    selected = true, onClick = { onCriteria(cleared) }, modifier = Modifier.widthIn(max = 200.dp),
                                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    trailingIcon = { Icon(Icons.Outlined.Close, stringResource(R.string.list_ui_remove_filter), Modifier.size(16.dp)) },
                                )
                            }
                            if (activeFilters.size > 1) TextButton(onClick = { onCriteria(RequestFilter(query = criteria.query)) }) {
                                Text(stringResource(R.string.list_ui_reset_filters))
                            }
                        }
                    }
                    if (multiSelectMode) {
                        Surface(color = colors.secondaryContainer, shape = RoundedCornerShape(14.dp)) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.capture_selected_count, selectedIds.size), style = MaterialTheme.typography.labelLarge)
                                val allSelected = visibleIds.isNotEmpty() && selectedIds == visibleIds
                                TextButton(onClick = { selectedIds = if (allSelected) emptySet() else visibleIds }) {
                                    Text(stringResource(if (allSelected) R.string.action_clear_selection else R.string.action_select_all))
                                }
                                if (onComparePackets != null && selectedIds.size == 2) {
                                    FilledTonalButton(onClick = {
                                        val pair = filtered.filter { it.id in selectedIds }.sortedBy { it.timestamp }
                                        if (pair.size == 2) {
                                            onComparePackets(pair[0], pair[1])
                                            finishSelection()
                                        }
                                    }) { Text(stringResource(R.string.action_compare)) }
                                }
                                IconButton(enabled = selectedIds.isNotEmpty() && !preparingExport, onClick = {
                                    onExportPackets(filtered.filter { it.id in selectedIds }, ExportFormat.HAR)
                                }) { Icon(Icons.Outlined.FileDownload, stringResource(R.string.capture_export_selected_har)) }
                                IconButton(enabled = selectedIds.isNotEmpty(), onClick = {
                                    onDeletePackets(selectedIds)
                                    finishSelection()
                                }) { Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.capture_delete_selected)) }
                                TextButton(onClick = ::finishSelection) { Text(stringResource(R.string.action_done)) }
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
                stringResource(if (source.isEmpty()) R.string.capture_empty_title else R.string.capture_empty_filtered_title),
                stringResource(when {
                    source.isNotEmpty() -> R.string.capture_empty_filtered_desc
                    activeHistorySession != null -> R.string.capture_empty_history_desc
                    paused -> R.string.capture_empty_paused_desc
                    status == CaptureState.STARTING -> R.string.list_ui_starting
                    status == CaptureState.RUNNING -> R.string.capture_empty_active_desc
                    status == CaptureState.ERROR -> R.string.list_ui_check_engine
                    else -> R.string.list_ui_start_hint
                }),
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
                                Text(stringResource(R.string.packet_only_domain))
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
            Row(Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.list_ui_switch_view)) { viewMenu = true }
                .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (grouped) R.string.capture_seg_domains else R.string.capture_seg_all),
                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp))
            }
            DropdownMenu(expanded = viewMenu, onDismissRequest = { viewMenu = false }) {
                ActionMenuItem(stringResource(R.string.capture_seg_all), Icons.AutoMirrored.Outlined.List, { viewMenu = false }) { onGroup(false) }
                ActionMenuItem(stringResource(R.string.capture_seg_domains), Icons.Outlined.Language, { viewMenu = false }) { onGroup(true) }
            }
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                paused -> TextButton(onClick = onResume, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp))
                    Text(stringResource(R.string.list_ui_resume), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                status == CaptureState.RUNNING -> {
                    Box(Modifier.size(7.dp).background(LocalUTapColors.current.success, CircleShape))
                    SmallLabel(stringResource(R.string.pip_capturing) + " · %02d:%02d".format(elapsed / 60, elapsed % 60), maxLines = 1)
                }
                status == CaptureState.STARTING -> SmallLabel(stringResource(R.string.fab_attaching), maxLines = 1)
                status == CaptureState.ERROR -> Text(stringResource(R.string.settings_ui_engine_error),
                    style = MaterialTheme.typography.labelMedium, color = colors.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                !inHistory && total > 0 -> SmallLabel(stringResource(R.string.list_ui_stopped), maxLines = 1)
            }
        }
        if (preparingExport) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        SmallLabel(if (filtered) stringResource(R.string.list_ui_filtered_count, count, total)
            else pluralStringResource(R.plurals.common_items_count, total, total), maxLines = 1)
    }
}

@Composable private fun DomainGroupRow(
    group: CaptureDomainGroup, expanded: Boolean, margin: Dp, modifier: Modifier, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val clickLabel = stringResource(if (expanded) R.string.capture_collapse_domain else R.string.capture_expand_domain)
    val stateDesc = stringResource(if (expanded) R.string.action_expanded else R.string.action_collapsed)
    Row(
        modifier.fillMaxWidth().background(if (expanded) colors.surfaceContainerLow else colors.surface)
            .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
            .semantics { stateDescription = stateDesc }
            .padding(horizontal = margin, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight, null,
            Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(displayHost(group.domain), style = MaterialTheme.typography.titleMedium,
                color = if (expanded) colors.primary else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            SmallLabel(formatBytes(group.bytes), maxLines = 1)
        }
        if (group.hasIssues) Icon(Icons.Outlined.WarningAmber, stringResource(R.string.capture_domain_has_issues), Modifier.size(16.dp), tint = LocalUTapColors.current.warning)
        SmallLabel(pluralStringResource(R.plurals.common_items_count, group.rows.size, group.rows.size), maxLines = 1)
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
    val placeholder = if (criteria.area == SearchArea.URL) stringResource(R.string.capture_search_default)
        else stringResource(R.string.capture_search_area, stringResource(criteria.area.labelRes()))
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
                Icon(Icons.Outlined.Close, stringResource(R.string.action_clear_search), Modifier.requiredSize(18.dp))
            }
            VerticalDivider(Modifier.height(20.dp), color = colors.outline)
            TextButton(onClick = onAdvanced, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Icon(Icons.Outlined.Tune, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.list_ui_filter), maxLines = 1)
            }
        }
    }
}
