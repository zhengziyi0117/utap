@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.utap.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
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

private data class DomainTraffic(val count: Int, val bytes: Long)

@Composable
fun DomainPicker(packets: List<Packet>, filter: RequestFilter, onApply: (RequestFilter) -> Unit, onClose: () -> Unit) {
    var draft by remember { mutableStateOf(filter) }
    var query by remember { mutableStateOf("") }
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
    FilterSheet(
        title = "域名筛选", onClose = onClose,
        onReset = if (hasRules || draft.subdomains) ({
            draft = draft.copy(domains = emptySet(), excluded = emptySet(), subdomains = false)
        }) else null,
        onApply = { onApply(draft); onClose() },
    ) {
        PickerSearchField(query, { query = it }, "搜索或输入域名") {
            if (canAdd) {
                TextButton(onClick = {
                    draft = draft.copy(
                        domains = draft.domains + normalized, excluded = draft.excluded - normalized,
                        subdomains = draft.subdomains || wildcard,
                    )
                    query = ""
                }) { Text("添加") }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FilterChip(selected = draft.subdomains, onClick = { draft = draft.copy(subdomains = !draft.subdomains) },
                label = { Text("包含子域名") })
            if (hasRules) SmallLabel("已选 ${draft.domains.size} · 排除 ${draft.excluded.size}")
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(hosts, key = { it }) { host ->
                val included = host in draft.domains
                val excluded = host in draft.excluded
                val stats = traffic[host]
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).toggleable(value = included, role = Role.Checkbox) { checked ->
                            draft = draft.copy(
                                domains = if (checked) draft.domains + host else draft.domains - host,
                                excluded = draft.excluded - host,
                            )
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
                        draft = draft.copy(
                            excluded = if (checked) draft.excluded + host else draft.excluded - host,
                            domains = draft.domains - host,
                        )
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
}

@Composable
fun AdvancedFilters(filter: RequestFilter, onApply: (RequestFilter) -> Unit, onClose: () -> Unit) {
    var draft by remember { mutableStateOf(filter) }
    val colors = MaterialTheme.colorScheme
    FilterSheet(
        title = "筛选与排序", onClose = onClose,
        onReset = {
            draft = RequestFilter(query = draft.query, app = draft.app, domains = draft.domains,
                excluded = draft.excluded, subdomains = draft.subdomains)
        },
        onApply = { onApply(draft); onClose() },
    ) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FilterSection("排序") {
                ChoiceSegments(RequestOrder.entries, draft.order, { it.label }) { draft = draft.copy(order = it) }
            }
            Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
                Row(
                    Modifier.fillMaxWidth().toggleable(draft.onlyIssues, role = Role.Switch) {
                        draft = draft.copy(onlyIssues = it)
                    }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("仅看异常", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(checked = draft.onlyIssues, onCheckedChange = null)
                }
            }
            Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
                Row(
                    Modifier.fillMaxWidth().toggleable(draft.hideUnknownTls, role = Role.Switch) {
                        draft = draft.copy(hideUnknownTls = it)
                    }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("隐藏未识别 TLS 原始记录", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(checked = draft.hideUnknownTls, onCheckedChange = null)
                }
            }
            FilterSection("协议") {
                FilterChips(listOf("", "HTTP/1", "HTTP/2", "WSS", "TLS"), { it.ifEmpty { "全部" } }, { it == draft.protocol }) {
                    draft = draft.copy(protocol = it)
                }
            }
            FilterSection("状态码") {
                FilterChips((0..5).toList(), { if (it == 0) "等待响应" else "${it}xx" }, { it in draft.statuses }) {
                    draft = draft.copy(statuses = draft.statuses.toggled(it))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BoundField("起始状态码", draft.minStatusCode) { draft = draft.copy(minStatusCode = it) }
                    BoundField("结束状态码", draft.maxStatusCode) { draft = draft.copy(maxStatusCode = it) }
                }
            }
            FilterSection("耗时区间 (ms)") {
                FilterChips(listOf(null, 200, 500, 1000), { it?.let { ms -> "≥${ms}ms" } ?: "不限" },
                    { draft.minDurationMs == it && draft.maxDurationMs == null }) {
                    draft = draft.copy(minDurationMs = it, maxDurationMs = null)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BoundField("最小 ms", draft.minDurationMs) { draft = draft.copy(minDurationMs = it) }
                    BoundField("最大 ms", draft.maxDurationMs) { draft = draft.copy(maxDurationMs = it) }
                }
            }
            FilterSection("请求方法") {
                FilterChips(PacketReplay.methods, { it }, { it in draft.methods }) {
                    draft = draft.copy(methods = draft.methods.toggled(it))
                }
            }
            FilterSection("内容类型") {
                FilterChips(BodyKind.entries, { it.label }, { it in draft.kinds }) {
                    draft = draft.copy(kinds = draft.kinds.toggled(it))
                }
            }
            FilterSection("搜索范围") {
                FilterChips(SearchArea.entries, { it.label }, { it == draft.area }) { draft = draft.copy(area = it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = draft.useRegex, onClick = { draft = draft.copy(useRegex = !draft.useRegex) },
                        label = { Text("正则匹配") })
                    FilterChip(selected = draft.caseSensitive, onClick = { draft = draft.copy(caseSensitive = !draft.caseSensitive) },
                        label = { Text("区分大小写") })
                }
            }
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
private fun FilterSheet(
    title: String,
    onClose: () -> Unit,
    onReset: (() -> Unit)?,
    onApply: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                if (onReset != null) TextButton(onClick = onReset) { Text("重置") }
            }
            Spacer(Modifier.height(8.dp))
            content()
            HorizontalDivider(color = colors.outlineVariant)
            Button(onClick = onApply, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) { Text("应用筛选") }
        }
    }
}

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
            FilterChip(selected = selected(choice), onClick = { choose(choice) }, label = { Text(label(choice)) })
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
