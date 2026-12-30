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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.utap.R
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
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        listOf(R.string.capture_seg_all, R.string.capture_seg_domains).forEachIndexed { index, labelRes ->
                            val grouped = index == 1
                            SegmentedButton(selected = groupByDomain == grouped, onClick = {
                                if (groupByDomain == grouped) scope.launch { listState.animateScrollToItem(0) }
                                else groupByDomain = grouped
                            }, shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(stringResource(labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) }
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
                                trailingIcon = { Icon(Icons.Outlined.Close, stringResource(R.string.capture_clear_app_filter), Modifier.requiredSize(16.dp)) },
                            )
                        }
                        val domainCount = criteria.domains.size + criteria.excluded.size
                        FilterChip(domainCount > 0, { domainPicker = true },
                            label = { Text(if (domainCount > 0) stringResource(R.string.capture_filter_domain_count, domainCount) else stringResource(R.string.capture_filter_domain)) })
                        FilterChip(criteria.protocol == "HTTP/2",
                            { onCriteria(criteria.copy(protocol = if (criteria.protocol == "HTTP/2") "" else "HTTP/2")) },
                            label = { Text("HTTP/2") })
                        FilterChip(BodyKind.JSON in criteria.kinds,
                            { onCriteria(criteria.copy(kinds = if (BodyKind.JSON in criteria.kinds) criteria.kinds - BodyKind.JSON else criteria.kinds + BodyKind.JSON)) },
                            label = { Text("JSON") })
                        FilterChip(criteria.onlyIssues, { onCriteria(criteria.copy(onlyIssues = !criteria.onlyIssues)) }, label = { Text(stringResource(R.string.capture_filter_issues)) })
                        val opaqueTlsCount = remember(source) { source.count(RequestFilter::isOpaqueTls) }
                        FilterChip(
                            selected = criteria.hideUnknownTls,
                            onClick = { onCriteria(criteria.copy(hideUnknownTls = !criteria.hideUnknownTls)) },
                            label = {
                                Text(if (opaqueTlsCount > 0) stringResource(R.string.capture_filter_hide_tls_count, opaqueTlsCount)
                                    else stringResource(R.string.capture_filter_hide_tls))
                            },
                        )
                        if (criteria != RequestFilter()) TextButton(onClick = { onCriteria(RequestFilter()) }) { Text(stringResource(R.string.action_reset)) }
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
                    } else Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                        val sizeText = formatBytes(totalBytes)
                        SmallLabel(
                            stringResource(if (paused) R.string.capture_summary_paused else R.string.capture_summary_count, filtered.size, sizeText),
                            Modifier.weight(1f), maxLines = 1,
                        )
                        val action = Modifier.size(width = 48.dp, height = 32.dp)
                        IconButton(onClick = onTogglePause, enabled = activeHistorySession == null, modifier = action) {
                            Icon(if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                                stringResource(if (paused) R.string.menu_resume_live else R.string.menu_pause_live), Modifier.requiredSize(20.dp))
                        }
                        Box {
                            IconButton(onClick = { exportMenu = true }, enabled = filtered.isNotEmpty() && !preparingExport, modifier = action) {
                                if (preparingExport) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Outlined.FileDownload, stringResource(R.string.capture_export_filtered), Modifier.requiredSize(20.dp))
                            }
                            DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.menu_export_har)) }, onClick = { exportMenu = false; onExport(ExportFormat.HAR) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.menu_export_json)) }, onClick = { exportMenu = false; onExport(ExportFormat.JSON) })
                            }
                        }
                        IconButton(onClick = onClear, enabled = activeHistorySession == null && source.isNotEmpty(), modifier = action) {
                            Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.clear_dialog_confirm), Modifier.requiredSize(20.dp))
                        }
                    }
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
                    captureActive -> R.string.capture_empty_active_desc
                    else -> R.string.capture_empty_idle_desc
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
    val clickLabel = stringResource(if (expanded) R.string.capture_collapse_domain else R.string.capture_expand_domain)
    val stateDesc = stringResource(if (expanded) R.string.action_expanded else R.string.action_collapsed)
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
            .semantics { stateDescription = stateDesc }
            .padding(horizontal = margin, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppAvatar(displayAppName(first), 32.dp, first.packageName)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(displayHost(first.host), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallLabel(stringResource(R.string.capture_summary_count, group.rows.size, formatBytes(group.bytes)), maxLines = 1)
                if (group.hasIssues) Icon(Icons.Outlined.WarningAmber, stringResource(R.string.capture_domain_has_issues), Modifier.size(16.dp), tint = LocalUTapColors.current.warning)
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
    val placeholder = if (criteria.area == SearchArea.URL) stringResource(R.string.capture_search_default)
        else stringResource(R.string.capture_search_area, stringResource(criteria.area.labelRes()))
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
                Icon(Icons.Outlined.Close, stringResource(R.string.action_clear_search), Modifier.requiredSize(18.dp))
            }
            IconButton(onClick = onAdvanced, modifier = Modifier.size(44.dp)) {
                BadgedBox(badge = { if (criteria.count > 0) Badge() }) {
                    Icon(
                        Icons.Outlined.Tune,
                        if (criteria.count > 0) stringResource(R.string.capture_adv_filter_count, criteria.count)
                        else stringResource(R.string.capture_adv_filter),
                        Modifier.requiredSize(20.dp),
                    )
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
    val context = LocalContext.current
    val supported = supportsDynamicColor()
    var showLanguageDialog by remember { mutableStateOf(false) }
    val monetLabel = stringResource(R.string.settings_monet)
    val amoledLabel = stringResource(R.string.settings_amoled)
    SettingsCard {
        Text(stringResource(R.string.settings_appearance), style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ThemeMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = state.themeMode == mode, onClick = { vm.setThemeMode(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                ) { Text(stringResource(mode.labelRes()), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { showLanguageDialog = true }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.titleSmall)
                SmallLabel(state.appLanguage.displayName())
            }
            Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(monetLabel, style = MaterialTheme.typography.titleSmall)
                SmallLabel(stringResource(if (supported) R.string.settings_monet_on else R.string.settings_monet_off))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf(colors.primary, colors.secondary, colors.tertiary, colors.primaryContainer).forEach { swatch ->
                    Spacer(Modifier.requiredSize(8.dp).background(swatch, CircleShape))
                }
            }
            Switch(
                checked = state.dynamicColor && supported, onCheckedChange = vm::setDynamicColor, enabled = supported,
                modifier = Modifier.semantics { contentDescription = monetLabel },
            )
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(amoledLabel, style = MaterialTheme.typography.titleSmall)
                SmallLabel(stringResource(R.string.settings_amoled_desc))
            }
            Switch(checked = state.amoledBlack, onCheckedChange = vm::setAmoledBlack,
                modifier = Modifier.semantics { contentDescription = amoledLabel })
        }
    }
    if (showLanguageDialog) AlertDialog(
        onDismissRequest = { showLanguageDialog = false },
        title = { Text(stringResource(R.string.settings_language_dialog_title)) },
        text = {
            Column {
                AppLanguage.entries.forEach { lang ->
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.RadioButton) {
                            showLanguageDialog = false
                            if (lang != state.appLanguage) {
                                vm.setAppLanguage(lang, AppLocaleManager.findActivity(context))
                            }
                        }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = state.appLanguage == lang, onClick = null)
                        Text(lang.displayName(), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { showLanguageDialog = false }) { Text(stringResource(R.string.action_cancel)) }
        },
    )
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
    val autoReadLabel = stringResource(R.string.settings_auto_mark_read)
    val autoRelaunchLabel = stringResource(R.string.settings_auto_relaunch)
    val autoPipLabel = stringResource(R.string.settings_auto_pip)
    AdaptiveColumns(wide, Modifier.fillMaxSize(), spacing = 16.dp, primary = {
        PageHeading(stringResource(R.string.nav_settings), compact = true)
        AppearanceSettings(state, vm)
        SettingsCard {
            Text(stringResource(R.string.settings_auto_retention), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HistoryRetention.entries.forEach { retention ->
                    FilterChip(state.historyRetention == retention, { vm.setHistoryRetention(retention) }, { Text(stringResource(retention.labelRes())) })
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(autoReadLabel, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Switch(checked = state.autoMarkRead, onCheckedChange = vm::setAutoMarkRead,
                    modifier = Modifier.semantics { contentDescription = autoReadLabel })
            }
            if (onOpenCryptoRules != null) {
                HorizontalDivider(color = colors.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_crypto_title), style = MaterialTheme.typography.titleSmall)
                        SmallLabel(stringResource(R.string.settings_crypto_summary, state.cryptoRules.count { it.enabled }, state.cryptoRules.size))
                    }
                    FilledTonalButton(onClick = onOpenCryptoRules) { Text(stringResource(R.string.action_manage)) }
                }
            }
            if (onOpenBlockRules != null) {
                HorizontalDivider(color = colors.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_block_title), style = MaterialTheme.typography.titleSmall)
                        val status = stringResource(if (state.blockEnabled) R.string.settings_block_active else R.string.settings_block_inactive)
                        SmallLabel(stringResource(R.string.settings_block_summary, status, state.blockRules.count { it.enabled }))
                    }
                    FilledTonalButton(onClick = onOpenBlockRules) { Text(stringResource(R.string.action_manage)) }
                }
            }
        }
        SettingsCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(autoRelaunchLabel, style = MaterialTheme.typography.titleSmall)
                    SmallLabel(stringResource(R.string.settings_auto_relaunch_desc), maxLines = 1)
                }
                Switch(state.autoLaunchTarget, vm::setAutoLaunchTarget,
                    modifier = Modifier.semantics { contentDescription = autoRelaunchLabel })
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(autoPipLabel, style = MaterialTheme.typography.titleSmall)
                    SmallLabel(stringResource(R.string.settings_auto_pip_desc))
                }
                Switch(state.autoPipWhileCapturing, vm::setAutoPipWhileCapturing,
                    modifier = Modifier.semantics { contentDescription = autoPipLabel })
            }
            HorizontalDivider(color = colors.outlineVariant)
            LiveNotificationSettings()
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.inspector_title), style = MaterialTheme.typography.titleSmall)
                    SmallLabel(if (state.webInspectorRunning) stringResource(R.string.settings_inspector_running, state.webInspectorPort)
                        else stringResource(R.string.settings_inspector_idle))
                }
                FilledTonalButton(onClick = onOpenWebInspector) { Text(stringResource(if (state.webInspectorRunning) R.string.action_view else R.string.action_enable)) }
            }
        }
    }) {
        EngineSettings(state, vm)
        SettingsCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("uTap v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                    SmallLabel(stringResource(R.string.settings_about_sub))
                }
                TextButton(onClick = { help = true }) { Text(stringResource(R.string.settings_help)) }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    if (help) AlertDialog(
        onDismissRequest = { help = false },
        title = { Text(stringResource(R.string.settings_help)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.help_p1))
                Text(stringResource(R.string.help_p2))
                SmallLabel(stringResource(R.string.help_p3))
            }
        },
        confirmButton = { TextButton(onClick = { help = false }) { Text(stringResource(R.string.action_got_it)) } },
    )
}

@Composable private fun LiveNotificationSettings() {
    val context = LocalContext.current
    var canPostPromoted by remember(context) { mutableStateOf<Boolean?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canPostPromoted = CaptureLiveIsland.canPostPromoted(context)
    }
    val subtitle = stringResource(when (canPostPromoted) {
        true -> R.string.settings_live_granted
        false -> R.string.settings_live_denied
        null -> if (Build.VERSION.SDK_INT < 36) R.string.settings_live_legacy else R.string.settings_live_unknown
    })
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.settings_live_title), style = MaterialTheme.typography.titleSmall)
            SmallLabel(subtitle, maxLines = 1)
        }
        OutlinedButton(onClick = { CaptureLiveIsland.openLiveNotificationSettings(context) }) { Text(stringResource(R.string.action_go_settings)) }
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
                    Text(stringResource(R.string.engine_title), style = MaterialTheme.typography.titleMedium)
                    SmallLabel("eCapture v2.11.0 · Root")
                }
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    stringResource(if (expanded) R.string.engine_collapse else R.string.engine_expand), Modifier.requiredSize(20.dp))
            }
            if (expanded) Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val update: (CaptureConfig) -> Unit = { config = it; saved = false }
                EngineField(stringResource(R.string.engine_binary_path), config.binary, !locked, { update(config.copy(binary = it)) })
                EngineField(stringResource(R.string.engine_library_path), config.library, !locked, { update(config.copy(library = it)) })
                EngineField(stringResource(R.string.engine_ssl_version), config.sslVersion, !locked, { update(config.copy(sslVersion = it)) })
                EngineField(stringResource(R.string.engine_pid), config.pid, !locked, { update(config.copy(pid = it)) }, KeyboardType.Number)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.saveConfig(config); saved = true }, enabled = !locked) {
                        Text(stringResource(if (saved) R.string.action_saved else R.string.engine_save_config))
                    }
                    OutlinedButton(onClick = { vm.saveConfig(config); vm.inspect() }, enabled = !locked) { Text(stringResource(R.string.engine_inspect)) }
                }
                if (state.diagnostic.isNotBlank()) SelectionContainer {
                    Text(state.diagnostic,
                        Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(12.dp)).padding(12.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
                }
                if (state.logTail.isNotBlank()) {
                    HorizontalDivider(color = colors.outlineVariant)
                    Row(Modifier.fillMaxWidth().clickable { logs = !logs }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.engine_logs), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Icon(if (logs) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            stringResource(if (logs) R.string.engine_collapse_logs else R.string.engine_expand_logs), Modifier.requiredSize(20.dp))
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
