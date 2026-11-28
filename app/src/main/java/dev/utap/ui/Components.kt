package dev.utap.ui

import android.content.ClipData
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.core.graphics.drawable.toBitmap
import dev.utap.CaptureViewModel
import dev.utap.UiState
import dev.utap.data.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

@Composable fun SmallLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable fun methodColor(method: String): Color = when (method.uppercase()) {
    "GET" -> Blue
    "POST" -> Green
    "PUT", "PATCH" -> Amber
    "DELETE" -> MaterialTheme.colorScheme.error
    else -> Purple
}

@Composable fun statusColor(status: Int?): Color = when {
    status == null -> MaterialTheme.colorScheme.onSurfaceVariant
    status < 300 -> Green
    status < 400 -> Blue
    status < 500 -> Amber
    else -> MaterialTheme.colorScheme.error
}

@Composable fun AppAvatar(app: String, size: Dp = 40.dp, packageName: String = "") {
    val context = LocalContext.current
    val actualIcon = remember(packageName) {
        if (packageName.isBlank()) null else runCatching { context.packageManager.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap() }.getOrNull()
    }
    if (actualIcon != null) {
        Image(actualIcon, null, Modifier.size(size))
        return
    }
    val tint = when (app) { "Chrome" -> Blue; "GitHub" -> Color(0xFF48546A); "微信" -> Green; "哔哩哔哩" -> Color(0xFFBB6287); else -> Color(0xFF8470AE) }
    val icon = when (app) { "Chrome" -> Icons.Outlined.Language; "GitHub" -> Icons.Outlined.Code; "微信" -> Icons.Outlined.ChatBubbleOutline; "哔哩哔哩" -> Icons.Outlined.SmartDisplay; "Google" -> Icons.Outlined.Search; else -> Icons.Outlined.Android }
    Box(Modifier.size(size).background(tint.copy(alpha = .09f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * .53f), tint = tint)
    }
}

@Composable fun Tag(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    Text(text, Modifier.background(color.copy(alpha = .11f), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1)
}

@Composable fun StatusDot(active: Boolean) {
    val transition = rememberInfiniteTransition(label = "capture")
    val opacity by transition.animateFloat(.35f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "pulse")
    Box(Modifier.size(7.dp).alpha(if (active) opacity else 1f).background(if (active) Green else MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
}

@Composable fun Metric(label: String, value: String, modifier: Modifier = Modifier, unit: String = "") {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SmallLabel(label)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium)
            if (unit.isNotBlank()) Text(unit, Modifier.padding(bottom = 3.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable fun TrafficChart(rates: List<Long>, modifier: Modifier = Modifier, height: Dp = 132.dp, compact: Boolean = false) {
    val primary = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ceiling = maxOf(rates.maxOrNull() ?: 0, 1024L).toFloat() * 1.25f
    val progress by animateFloatAsState(1f, tween(450), label = "chart")
    Column(modifier) {
        if (!compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            SmallLabel("${formatBytes(ceiling.toLong())}/s")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(6.dp).background(primary, CircleShape)); SmallLabel("捕获流量")
            }
        }
        Canvas(Modifier.fillMaxWidth().height(height).padding(top = 12.dp, bottom = 8.dp)) {
            for (i in 0..3) {
                val y = size.height * i / 3
                drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 7f)))
            }
            if (rates.size < 2) return@Canvas
            val points = rates.mapIndexed { i, n -> Offset(size.width * i / (rates.size - 1), size.height - (n / ceiling * size.height * progress)) }
            val path = Path().apply {
                moveTo(points[0].x, points[0].y)
                for (i in 1 until points.size) {
                    val prev = points[i - 1]; val p = points[i]; val mid = (prev.x + p.x) / 2
                    cubicTo(mid, prev.y, mid, p.y, p.x, p.y)
                }
            }
            val fill = Path().apply { addPath(path); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
            drawPath(fill, Brush.verticalGradient(listOf(primary.copy(alpha = .16f), primary.copy(alpha = .005f))))
            drawPath(path, primary, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (!compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SmallLabel("−40 秒"); SmallLabel("−30 秒"); SmallLabel("−20 秒"); SmallLabel("−10 秒"); SmallLabel("现在")
        }
    }
}

@Composable fun PacketRow(packet: Packet, wide: Boolean, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val kind = remember(packet.id, packet.responseHeaders, packet.requestHeaders, packet.responseBodyBase64) {
        RequestFilter.responseKind(packet) ?: RequestFilter.requestKind(packet)
    }
    val hasIssue = packet.truncated || packet.decodingNote.isNotBlank()
    Surface(onClick = onClick, color = if (selected) colors.primaryContainer.copy(alpha = .5f) else colors.surface) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = if (wide) 20.dp else 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppAvatar(packet.app, size = 34.dp, packageName = packet.packageName)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tag(packet.method, methodColor(packet.method))
                    Text(
                        packet.host,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hasIssue) Icon(Icons.Outlined.WarningAmber, "存在截断或解码提示", Modifier.size(14.dp), tint = Amber)
                }
                Text(
                    packet.path.substringBefore('?') + if (packet.path.contains('?')) " ?…" else "",
                    fontFamily = Mono,
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallLabel(if (wide) "${packet.app} · ${packet.protocol} · ${timeOf(packet.timestamp)}" else "${packet.app} · ${timeOf(packet.timestamp)}")
                    if (kind != null) Tag(kind.label, colors.onSurfaceVariant)
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (packet.status != null) Tag(packet.status.toString(), statusColor(packet.status))
                else Tag(packet.direction, colors.onSurfaceVariant)
                SmallLabel(buildString {
                    append(formatBytes(packet.bytes))
                    packet.durationMs?.let { append(" · ${it}ms") }
                })
            }
            if (wide) Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = colors.outline)
        }
    }
}

@Composable fun WebInspectorDialog(state: UiState, vm: CaptureViewModel, onClose: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf("") }
    fun copy(label: String, value: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, value)))
            copied = label
        }
    }
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onClose) {
        Surface(shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Computer, null, tint = colors.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("电脑大屏协同", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "关闭") }
                }
                SmallLabel("在电脑浏览器实时大屏查看、筛选 JSON、复制 cURL 与下载 HAR 1.2，支持局域网 Wi-Fi 或 USB ADB 转发。")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (state.webInspectorRunning) "服务运行中 · 端口 ${state.webInspectorPort}" else "服务未启动", style = MaterialTheme.typography.titleMedium)
                        SmallLabel(if (state.webInspectorRunning) "已启用 6 位口令保护" else "开启后仅在本地网络监听")
                    }
                    Switch(checked = state.webInspectorRunning, onCheckedChange = { vm.toggleWebInspector() })
                }
                if (state.webInspectorRunning) {
                    val port = state.webInspectorPort
                    val token = state.webInspectorToken
                    val primaryHost = state.webInspectorHosts.firstOrNull()
                    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallLabel("本次访问口令")
                            Text(token, style = MaterialTheme.typography.headlineMedium.copy(fontFamily = Mono, letterSpacing = 4.sp), color = colors.primary)
                            if (primaryHost != null) {
                                val lanUrl = "http://$primaryHost:$port/?token=$token"
                                HorizontalDivider(color = colors.outlineVariant)
                                SmallLabel("同 Wi-Fi 浏览器直连")
                                Text(lanUrl, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
                                OutlinedButton(onClick = { copy("局域网链接", lanUrl) }, modifier = Modifier.fillMaxWidth()) {
                                    Icon(if (copied == "局域网链接") Icons.Outlined.Check else Icons.Outlined.ContentCopy, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (copied == "局域网链接") "已复制局域网链接" else "复制局域网链接")
                                }
                            }
                            HorizontalDivider(color = colors.outlineVariant)
                            val adbCmd = "adb forward tcp:$port tcp:$port"
                            val localUrl = "http://127.0.0.1:$port/?token=$token"
                            SmallLabel("USB 线连电脑（ADB 转发）")
                            Text("$adbCmd\n$localUrl", style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
                            OutlinedButton(onClick = { copy("ADB 命令", "$adbCmd && open '$localUrl'") }, modifier = Modifier.fillMaxWidth()) {
                                Icon(if (copied == "ADB 命令") Icons.Outlined.Check else Icons.Outlined.Terminal, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (copied == "ADB 命令") "已复制 ADB 打开命令" else "复制 ADB 转发命令")
                            }
                        }
                    }
                }
            }
        }
    }
}

fun timeOf(timestamp: Long): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestamp))

@Composable fun EmptyState(icon: ImageVector, title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.surfaceContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable fun PageHeading(title: String, description: String, compact: Boolean = false, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(bottom = if (compact) 16.dp else 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = if (compact) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action()
    }
}
