@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.utap.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

private enum class FilterPage(val title: String) {
    ROOT("筛选请求"), DOMAIN("域名"), PROTOCOL("协议"), KIND("内容类型"), STATUS("状态码"), MORE("更多条件"),
}

private val protocolLabels = linkedMapOf(
    "" to "不限", "HTTP/1" to "HTTP/1.x", "HTTP/2" to "HTTP/2", "HTTP/3" to "HTTP/3 (QUIC)",
    "WSS" to "WebSocket (WSS)", "TLS" to "未识别 TLS",
)
private val kindGroups = linkedMapOf(
    "常用" to listOf(BodyKind.JSON, BodyKind.HTML, BodyKind.IMAGE, BodyKind.FORM),
    "结构化数据" to listOf(BodyKind.XML, BodyKind.NDJSON, BodyKind.PROTOBUF, BodyKind.GRPC),
    "其他" to listOf(BodyKind.TEXT, BodyKind.BINARY, BodyKind.SSE, BodyKind.MULTIPART),
)

private fun RequestFilter.clearDomains() = copy(domains = emptySet(), excluded = emptySet(), subdomains = false)

private fun RequestFilter.domainSummary() = when {
    domains.isEmpty() && excluded.isEmpty() -> ""
    domains.size == 1 && excluded.isEmpty() -> domains.first()
    domains.isEmpty() && excluded.size == 1 -> "排除 ${excluded.first()}"
    else -> "已选 ${domains.size} · 排除 ${excluded.size}"
}

private fun statusLabel(status: Int) = if (status == 0) "等待响应" else "${status}xx"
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
    if (onlyIssues) add("仅看异常" to copy(onlyIssues = false))
    if (domains.isNotEmpty() || excluded.isNotEmpty()) add(domainSummary() to clearDomains())
    if (subdomains) add("包含子域名" to copy(subdomains = false))
    if (protocol.isNotEmpty()) add((protocolLabels[protocol] ?: protocol) to copy(protocol = ""))
    if (kinds.isNotEmpty()) add(kinds.joinToString { it.label } to copy(kinds = emptySet()))
    if (statuses.isNotEmpty() || minStatusCode != null || maxStatusCode != null) {
        add("状态码 ${statusSummary()}" to copy(statuses = emptySet(), minStatusCode = null, maxStatusCode = null))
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
    if (useRegex) add("正则匹配" to copy(useRegex = false))
    if (caseSensitive) add("区分大小写" to copy(caseSensitive = false))
    if (hideUnknownTls) add("隐藏未识别 TLS" to copy(hideUnknownTls = false))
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
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回筛选请求")
                }
                Text(page.title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                if (root) {
                    TextButton(onClick = { draft = RequestFilter(query = draft.query) }) { Text("重置") }
                } else {
                    TextButton(onClick = { draft = editing; back() }) { Text("完成") }
                }
            }
            if (root) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    FilterToggle("仅看异常", draft.onlyIssues) { draft = draft.copy(onlyIssues = it) }
                    val more = remember(draft) { draft.moreFilters().joinToString(" · ") { it.first } }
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
                            Text(entry.title, style = MaterialTheme.typography.bodyLarge)
                            if (value == null) Spacer(Modifier.weight(1f)) else Text(
                                value.ifEmpty { "不限" }, Modifier.weight(1f), textAlign = TextAlign.End,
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
                ) { Text("查看 $count 条结果") }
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
                            FilterSection(heading) {
                                FilterChips(kinds, { it.label }, { it in editing.kinds }) {
                                    editing = editing.copy(kinds = editing.kinds.toggled(it))
                                }
                            }
                        }
                        FilterPage.STATUS -> {
                            FilterChips((0..5).toList(), ::statusLabel, { it in editing.statuses }) {
                                editing = editing.copy(statuses = editing.statuses.toggled(it))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BoundField("起始状态码", editing.minStatusCode) { editing = editing.copy(minStatusCode = it) }
                                BoundField("结束状态码", editing.maxStatusCode) { editing = editing.copy(maxStatusCode = it) }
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
                    Text(label, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!enabled) SmallLabel(if (inHistory) "当前会话没有 HTTP/3 记录" else "暂不支持实时抓取，仅可筛选导入记录")
                }
                RadioButton(selected = selected, enabled = enabled, onClick = null)
            }
            if (value != "TLS") HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun MoreConditions(draft: RequestFilter, onChange: (RequestFilter) -> Unit) {
    FilterSection("请求方法") {
        FilterChips(PacketReplay.methods, { it }, { it in draft.methods }) {
            onChange(draft.copy(methods = draft.methods.toggled(it)))
        }
    }
    FilterSection("耗时区间 (ms)") {
        FilterChips(listOf(null, 200, 500, 1000), { it?.let { ms -> "≥${ms}ms" } ?: "不限" },
            { draft.minDurationMs == it && draft.maxDurationMs == null }) {
            onChange(draft.copy(minDurationMs = it, maxDurationMs = null))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BoundField("最小 ms", draft.minDurationMs) { onChange(draft.copy(minDurationMs = it)) }
            BoundField("最大 ms", draft.maxDurationMs) { onChange(draft.copy(maxDurationMs = it)) }
        }
    }
    FilterSection("搜索范围") {
        FilterChips(SearchArea.entries, { it.label }, { it == draft.area }) { onChange(draft.copy(area = it)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = draft.useRegex, onClick = { onChange(draft.copy(useRegex = !draft.useRegex)) },
                label = { Text("正则匹配") })
            FilterChip(selected = draft.caseSensitive, onClick = { onChange(draft.copy(caseSensitive = !draft.caseSensitive)) },
                label = { Text("区分大小写") })
        }
    }
    FilterSection("排序") {
        ChoiceSegments(RequestOrder.entries, draft.order, { it.label }) { onChange(draft.copy(order = it)) }
    }
    FilterToggle("隐藏未识别 TLS 原始记录", draft.hideUnknownTls) {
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
    val hosts = remember(traffic, draft.domains, draft.excluded, query) {
        (traffic.keys + draft.domains + draft.excluded)
            .filter { query.isBlank() || it.contains(normalized.ifBlank { query.trim() }, ignoreCase = true) }
            .sortedWith(compareByDescending<String> { traffic[it]?.count ?: 0 }.thenBy { it })
    }
    val hasRules = draft.domains.isNotEmpty() || draft.excluded.isNotEmpty()
    PickerSearchField(query, { query = it }, "搜索或输入域名") {
        if (canAdd) {
            TextButton(onClick = {
                onChange(draft.copy(
                    domains = draft.domains + normalized, excluded = draft.excluded - normalized,
                    subdomains = draft.subdomains || wildcard,
                ))
                query = ""
            }) { Text("添加") }
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FilterChip(selected = draft.subdomains, onClick = { onChange(draft.copy(subdomains = !draft.subdomains)) },
            label = { Text("包含子域名") })
        if (hasRules) {
            SmallLabel("已选 ${draft.domains.size} · 排除 ${draft.excluded.size}", Modifier.weight(1f))
            TextButton(onClick = { onChange(draft.clearDomains()) }) { Text("清空") }
        }
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
        items(hosts, key = { it }) { host ->
            val included = host in draft.domains
            val excluded = host in draft.excluded
            val stats = traffic[host]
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
                        Text(host, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        SmallLabel("${stats?.count ?: 0} 条 · ${formatBytes(stats?.bytes ?: 0L)}${if (excluded) " · 已排除" else ""}")
                    }
                }
                IconToggleButton(checked = excluded, onCheckedChange = { checked ->
                    onChange(draft.copy(
                        excluded = if (checked) draft.excluded + host else draft.excluded - host,
                        domains = draft.domains - host,
                    ))
                }) {
                    Icon(Icons.Outlined.Block, if (excluded) "取消排除 $host" else "排除 $host", Modifier.size(20.dp),
                        tint = if (excluded) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (hosts.isEmpty()) item {
            SmallLabel(if (query.isBlank()) "暂无捕获域名" else "没有匹配的域名", Modifier.padding(vertical = 16.dp))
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
private fun <T> FilterChips(choices: List<T>, label: (T) -> String, selected: (T) -> Boolean, choose: (T) -> Unit) {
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
internal fun <T> ChoiceSegments(choices: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit) {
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
