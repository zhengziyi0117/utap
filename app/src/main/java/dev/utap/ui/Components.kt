package dev.utap.ui

import android.content.ClipData
import android.graphics.Canvas as BitmapCanvas
import android.graphics.drawable.Drawable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.graphics.createBitmap
import dev.utap.CaptureViewModel
import dev.utap.UiState
import dev.utap.data.*
import kotlinx.coroutines.delay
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

@Composable internal fun ActionMenuItem(
    label: String, icon: ImageVector, dismiss: () -> Unit, enabled: Boolean = true, onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) }, leadingIcon = { Icon(icon, null, Modifier.size(20.dp)) }, enabled = enabled,
        onClick = { dismiss(); onClick() },
    )
}

@Composable fun PacketRow(packet: Packet, wide: Boolean, selected: Boolean, onClick: () -> Unit) {
    PacketRow(packet, wide, selected, onClick, onReplay = null)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable fun PacketRow(
    packet: Packet, wide: Boolean, selected: Boolean, onClick: () -> Unit,
    onReplay: (() -> Unit)? = null, onCopyUrl: (() -> Unit)? = null, onCopyCurl: (() -> Unit)? = null,
    onOnlyDomain: (() -> Unit)? = null, onExcludeDomain: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val haptic = LocalHapticFeedback.current
    var menuExpanded by remember(packet.id) { mutableStateOf(false) }
    val hasRequestActions = onReplay != null || onCopyUrl != null || onCopyCurl != null
    val hasDomainActions = onOnlyDomain != null || onExcludeDomain != null
    Box {
        Row(
            Modifier.fillMaxWidth()
                .background(if (selected) colors.secondaryContainer.copy(alpha = .45f) else Color.Transparent)
                .combinedClickable(
                    onClick = onClick,
                    onLongClickLabel = "请求快捷操作",
                    hapticFeedbackEnabled = false,
                    onLongClick = if (hasRequestActions || hasDomainActions) ({
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuExpanded = true
                    }) else null,
                )
                .padding(start = 16.dp, end = if (wide) 20.dp else 16.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppAvatar(packet.app, size = 36.dp, packageName = packet.packageName)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(packet.host, Modifier.weight(1f, fill = false), style = typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (RequestFilter.hasIssue(packet)) {
                        Icon(Icons.Outlined.WarningAmber, "请求异常", Modifier.size(16.dp), tint = LocalUTapColors.current.warning)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(packet.method, style = typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
                    Text(packet.path.substringBefore('?') + if ('?' in packet.path) "?…" else "",
                        style = typography.bodySmall.copy(fontFamily = Mono), color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Column(Modifier.widthIn(max = if (wide) 152.dp else 128.dp),
                horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                packet.status?.let { Tag(it.toString(), statusColor(it)) } ?: Tag(packet.direction)
                SmallLabel(buildString {
                    append(formatBytes(packet.bytes))
                    append(" · ")
                    append(packet.durationMs?.let { "${it}ms" } ?: timeOf(packet.timestamp))
                }, maxLines = 1)
            }
        }
        if (hasRequestActions || hasDomainActions) {
            val dismiss = { menuExpanded = false }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = dismiss) {
                onReplay?.let { ActionMenuItem("编辑重发", Icons.Outlined.Replay, dismiss, onClick = it) }
                onCopyUrl?.let { ActionMenuItem("复制 URL", Icons.Outlined.Link, dismiss, onClick = it) }
                onCopyCurl?.let { ActionMenuItem("复制 cURL", Icons.Outlined.Terminal, dismiss, onClick = it) }
                if (hasRequestActions && hasDomainActions) HorizontalDivider()
                onOnlyDomain?.let { ActionMenuItem("只看此域名", Icons.Outlined.FilterAlt, dismiss, onClick = it) }
                onExcludeDomain?.let { ActionMenuItem("排除此域名", Icons.Outlined.Block, dismiss, onClick = it) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun WebInspectorDialog(state: UiState, vm: CaptureViewModel, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(state.webInspectorToken) { mutableStateOf("") }
    LaunchedEffect(copied) {
        if (copied.isNotEmpty()) {
            delay(1800)
            copied = ""
        }
    }
    fun copy(label: String, value: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, value)))
            copied = label
        }
    }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("电脑大屏协同", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Switch(checked = state.webInspectorRunning, onCheckedChange = { vm.toggleWebInspector() },
                    modifier = Modifier.semantics { contentDescription = "电脑大屏协同" })
            }
            if (state.webInspectorRunning) {
                val port = state.webInspectorPort
                val token = state.webInspectorToken
                Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SmallLabel("访问口令")
                            SelectionContainer {
                                Text(token, Modifier.horizontalScroll(rememberScrollState()), maxLines = 1,
                                    style = MaterialTheme.typography.headlineMedium.copy(fontFamily = Mono, letterSpacing = 3.sp))
                            }
                        }
                        val usbAddressLabel = "USB 浏览器地址"
                        Surface(
                            onClick = { copy(usbAddressLabel, "http://127.0.0.1:$port/?token=$token") },
                            modifier = Modifier.semantics { contentDescription = "复制 USB 浏览器地址，端口 $port" },
                            color = colors.secondaryContainer, shape = CircleShape,
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(if (copied == usbAddressLabel) Icons.Outlined.Check else Icons.Outlined.Link, null, Modifier.size(16.dp))
                                Text(":$port", style = MaterialTheme.typography.labelLarge.copy(fontFamily = Mono))
                            }
                        }
                    }
                }
                Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
                    Column {
                        state.webInspectorHosts.firstOrNull()?.let { host ->
                            val lanUrl = "http://$host:$port/?token=$token"
                            InspectorCopyRow("局域网直连", lanUrl, copied == "局域网直连") { copy("局域网直连", lanUrl) }
                            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant.copy(alpha = 0.5f))
                        }
                        val command = "adb forward tcp:$port tcp:$port"
                        InspectorCopyRow("USB ADB 转发", command, copied == "USB ADB 转发") { copy("USB ADB 转发", command) }
                    }
                }
            } else {
                Text("局域网或 USB 连接电脑浏览器查看流量、搜索与导出 HAR",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                FilledTonalButton(onClick = { vm.toggleWebInspector() }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("开启协同")
                }
            }
        }
    }
}

@Composable private fun InspectorCopyRow(title: String, value: String, copied: Boolean, onCopy: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onCopy) {
            Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                if (copied) "已复制$title" else "复制$title", Modifier.size(20.dp))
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
