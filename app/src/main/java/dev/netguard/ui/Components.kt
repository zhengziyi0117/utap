package dev.netguard.ui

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.netguard.UiState
import dev.netguard.data.*
import java.text.SimpleDateFormat
import java.util.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap

@Composable fun SmallLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable fun AppAvatar(app: String, size: Dp = 40.dp, packageName: String = "") {
    val context = LocalContext.current
    val actualIcon = remember(packageName) {
        if(packageName.isBlank()) null else runCatching { context.packageManager.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap() }.getOrNull()
    }
    if(actualIcon != null) {
        Image(actualIcon, null, Modifier.size(size))
        return
    }
    val tint = when(app) { "Chrome" -> Blue; "GitHub" -> Color(0xFF48546A); "微信" -> Green; "哔哩哔哩" -> Color(0xFFBB6287); else -> Color(0xFF8470AE) }
    val icon = when(app) { "Chrome" -> Icons.Outlined.Language; "GitHub" -> Icons.Outlined.Code; "微信" -> Icons.Outlined.ChatBubbleOutline; "哔哩哔哩" -> Icons.Outlined.SmartDisplay; "Google" -> Icons.Outlined.Search; else -> Icons.Outlined.Android }
    Box(Modifier.size(size).background(tint.copy(alpha = .09f), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * .53f), tint = tint)
    }
}

@Composable fun Tag(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    Text(text, Modifier.background(color.copy(alpha = .09f), RoundedCornerShape(5.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
        color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1)
}

@Composable fun StatusDot(active: Boolean) {
    val transition = rememberInfiniteTransition(label = "capture")
    val opacity by transition.animateFloat(.35f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "pulse")
    Box(Modifier.size(7.dp).alpha(if(active) opacity else 1f).background(if(active) Green else MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
}

@Composable fun Metric(label: String, value: String, modifier: Modifier = Modifier, unit: String = "") {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SmallLabel(label)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium)
            if(unit.isNotBlank()) Text(unit, Modifier.padding(bottom = 3.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable fun TrafficChart(rates: List<Long>, modifier: Modifier = Modifier, height: Dp = 132.dp, compact: Boolean = false) {
    val primary = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ceiling = maxOf(rates.maxOrNull() ?: 0, 1024L).toFloat() * 1.25f
    val progress by animateFloatAsState(1f, tween(450), label = "chart")
    Column(modifier) {
        if(!compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            SmallLabel("${formatBytes(ceiling.toLong())}/s")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(6.dp).background(primary, CircleShape)); SmallLabel("捕获流量")
            }
        }
        Canvas(Modifier.fillMaxWidth().height(height).padding(top = 12.dp, bottom = 8.dp)) {
            for(i in 0..3) {
                val y = size.height * i / 3
                drawLine(grid, Offset(0f,y), Offset(size.width,y), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f,7f)))
            }
            if(rates.size < 2) return@Canvas
            val points = rates.mapIndexed { i, n -> Offset(size.width * i / (rates.size - 1), size.height - (n / ceiling * size.height * progress)) }
            val path = Path().apply {
                moveTo(points[0].x, points[0].y)
                for(i in 1 until points.size) {
                    val prev = points[i-1]; val p = points[i]; val mid = (prev.x + p.x)/2
                    cubicTo(mid,prev.y,mid,p.y,p.x,p.y)
                }
            }
            val fill = Path().apply { addPath(path); lineTo(size.width,size.height); lineTo(0f,size.height); close() }
            drawPath(fill, Brush.verticalGradient(listOf(primary.copy(alpha = .16f), primary.copy(alpha = .005f))))
            drawPath(path, primary, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if(!compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SmallLabel("−40 秒"); SmallLabel("−30 秒"); SmallLabel("−20 秒"); SmallLabel("−10 秒"); SmallLabel("现在")
        }
    }
}

@Composable fun PacketRow(packet: Packet, wide: Boolean, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, color = if(selected) colors.primaryContainer.copy(alpha = .5f) else colors.surface) {
        Row(Modifier.fillMaxWidth().padding(horizontal = if(wide) 24.dp else 16.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            AppAvatar(packet.app, packageName = packet.packageName)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(packet.host, style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if(wide) Tag(packet.protocol)
                }
                Text(packet.path.substringBefore('?') + if(packet.path.contains('?')) " ?…" else "", fontFamily = Mono, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if(!wide) SmallLabel("${packet.app} · ${packet.method} · ${timeOf(packet.timestamp)}")
            }
            if(wide) {
                Column(Modifier.width(84.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(packet.app, style = MaterialTheme.typography.bodyMedium)
                    SmallLabel(timeOf(packet.timestamp))
                }
                Text(packet.method, Modifier.width(44.dp), fontFamily = Mono, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if(packet.status != null) Tag(packet.status.toString(), if(packet.status < 400) Green else colors.error)
                else Tag(packet.direction, colors.onSurfaceVariant)
                SmallLabel(formatBytes(packet.bytes))
            }
            if(wide) Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = colors.outline)
        }
    }
}

fun timeOf(timestamp: Long): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestamp))

@Composable fun EmptyState(icon: ImageVector, title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(64.dp).background(MaterialTheme.colorScheme.surfaceContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable fun PageHeading(title: String, description: String, compact: Boolean = false, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(bottom = if(compact) 20.dp else 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = if(compact) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action()
    }
}
