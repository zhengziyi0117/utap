package dev.utap.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.utap.R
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
            key = host, title = rows.first().host.ifBlank { AppI18n.unknownHost() }, filter = RequestFilter(domains = setOf(host)),
            count = rows.size, bytes = rows.sumOf { it.bytes }, issues = rows.count(RequestFilter::hasIssue),
        )
    }.sortedWith(order)

    val apps = packets.groupBy { it.packageName.ifBlank { it.app } }.map { (app, rows) ->
        val first = rows.first()
        BreakdownRow(
            key = app, title = first.app.ifBlank { app }, filter = RequestFilter(app = app),
            count = rows.size, bytes = rows.sumOf { it.bytes }, packageName = first.packageName,
            issues = rows.count(RequestFilter::hasIssue), domainCount = rows.map { RequestFilter.domain(it.host) }.distinct().size,
        )
    }.sortedWith(order)

    val kinds = packets.groupBy { RequestFilter.responseKind(it) ?: RequestFilter.requestKind(it) }
        .mapNotNull { (kind, rows) ->
            kind ?: return@mapNotNull null
            BreakdownRow(
                key = kind.name, title = kind.label, filter = RequestFilter(kinds = setOf(kind)),
                count = rows.size, bytes = rows.sumOf { it.bytes }, issues = rows.count(RequestFilter::hasIssue),
            )
        }.sortedWith(order)
}

@Composable
fun AnalyticsScreen(state: UiState, wide: Boolean, onApplyFilter: (RequestFilter) -> Unit) {
    val stats = remember(state.packets, state.config.targetPackage, state.targetUid) { PacketAnalytics(state.packetsForTarget()) }
    var segment by rememberSaveable { mutableIntStateOf(0) }
    val overview: @Composable () -> Unit = {
        PageHeading(stringResource(R.string.analytics_title), compact = true)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KpiCard(stringResource(R.string.analytics_total_traffic), formatBytes(stats.bytes),
                stringResource(R.string.analytics_req_count, stats.count), Modifier.weight(1f).fillMaxHeight())
            val detail = when {
                stats.issues > 0 -> stringResource(R.string.analytics_issues_view, stats.issues)
                stats.latency != null -> stringResource(R.string.analytics_avg_latency, stats.latency)
                stats.count == 0 -> stringResource(R.string.analytics_no_requests)
                state.status == CaptureState.RUNNING -> stringResource(R.string.analytics_healthy)
                else -> stringResource(R.string.analytics_no_issues)
            }
            val viewIssuesLabel = stringResource(R.string.analytics_view_issues)
            val issueAction = if (stats.issues > 0) Modifier.clickable(onClickLabel = viewIssuesLabel) {
                onApplyFilter(RequestFilter(onlyIssues = true))
            } else Modifier
            KpiCard(stringResource(R.string.analytics_h2_share), "${stats.h2Percent}%", detail, Modifier.weight(1f).fillMaxHeight(), issueAction)
        }
        TrafficSummary(state.rates)
    }
    val ranking: LazyListScope.() -> Unit = {
        breakdown(stats, segment, { segment = it }, onApplyFilter)
    }
    val spacing = Arrangement.spacedBy(16.dp)
    if (wide) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
                verticalArrangement = spacing) { overview() }
            LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(bottom = 20.dp), content = ranking)
        }
    } else {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item { Column(Modifier.padding(bottom = 16.dp), verticalArrangement = spacing) { overview() } }
            ranking()
        }
    }
}

@Composable private fun KpiCard(label: String, value: String, detail: String, modifier: Modifier, action: Modifier = Modifier) {
    Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.then(action).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SmallLabel(label)
            Text(value, style = MaterialTheme.typography.headlineSmall)
            SmallLabel(detail)
        }
    }
}

@Composable private fun TrafficSummary(rates: List<Long>) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.analytics_live_rate), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                SmallLabel(stringResource(R.string.analytics_peak, formatBytes(rates.maxOrNull() ?: 0L)))
            }
            TrafficChart(rates, height = 104.dp)
        }
    }
}

private fun LazyListScope.breakdown(
    stats: PacketAnalytics, segment: Int, select: (Int) -> Unit, onApply: (RequestFilter) -> Unit,
) {
    val groups = when (segment) { 0 -> stats.domains; 1 -> stats.apps; else -> stats.kinds }
    item {
        val labels = listOf(
            stringResource(R.string.analytics_tab_domain),
            stringResource(R.string.analytics_tab_app),
            stringResource(R.string.analytics_tab_kind),
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            labels.forEachIndexed { index, label ->
                SegmentedButton(selected = segment == index, onClick = { select(index) },
                    shape = SegmentedButtonDefaults.itemShape(index, 3), contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(label, maxLines = 1)
                }
            }
        }
    }
    if (groups.isEmpty()) item {
        EmptyState(
            Icons.Outlined.Analytics,
            stringResource(if (stats.count > 0) R.string.analytics_empty_kind_title else R.string.analytics_empty_title),
            stringResource(if (stats.count > 0) R.string.analytics_empty_kind_desc else R.string.analytics_empty_desc),
        )
    }
    items(groups, key = { "$segment:${it.key}" }) { row ->
        BreakdownItem(row, stats.bytes, isDomain = segment == 0) { onApply(row.filter) }
    }
}

@Composable private fun BreakdownItem(row: BreakdownRow, total: Long, isDomain: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val displayTitle = if (isDomain) displayHost(row.title) else row.title
    val summary = if (row.issues > 0) stringResource(R.string.analytics_row_summary, row.count, row.issues)
    else pluralStringResource(R.plurals.common_items_count, row.count, row.count)
    Column(
        Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.analytics_filter_in_capture), onClick = onClick).padding(vertical = 12.dp, horizontal = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.packageName?.let { AppAvatar(displayTitle, 34.dp, it) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(displayTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                SmallLabel(summary, maxLines = 1)
            }
            Text(formatBytes(row.bytes), maxLines = 1, style = MaterialTheme.typography.labelLarge)
        }
        LinearProgressIndicator(
            progress = { row.bytes.toFloat() / total.coerceAtLeast(1L) }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
            color = colors.primary, trackColor = colors.surfaceContainerHigh, gapSize = 0.dp, drawStopIndicator = {},
        )
    }
}
