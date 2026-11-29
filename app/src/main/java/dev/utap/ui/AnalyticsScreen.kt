package dev.utap.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.utap.UiState
import dev.utap.data.*
import kotlin.math.roundToInt

internal data class BreakdownRow(
    val key: String,
    val title: String,
    val filter: RequestFilter,
    val count: Int,
    val bytes: Long,
    val issues: Int = 0,
    val packageName: String? = null,
    val domainCount: Int? = null,
)

internal class PacketAnalytics(packets: List<Packet>) {
    val count = packets.size
    val bytes = packets.sumOf { it.bytes }
    val h2 = packets.count { it.protocol.startsWith("HTTP/2") }
    val h1 = packets.count { it.protocol.startsWith("HTTP/1") }
    val h2Percent = if (count == 0) 0 else (100.0 * h2 / count).roundToInt()
    val issues = packets.count(RequestFilter::hasIssue)
    val latency = packets.mapNotNull { it.durationMs }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
    val statuses = packets.mapNotNull { it.status?.div(100) }.groupingBy { it }.eachCount()

    private val order = compareByDescending<BreakdownRow> { it.bytes }.thenBy { it.key }

    val domains = packets.groupBy { RequestFilter.domain(it.host) }.map { (host, rows) ->
        BreakdownRow(
            key = host, title = rows.first().host.ifBlank { "未知目标" }, filter = RequestFilter(domains = setOf(host)),
            count = rows.size, bytes = rows.sumOf { it.bytes }, issues = rows.count(RequestFilter::hasIssue),
        )
    }.sortedWith(order)

    val apps = packets.groupBy { it.packageName.ifBlank { it.app } }.map { (app, rows) ->
        val first = rows.first()
        BreakdownRow(
            key = app, title = first.app.ifBlank { app }, filter = RequestFilter(app = app),
            count = rows.size, bytes = rows.sumOf { it.bytes }, packageName = first.packageName,
            domainCount = rows.map { RequestFilter.domain(it.host) }.distinct().size,
        )
    }.sortedWith(order)

    val kinds = packets.groupBy { RequestFilter.responseKind(it) ?: RequestFilter.requestKind(it) }
        .mapNotNull { (kind, rows) ->
            kind ?: return@mapNotNull null
            BreakdownRow(
                key = kind.name, title = kind.label, filter = RequestFilter(kinds = setOf(kind)),
                count = rows.size, bytes = rows.sumOf { it.bytes },
            )
        }.sortedWith(order)
}

@Composable
fun AnalyticsScreen(state: UiState, wide: Boolean, onApplyFilter: (RequestFilter) -> Unit) {
    val stats = remember(state.packets, state.config.targetPackage) { PacketAnalytics(state.packetsForTarget()) }
    val rate = if (state.status == CaptureState.RUNNING) state.rates.lastOrNull() ?: 0L else 0L
    var segment by rememberSaveable { mutableIntStateOf(0) }
    val heading: @Composable () -> Unit = {
        PageHeading("数据分析", "聚合流量趋势、域名排行、应用归属与协议分布；点击条目可一键跳转筛选", compact = true)
    }
    val overview: @Composable () -> Unit = {
        TrafficSummary(state.rates, rate)
        ProtocolSummary(stats, onApplyFilter)
    }
    val kpis: @Composable () -> Unit = {
        KpiGrid(stats, rate, wide) { onApplyFilter(RequestFilter(onlyIssues = true)) }
    }
    val ranking: LazyListScope.() -> Unit = {
        breakdown(stats, segment, { segment = it }, onApplyFilter)
    }
    val spacing = Arrangement.spacedBy(12.dp)
    if (!wide) {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item { heading() }
            item {
                Column(verticalArrangement = spacing) {
                    kpis()
                    overview()
                    Spacer(Modifier.height(2.dp))
                }
            }
            ranking()
        }
        return
    }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            Modifier.weight(.44f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
            verticalArrangement = spacing,
        ) {
            heading()
            kpis()
            overview()
        }
        LazyColumn(Modifier.weight(.56f).fillMaxHeight(), contentPadding = PaddingValues(bottom = 20.dp), content = ranking)
    }
}

@Composable
private fun KpiGrid(stats: PacketAnalytics, rate: Long, wide: Boolean, showIssues: () -> Unit) {
    val tiles = listOf(
        Triple("累计流量", formatBytes(stats.bytes), "当前 ${formatBytes(rate)}/s"),
        Triple("请求总数", stats.count.toString(), "${stats.domains.size} 域名 · ${stats.apps.size} 应用"),
        Triple("HTTP/2 占比", "${stats.h2Percent}%", "H2 ${stats.h2} · H1 ${stats.h1}"),
        Triple("异常 / 平均耗时", "${stats.issues} 异常", stats.latency?.let { "均值 $it ms" } ?: "暂无耗时"),
    )
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(4.dp)) {
            val columns = if (wide) 4 else 2
            // A narrow supporting pane or large system text can require panning the four-column grid.
            val minTileWidth = 110.dp * LocalDensity.current.fontScale
            val gridWidth = if (wide) maxOf(maxWidth, minTileWidth * columns) else maxWidth
            val scroll = if (gridWidth > maxWidth) Modifier.horizontalScroll(rememberScrollState()) else Modifier
            Column(scroll.width(gridWidth)) {
                tiles.chunked(columns).forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                    Row(Modifier.height(IntrinsicSize.Min)) {
                        row.forEachIndexed { column, (label, value, detail) ->
                            if (column > 0) VerticalDivider(Modifier.fillMaxHeight().padding(vertical = 10.dp), color = colors.outlineVariant)
                            val issueTile = index * columns + column == tiles.lastIndex
                            val action = if (issueTile) Modifier.clickable(onClickLabel = "查看异常请求", onClick = showIssues) else Modifier
                            Column(Modifier.weight(1f).fillMaxHeight().then(action).padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(value, style = MaterialTheme.typography.titleLarge)
                                    if (issueTile) Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp))
                                }
                                SmallLabel(detail)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrafficSummary(rates: List<Long>, rate: Long) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("实时流量", style = MaterialTheme.typography.titleMedium)
            SmallLabel("峰值 ${formatBytes(rates.maxOrNull() ?: 0L)}/s · 当前 ${formatBytes(rate)}/s")
            TrafficChart(rates)
        }
    }
}

@Composable
private fun ProtocolSummary(stats: PacketAnalytics, onApply: (RequestFilter) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val chipColors = SuggestionChipDefaults.suggestionChipColors(containerColor = colors.secondaryContainer, labelColor = colors.onSecondaryContainer)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("协议与状态", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((protocol, count) in listOf("HTTP/2" to stats.h2, "HTTP/1" to stats.h1)) {
                SuggestionChip(colors = chipColors, border = null, onClick = { onApply(RequestFilter(protocol = protocol)) }, label = { Text("$protocol · $count") })
            }
            for (status in 2..5) {
                val count = stats.statuses[status] ?: continue
                SuggestionChip(colors = chipColors, border = null, onClick = { onApply(RequestFilter(statuses = setOf(status))) }, label = { Text("${status}xx · $count") })
            }
            SuggestionChip(colors = chipColors, border = null, onClick = { onApply(RequestFilter(onlyIssues = true)) }, label = { Text("异常 · ${stats.issues}") })
        }
    }
}

private fun LazyListScope.breakdown(
    stats: PacketAnalytics, segment: Int, select: (Int) -> Unit, onApply: (RequestFilter) -> Unit,
) {
    val groups = when (segment) { 0 -> stats.domains; 1 -> stats.apps; else -> stats.kinds }
    item {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("流量排行", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("域名 (${stats.domains.size})", "应用 (${stats.apps.size})", "类型 (${stats.kinds.size})").forEachIndexed { index, label ->
                    SegmentedButton(selected = segment == index, onClick = { select(index) },
                        shape = SegmentedButtonDefaults.itemShape(index, 3), contentPadding = PaddingValues(horizontal = 4.dp)) { Text(label) }
                }
            }
            SmallLabel(if (segment == 2) "按流量降序 · 优先统计响应类型，抓包筛选匹配请求或响应" else "按流量降序 · 占当前记录总流量")
        }
    }
    if (groups.isEmpty()) item {
        EmptyState(Icons.Outlined.Analytics, if (segment == 2 && stats.count > 0) "暂无已识别类型" else "暂无统计数据",
            if (stats.count > 0) "当前记录没有可识别的正文类型" else "开始抓包后可查看流量分布")
    }
    items(groups, key = { "$segment:${it.key}" }) { row ->
        BreakdownItem(row, stats.bytes) { onApply(row.filter) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = .5.dp)
    }
}

@Composable
private fun BreakdownItem(row: BreakdownRow, total: Long, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clickable(onClickLabel = "在抓包页筛选", onClick = onClick).padding(vertical = 10.dp, horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.packageName?.let { AppAvatar(row.title, 36.dp, it) }
            Column(Modifier.weight(1f)) {
                Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                if (!row.packageName.isNullOrBlank()) SmallLabel(row.packageName)
                SmallLabel("${row.count} 条请求" + (row.domainCount?.let { " · $it 域名" } ?: ""))
            }
            if (row.issues > 0) Tag("${row.issues} 异常", TagTone.Warning)
            Text(formatBytes(row.bytes), style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
        }
        LinearProgressIndicator(
            progress = { row.bytes.toFloat() / total.coerceAtLeast(1L) }, modifier = Modifier.fillMaxWidth().height(4.dp),
            color = colors.primary, trackColor = colors.surfaceContainerHigh, gapSize = 0.dp, drawStopIndicator = {},
        )
    }
}
