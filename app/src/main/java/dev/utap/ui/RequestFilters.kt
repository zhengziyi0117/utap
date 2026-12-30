@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.utap.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.utap.R
import dev.utap.data.*

val RequestFilterSaver = listSaver<RequestFilter, Any>(
    save = { filter ->
        listOf(
            filter.query, filter.area.name, filter.domains.joinToString("\n"), filter.excluded.joinToString("\n"),
            filter.subdomains, filter.kinds.joinToString(",") { it.name }, filter.methods.joinToString(","),
            filter.statuses.joinToString(","), filter.protocol, filter.onlyIssues, filter.order.name, filter.app,
            filter.useRegex, filter.caseSensitive, filter.minDurationMs ?: -1, filter.maxDurationMs ?: -1,
            filter.minStatusCode ?: -1, filter.maxStatusCode ?: -1, filter.hideUnknownTls,
        )
    },
    restore = { values ->
        fun strings(index: Int, delimiter: String) =
            (values[index] as String).split(delimiter).filter { it.isNotBlank() }.toSet()
        fun bound(index: Int) = (values.getOrNull(index) as? Int)?.takeIf { it >= 0 }
        RequestFilter(
            query = values[0] as String, area = SearchArea.valueOf(values[1] as String),
            domains = strings(2, "\n"), excluded = strings(3, "\n"), subdomains = values[4] as Boolean,
            kinds = strings(5, ",").map(BodyKind::valueOf).toSet(), methods = strings(6, ","),
            statuses = strings(7, ",").map(String::toInt).toSet(), protocol = values[8] as String,
            onlyIssues = values[9] as Boolean, order = RequestOrder.valueOf(values[10] as String),
            app = values.getOrNull(11) as? String ?: "",
            useRegex = values.getOrNull(12) as? Boolean ?: false,
            caseSensitive = values.getOrNull(13) as? Boolean ?: false,
            minDurationMs = bound(14), maxDurationMs = bound(15),
            minStatusCode = bound(16), maxStatusCode = bound(17),
            hideUnknownTls = values.getOrNull(18) as? Boolean ?: false,
        )
    },
)

private enum class FilterPage(@get:StringRes val title: Int) {
    ROOT(R.string.filter_ui_requests), DOMAIN(R.string.capture_filter_domain), PROTOCOL(R.string.filter_protocol),
    KIND(R.string.filter_kind), STATUS(R.string.filter_status), MORE(R.string.filter_ui_more),
}

private val protocolLabels = linkedMapOf(
    "" to "", "HTTP/1" to "HTTP/1.x", "HTTP/2" to "HTTP/2", "HTTP/3" to "HTTP/3 (QUIC)",
    "WSS" to "WebSocket (WSS)", "TLS" to "TLS",
)
private val kindGroups = linkedMapOf(
    R.string.filter_ui_common to listOf(BodyKind.JSON, BodyKind.HTML, BodyKind.IMAGE, BodyKind.FORM),
    R.string.filter_ui_structured to listOf(BodyKind.XML, BodyKind.NDJSON, BodyKind.PROTOBUF, BodyKind.GRPC),
    R.string.filter_ui_other to listOf(BodyKind.TEXT, BodyKind.BINARY, BodyKind.SSE, BodyKind.MULTIPART),
)

private fun RequestFilter.clearDomains() = copy(domains = emptySet(), excluded = emptySet(), subdomains = false)

private fun hostLabel(host: String) = if (AppI18n.isUnknownHost(host)) AppI18n.unknownHost() else host

private fun RequestFilter.domainSummary() = when {
    domains.isEmpty() && excluded.isEmpty() -> ""
    domains.size == 1 && excluded.isEmpty() -> hostLabel(domains.first())
    domains.isEmpty() && excluded.size == 1 -> {
        val host = hostLabel(excluded.first())
        AppI18n.pick("Exclude $host", "排除 $host", "排除 $host", "$host を除外")
    }
    else -> AppI18n.pick(
        "${domains.size} selected · ${excluded.size} excluded", "已选 ${domains.size} · 排除 ${excluded.size}",
        "已選 ${domains.size} · 排除 ${excluded.size}", "選択 ${domains.size} · 除外 ${excluded.size}",
    )
}

private fun statusLabel(status: Int) = if (status == 0) AppI18n.pick("Pending", "等待响应", "等待回應", "応答待ち") else "${status}xx"
private fun bounds(min: Int?, max: Int?) = when {
    min != null && max != null -> "$min–$max"
    min != null -> "≥$min"
    max != null -> "≤$max"
    else -> ""
}

private fun RequestFilter.statusSummary() =
    (statuses.map(::statusLabel) + bounds(minStatusCode, maxStatusCode)).filter(String::isNotEmpty).joinToString(" · ")

internal fun RequestFilter.activeFilters(): List<Pair<String, RequestFilter>> = buildList {
    if (app.isNotBlank()) add(app to copy(app = ""))
    if (onlyIssues) add(AppI18n.pick("Issues only", "仅看异常", "僅看異常", "異常のみ表示") to copy(onlyIssues = false))
    if (domains.isNotEmpty() || excluded.isNotEmpty()) add(domainSummary() to clearDomains())
    if (subdomains) add(AppI18n.pick("Include subdomains", "包含子域名", "包含子網域", "サブドメインを含める") to copy(subdomains = false))
    if (protocol.isNotEmpty()) add((protocolLabels[protocol] ?: protocol) to copy(protocol = ""))
    if (kinds.isNotEmpty()) add(kinds.joinToString { it.label } to copy(kinds = emptySet()))
    if (statuses.isNotEmpty() || minStatusCode != null || maxStatusCode != null) {
        val label = AppI18n.pick("Status code", "状态码", "狀態碼", "ステータスコード")
        add("$label ${statusSummary()}" to copy(statuses = emptySet(), minStatusCode = null, maxStatusCode = null))
    }
    addAll(moreFilters())
}

private fun RequestFilter.moreFilters(): List<Pair<String, RequestFilter>> = buildList {
    if (minDurationMs != null || maxDurationMs != null) {
        add("${bounds(minDurationMs, maxDurationMs)} ms" to copy(minDurationMs = null, maxDurationMs = null))
    }
    if (methods.isNotEmpty()) add(methods.joinToString() to copy(methods = emptySet()))
    if (order != RequestOrder.NEWEST) add(order.label to copy(order = RequestOrder.NEWEST))
    if (area != SearchArea.URL) add(area.label to copy(area = SearchArea.URL))
    if (useRegex) add(AppI18n.pick("Regex match", "正则匹配", "正規表示式符合", "正規表現一致") to copy(useRegex = false))
    if (caseSensitive) add(AppI18n.pick("Case sensitive", "区分大小写", "區分大小寫", "大文字/小文字を区別") to copy(caseSensitive = false))
    if (hideUnknownTls) add(AppI18n.pick("Hide raw TLS", "隐藏原始 TLS", "隱藏原始 TLS", "生 TLS を隠す") to copy(hideUnknownTls = false))
}

@Composable
fun AdvancedFilters(
    filter: RequestFilter,
    packets: List<Packet>,
    inHistory: Boolean,
    onApply: (RequestFilter) -> Unit,
    onClose: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(FilterPage.ROOT) }
    var draft by rememberSaveable(stateSaver = RequestFilterSaver) { mutableStateOf(filter) }
    var editing by rememberSaveable(stateSaver = RequestFilterSaver) { mutableStateOf(filter) }
    val root = page == FilterPage.ROOT
    val back = { page = FilterPage.ROOT }
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceContainerLowest,
    ) {
        BackHandler(enabled = !root, onBack = back)
        Column(Modifier.fillMaxWidth().height(464.dp).padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!root) IconButton(onClick = back) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.filter_ui_back))
                }
                Text(stringResource(page.title), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                if (root) {
                    TextButton(onClick = { draft = RequestFilter(query = draft.query) }) { Text(stringResource(R.string.action_reset)) }
                } else {
                    TextButton(onClick = { draft = editing; back() }) { Text(stringResource(R.string.action_done)) }
                }
            }
            if (root) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    FilterToggle(stringResource(R.string.filter_only_issues), draft.onlyIssues) { draft = draft.copy(onlyIssues = it) }
                    val more = remember(draft, LocalConfiguration.current) { draft.moreFilters().joinToString(" · ") { it.first } }
                    FilterPage.entries.forEach { entry ->
                        val value = when (entry) {
                            FilterPage.DOMAIN -> draft.domainSummary()
                            FilterPage.PROTOCOL -> draft.protocol
                            FilterPage.KIND -> draft.kinds.joinToString { it.label }
                            FilterPage.STATUS -> draft.statusSummary()
                            FilterPage.MORE -> more.takeIf { it.isNotEmpty() }
                            FilterPage.ROOT -> return@forEach
                        }
                        HorizontalDivider(color = colors.outlineVariant)
                        Row(
                            Modifier.fillMaxWidth().clickable { editing = draft; page = entry }.heightIn(min = 54.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(entry.title), style = MaterialTheme.typography.bodyLarge)
                            if (value == null) Spacer(Modifier.weight(1f)) else Text(
                                if (value.isEmpty()) stringResource(R.string.filter_unlimited) else value, Modifier.weight(1f), textAlign = TextAlign.End,
                                color = if (value.isEmpty()) colors.onSurfaceVariant else colors.primary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
                        }
                    }
                }
                val count = remember(packets, draft) { packets.count(draft::matches) }
                Button(
                    onClick = { onApply(draft); onClose() },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.medium,
                ) { Text(stringResource(R.string.filter_ui_results, count)) }
            } else if (page == FilterPage.DOMAIN) {
                DomainPicker(packets, editing) { editing = it }
            } else key(page) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    when (page) {
                        FilterPage.PROTOCOL -> {
                            val hasHttp3 = remember(packets, inHistory) { RequestFilter.http3Available(packets, inHistory) }
                            ProtocolChoices(editing.protocol, hasHttp3, inHistory) {
                                editing = editing.copy(protocol = it, hideUnknownTls = it != "TLS" && editing.hideUnknownTls)
                            }
                        }
                        FilterPage.KIND -> kindGroups.forEach { (heading, kinds) ->
                            FilterSection(stringResource(heading)) {
                                FilterChips(kinds, { it.displayLabel() }, { it in editing.kinds }) {
                                    editing = editing.copy(kinds = editing.kinds.toggled(it))
                                }
                            }
                        }
                        FilterPage.STATUS -> {
                            FilterChips((0..5).toList(), { if (it == 0) stringResource(R.string.filter_waiting_response) else statusLabel(it) }, { it in editing.statuses }) {
                                editing = editing.copy(statuses = editing.statuses.toggled(it))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BoundField(stringResource(R.string.filter_min_status), editing.minStatusCode) { editing = editing.copy(minStatusCode = it) }
                                BoundField(stringResource(R.string.filter_max_status), editing.maxStatusCode) { editing = editing.copy(maxStatusCode = it) }
                            }
                        }
                        FilterPage.MORE -> MoreConditions(editing) { editing = it }
                        else -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).heightIn(min = 54.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun ProtocolChoices(protocol: String, hasHttp3: Boolean, inHistory: Boolean, onSelect: (String) -> Unit) {
    Column(Modifier.selectableGroup()) {
        protocolLabels.forEach { (value, label) ->
            val enabled = value != "HTTP/3" || hasHttp3
            val selected = protocol == value
            Row(
                Modifier.fillMaxWidth().selectable(selected, enabled, Role.RadioButton) { onSelect(value) }
                    .heightIn(min = 56.dp).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    val title = when (value) {
                        "" -> stringResource(R.string.filter_unlimited)
                        "TLS" -> stringResource(R.string.filter_ui_unknown_tls)
                        else -> label
                    }
                    Text(title, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!enabled) SmallLabel(stringResource(if (inHistory) R.string.filter_ui_http3_absent else R.string.filter_ui_http3_import))
                }
                RadioButton(selected = selected, enabled = enabled, onClick = null)
            }
            if (value != "TLS") HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun MoreConditions(draft: RequestFilter, onChange: (RequestFilter) -> Unit) {
    FilterSection(stringResource(R.string.filter_method)) {
        FilterChips(PacketReplay.methods, { it }, { it in draft.methods }) {
            onChange(draft.copy(methods = draft.methods.toggled(it)))
        }
    }
    FilterSection(stringResource(R.string.filter_latency)) {
        FilterChips(listOf(null, 200, 500, 1000), { it?.let { ms -> "≥${ms}ms" } ?: stringResource(R.string.filter_unlimited) },
            { draft.minDurationMs == it && draft.maxDurationMs == null }) {
            onChange(draft.copy(minDurationMs = it, maxDurationMs = null))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BoundField(stringResource(R.string.filter_min_ms), draft.minDurationMs) { onChange(draft.copy(minDurationMs = it)) }
            BoundField(stringResource(R.string.filter_max_ms), draft.maxDurationMs) { onChange(draft.copy(maxDurationMs = it)) }
        }
    }
    FilterSection(stringResource(R.string.filter_search_area)) {
        FilterChips(SearchArea.entries, { stringResource(it.labelRes()) }, { it == draft.area }) { onChange(draft.copy(area = it)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = draft.useRegex, onClick = { onChange(draft.copy(useRegex = !draft.useRegex)) },
                label = { Text(stringResource(R.string.filter_regex_match)) })
            FilterChip(selected = draft.caseSensitive, onClick = { onChange(draft.copy(caseSensitive = !draft.caseSensitive)) },
                label = { Text(stringResource(R.string.common_case_sensitive)) })
        }
    }
    FilterSection(stringResource(R.string.filter_order)) {
        ChoiceSegments(RequestOrder.entries, draft.order, { stringResource(it.labelRes()) }) { onChange(draft.copy(order = it)) }
    }
    FilterToggle(stringResource(R.string.filter_hide_raw_tls), draft.hideUnknownTls) {
        onChange(draft.copy(hideUnknownTls = it, protocol = if (it && draft.protocol == "TLS") "" else draft.protocol))
    }
}

private data class DomainTraffic(val count: Int, val bytes: Long)

@Composable
private fun ColumnScope.DomainPicker(packets: List<Packet>, draft: RequestFilter, onChange: (RequestFilter) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val traffic = remember(packets) {
        packets.groupingBy { RequestFilter.domain(it.host) }.fold(DomainTraffic(0, 0L)) { total, packet ->
            DomainTraffic(total.count + 1, total.bytes + packet.bytes)
        }
    }
    val wildcard = query.trim().startsWith("*.")
    val normalized = RequestFilter.domain(query.trim().removePrefix("*."))
    val canAdd = normalized.isNotBlank() && normalized.none(Char::isWhitespace) &&
        ('.' in normalized || ':' in normalized || normalized == "localhost") &&
        (normalized !in traffic && normalized !in draft.domains || wildcard && (!draft.subdomains || normalized !in draft.domains))
    val hosts = remember(traffic, draft.domains, draft.excluded, query, LocalConfiguration.current) {
        (traffic.keys + draft.domains + draft.excluded)
            .filter { query.isBlank() || it.contains(normalized.ifBlank { query.trim() }, ignoreCase = true) ||
                AppI18n.isUnknownHost(it) && AppI18n.unknownHost().contains(query.trim(), ignoreCase = true) }
            .sortedWith(compareByDescending<String> { traffic[it]?.count ?: 0 }.thenBy { it })
    }
    val hasRules = draft.domains.isNotEmpty() || draft.excluded.isNotEmpty()
    PickerSearchField(query, { query = it }, stringResource(R.string.filter_domain_search)) {
        if (canAdd) {
            TextButton(onClick = {
                onChange(draft.copy(
                    domains = draft.domains + normalized, excluded = draft.excluded - normalized,
                    subdomains = draft.subdomains || wildcard,
                ))
                query = ""
            }) { Text(stringResource(R.string.action_add)) }
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FilterChip(selected = draft.subdomains, onClick = { onChange(draft.copy(subdomains = !draft.subdomains)) },
            label = { Text(stringResource(R.string.filter_include_subdomains)) })
        if (hasRules) {
            SmallLabel(stringResource(R.string.filter_domain_counts, draft.domains.size, draft.excluded.size), Modifier.weight(1f))
            TextButton(onClick = { onChange(draft.clearDomains()) }) { Text(stringResource(R.string.action_clear)) }
        }
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
        items(hosts, key = { it }) { host ->
            val included = host in draft.domains
            val excluded = host in draft.excluded
            val stats = traffic[host]
            val shownHost = displayHost(host)
            val meta = stringResource(R.string.capture_summary_count, stats?.count ?: 0, formatBytes(stats?.bytes ?: 0L))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).toggleable(value = included, role = Role.Checkbox) { checked ->
                        onChange(draft.copy(
                            domains = if (checked) draft.domains + host else draft.domains - host,
                            excluded = draft.excluded - host,
                        ))
                    }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = included, onCheckedChange = null)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(shownHost, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        SmallLabel(if (excluded) "$meta · ${stringResource(R.string.filter_excluded)}" else meta)
                    }
                }
                IconToggleButton(checked = excluded, onCheckedChange = { checked ->
                    onChange(draft.copy(
                        excluded = if (checked) draft.excluded + host else draft.excluded - host,
                        domains = draft.domains - host,
                    ))
                }) {
                    Icon(Icons.Outlined.Block, stringResource(if (excluded) R.string.filter_unexclude else R.string.filter_exclude, shownHost), Modifier.size(20.dp),
                        tint = if (excluded) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (hosts.isEmpty()) item {
            SmallLabel(stringResource(if (query.isBlank()) R.string.filter_no_domains else R.string.filter_no_match_domains), Modifier.padding(vertical = 16.dp))
        }
    }
}

@Composable
private fun RowScope.BoundField(label: String, value: Int?, onChange: (Int?) -> Unit) {
    OutlinedTextField(
        value = value?.toString().orEmpty(),
        onValueChange = { text ->
            if (text.isEmpty()) onChange(null)
            else text.toIntOrNull()?.takeIf { it >= 0 }?.let(onChange)
        },
        modifier = Modifier.weight(1f), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

private fun <T> Set<T>.toggled(value: T) = if (value in this) this - value else this + value

@Composable
private fun FilterSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        content()
    }
}

@Composable
private fun <T> FilterChips(choices: List<T>, label: @Composable (T) -> String, selected: (T) -> Boolean, choose: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { choice ->
            val checked = selected(choice)
            FilterChip(
                selected = checked, onClick = { choose(choice) }, label = { Text(label(choice)) },
                leadingIcon = if (checked) ({ Icon(Icons.Outlined.Check, null, Modifier.size(16.dp)) }) else null,
            )
        }
    }
}

@Composable
internal fun <T> ChoiceSegments(choices: List<T>, selected: T, label: @Composable (T) -> String, choose: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        choices.forEachIndexed { index, choice ->
            SegmentedButton(
                selected = selected == choice, onClick = { choose(choice) },
                shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                label = { Text(label(choice), style = MaterialTheme.typography.labelMedium) },
            )
        }
    }
}
