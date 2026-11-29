package dev.utap.ui

import android.content.ClipData
import android.graphics.Canvas as BitmapCanvas
import android.graphics.drawable.Drawable
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.core.graphics.createBitmap
import dev.utap.CaptureViewModel
import dev.utap.UiState
import dev.utap.data.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.roundToInt

@Composable internal fun AdaptiveColumns(
    wide: Boolean,
    modifier: Modifier = Modifier,
    spacing: Dp = 12.dp,
    primary: @Composable ColumnScope.() -> Unit,
    supporting: @Composable ColumnScope.() -> Unit,
) {
    val arrangement = Arrangement.spacedBy(spacing)
    if (wide) {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            val pane = Modifier.weight(1f).fillMaxHeight()
            Column(pane.verticalScroll(rememberScrollState()), verticalArrangement = arrangement, content = primary)
            Column(pane.verticalScroll(rememberScrollState()), verticalArrangement = arrangement, content = supporting)
        }
    } else {
        Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = arrangement) {
            primary()
            supporting()
        }
    }
}

@Composable fun SmallLabel(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

enum class TagTone { Neutral, Primary, Success, Warning, Info, Accent, Error }

fun methodColor(method: String): TagTone = when (method.uppercase()) {
    "GET" -> TagTone.Info
    "POST" -> TagTone.Success
    "PUT", "PATCH" -> TagTone.Warning
    "DELETE" -> TagTone.Error
    else -> TagTone.Accent
}

fun statusColor(status: Int?): TagTone = when (status?.div(100)) {
    2 -> TagTone.Success
    1, 3 -> TagTone.Info
    4 -> TagTone.Warning
    5 -> TagTone.Error
    else -> TagTone.Neutral
}

internal fun drawableToSquareBitmap(drawable: Drawable, sizePx: Int = 96): ImageBitmap {
    val bitmap = createBitmap(sizePx, sizePx)
    val iw = drawable.intrinsicWidth
    val ih = drawable.intrinsicHeight
    val originalBounds = drawable.copyBounds()
    try {
        if (iw > 0 && ih > 0 && iw != ih) {
            val scale = sizePx.toDouble() / maxOf(iw, ih)
            val width = (iw * scale).roundToInt().coerceIn(1, sizePx)
            val height = (ih * scale).roundToInt().coerceIn(1, sizePx)
            val left = (sizePx - width) / 2
            val top = (sizePx - height) / 2
            drawable.setBounds(left, top, left + width, top + height)
        } else {
            drawable.setBounds(0, 0, sizePx, sizePx)
        }
        drawable.draw(BitmapCanvas(bitmap))
    } finally {
        drawable.bounds = originalBounds
    }
    return bitmap.asImageBitmap()
}

@Composable fun AppAvatar(app: String, size: Dp = 40.dp, packageName: String = "") {
    val context = LocalContext.current
    val actualIcon = remember(context, packageName) {
        if (packageName.isBlank()) null else runCatching {
            drawableToSquareBitmap(context.packageManager.getApplicationIcon(packageName))
        }.getOrNull()
    }
    val frame = Modifier.requiredSize(size).clip(RoundedCornerShape(size * .24f))
    if (actualIcon != null) {
        Image(actualIcon, null, frame, contentScale = ContentScale.Fit)
        return
    }
    val colors = MaterialTheme.colorScheme
    Box(frame.background(colors.secondaryContainer), contentAlignment = Alignment.Center) {
        Text(app.trim().firstOrNull()?.uppercase() ?: "?", style = MaterialTheme.typography.titleSmall,
            color = colors.onSecondaryContainer, maxLines = 1)
    }
}

@Composable fun Tag(text: String, tone: TagTone = TagTone.Neutral) {
    val colors = MaterialTheme.colorScheme
    val semantic = LocalUTapColors.current
    val (ink, background) = when (tone) {
        TagTone.Neutral -> colors.onSurfaceVariant to colors.surfaceContainerHigh
        TagTone.Primary -> colors.onPrimaryContainer to colors.primaryContainer
        TagTone.Success -> semantic.success to semantic.successContainer
        TagTone.Warning -> semantic.warning to semantic.warningContainer
        TagTone.Info -> semantic.info to semantic.infoContainer
        TagTone.Accent -> semantic.accent to semantic.accentContainer
        TagTone.Error -> colors.onErrorContainer to colors.errorContainer
    }
    Text(text, Modifier.background(background, MaterialTheme.shapes.extraSmall).padding(horizontal = 6.dp, vertical = 2.dp),
        color = ink, style = MaterialTheme.typography.labelSmall, maxLines = 1)
}

@Composable fun StatusDot(active: Boolean) {
    val opacity = if (active) {
        val transition = rememberInfiniteTransition(label = "capture")
        transition.animateFloat(.5f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "pulse").value
    } else 1f
    Box(Modifier.size(7.dp).alpha(opacity).background(if (active) LocalUTapColors.current.success else MaterialTheme.colorScheme.outline, CircleShape))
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

@Composable fun TrafficChart(rates: List<Long>, modifier: Modifier = Modifier, height: Dp = 112.dp, compact: Boolean = false) {
    val primary = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ceiling = maxOf(rates.maxOrNull() ?: 0, 1024L).toFloat() * 1.25f
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(height).padding(top = 12.dp, bottom = 8.dp)) {
            for (i in 0..3) {
                val y = size.height * i / 3
                drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 7f)))
            }
            if (rates.size < 2) return@Canvas
            val points = rates.mapIndexed { i, n -> Offset(size.width * i / (rates.size - 1), size.height - (n / ceiling * size.height)) }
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
            SmallLabel("-40s")
            SmallLabel("-20s")
            SmallLabel("现在")
        }
    }
}

@Composable fun PacketRow(packet: Packet, wide: Boolean, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val hasIssue = RequestFilter.hasIssue(packet)
    Surface(onClick = onClick, color = if (selected) colors.secondaryContainer.copy(alpha = .45f) else colors.surface) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = if (wide) 20.dp else 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppAvatar(packet.app, size = 36.dp, packageName = packet.packageName)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tag(packet.method, methodColor(packet.method))
                    Text(
                        packet.host,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hasIssue) Icon(Icons.Outlined.WarningAmber, "请求异常", Modifier.requiredSize(15.dp), tint = LocalUTapColors.current.warning)
                }
                Text(
                    packet.path.substringBefore('?') + if (packet.path.contains('?')) " ?…" else "",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(Modifier.widthIn(max = if (wide) 152.dp else 128.dp),
                horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (packet.status != null) Tag(packet.status.toString(), statusColor(packet.status))
                else Tag(packet.direction)
                SmallLabel(buildString {
                    append(formatBytes(packet.bytes))
                    packet.durationMs?.let { append(" · ${it}ms") } ?: append(" · ${timeOf(packet.timestamp)}")
                }, maxLines = 1)
            }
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
        Surface(color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth()) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Computer, null, Modifier.requiredSize(22.dp), tint = colors.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("电脑大屏协同", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "关闭", Modifier.requiredSize(22.dp)) }
                }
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
                    HorizontalDivider(color = colors.outlineVariant)
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallLabel("本次访问口令")
                        Text(token, style = MaterialTheme.typography.headlineMedium.copy(fontFamily = Mono, letterSpacing = 4.sp), color = colors.primary)
                        if (primaryHost != null) {
                            val lanUrl = "http://$primaryHost:$port/?token=$token"
                            HorizontalDivider(color = colors.outlineVariant)
                            SmallLabel("同 Wi-Fi 浏览器直连")
                            Text(lanUrl, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
                            OutlinedButton(onClick = { copy("局域网链接", lanUrl) }, modifier = Modifier.fillMaxWidth()) {
                                Icon(if (copied == "局域网链接") Icons.Outlined.Check else Icons.Outlined.ContentCopy, null, Modifier.requiredSize(16.dp))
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
                            Icon(if (copied == "ADB 命令") Icons.Outlined.Check else Icons.Outlined.Terminal, null, Modifier.requiredSize(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (copied == "ADB 命令") "已复制 ADB 打开命令" else "复制 ADB 转发命令")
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
            Icon(icon, null, Modifier.requiredSize(24.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable fun PageHeading(title: String, description: String = "", compact: Boolean = false, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = if (compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium)
            if (description.isNotBlank()) SmallLabel(description)
        }
        action()
    }
}
