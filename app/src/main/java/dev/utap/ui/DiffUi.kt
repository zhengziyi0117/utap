@file:OptIn(ExperimentalMaterial3Api::class)

package dev.utap.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.utap.data.DiffOp
import dev.utap.data.DiffResult
import dev.utap.data.Packet
import dev.utap.data.PacketComparison
import dev.utap.data.TextDiff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val VisibleLineLimit = 800
private val sectionTitles = listOf("概览", "请求头", "响应头", "请求体", "响应体")

@Composable
fun DiffLinesView(
    result: DiffResult,
    onlyChanges: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val semantic = LocalUTapColors.current
    val lines = remember(result, onlyChanges) {
        if (onlyChanges) result.lines.filter { it.op != DiffOp.EQUAL } else result.lines
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("+${result.stats.added}", color = semantic.success, style = MaterialTheme.typography.labelLarge)
            Text("-${result.stats.removed}", color = colors.error, style = MaterialTheme.typography.labelLarge)
            SmallLabel("${result.stats.unchanged} 行相同")
            if (result.truncated) Tag("对比已截断", TagTone.Warning)
        }
        Surface(Modifier.fillMaxWidth(), color = colors.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
            if (lines.isEmpty()) {
                Text(if (result.truncated) "已对比部分未发现差异" else "两份内容完全一致",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                    val digits = maxOf(lines.lastOrNull { it.leftLine != null }?.leftLine ?: 0,
                        lines.lastOrNull { it.rightLine != null }?.rightLine ?: 0).toString().length
                    for (line in lines.take(VisibleLineLimit)) {
                        val (marker, background, foreground) = when (line.op) {
                            DiffOp.INSERT -> Triple('+', semantic.successContainer.copy(alpha = 0.55f), semantic.success)
                            DiffOp.DELETE -> Triple('-', colors.errorContainer.copy(alpha = 0.55f), colors.onErrorContainer)
                            DiffOp.EQUAL -> Triple(' ', Color.Transparent, colors.onSurfaceVariant)
                        }
                        val left = line.leftLine?.toString().orEmpty().padStart(digits)
                        val right = line.rightLine?.toString().orEmpty().padStart(digits)
                        Text("$left  $right  $marker ${line.text}",
                            Modifier.background(background).padding(horizontal = 8.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.bodySmall, fontFamily = Mono,
                            color = foreground, softWrap = false)
                    }
                }
            }
        }
        if (lines.size > VisibleLineLimit) SmallLabel("仅显示前 ${VisibleLineLimit} 行，共 ${lines.size} 行")
    }
}

@Composable
fun PacketDiffDialog(
    left: Packet,
    right: Packet,
    onClose: () -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        var onlyChanges by rememberSaveable { mutableStateOf(false) }
        var selected by rememberSaveable { mutableIntStateOf(0) }
        val comparison by key(left, right) {
            produceState<PacketComparison?>(null) {
                value = withContext(Dispatchers.Default) { TextDiff.comparePackets(left, right) }
            }
        }
        val sections = comparison?.let {
            listOf(it.summaryDiff, it.requestHeadersDiff, it.responseHeadersDiff, it.requestBodyDiff, it.responseBodyDiff)
        }
        Scaffold(Modifier.fillMaxSize(), topBar = {
            TopAppBar(title = { Text("请求对比 (Diff)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClose) { Icon(Icons.Outlined.Close, "关闭") } },
                actions = {
                    FilterChip(onlyChanges, { onlyChanges = !onlyChanges }, { Text("仅看差异") },
                        modifier = Modifier.padding(end = 8.dp))
                })
        }) { insets ->
            Column(Modifier.padding(insets).fillMaxSize()) {
                PrimaryScrollableTabRow(selectedTabIndex = selected, edgePadding = 8.dp) {
                    sectionTitles.forEachIndexed { index, title ->
                        val stats = sections?.get(index)?.stats
                        val changes = (stats?.added ?: 0) + (stats?.removed ?: 0)
                        Tab(selected == index, { selected = index }, text = {
                            Text(if (changes > 0) "$title · $changes" else title, maxLines = 1)
                        })
                    }
                }
                key(selected) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Card {
                            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                PacketSummary("#A", left, Modifier.weight(1f))
                                PacketSummary("#B", right, Modifier.weight(1f))
                            }
                        }
                        if (sections == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else DiffLinesView(sections[selected], onlyChanges)
                    }
                }
            }
        }
    }
}

@Composable
private fun PacketSummary(label: String, packet: Packet, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("$label  ${packet.method}  ${packet.status ?: "—"}", style = MaterialTheme.typography.titleSmall)
        Text(packet.host, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        SmallLabel(packet.path, maxLines = 2)
        SmallLabel(packet.durationMs?.let { "$it ms" } ?: "耗时未知")
        if (packet.truncated) Tag("采集已截断", TagTone.Warning)
    }
}
