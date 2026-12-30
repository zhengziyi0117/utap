package dev.utap.ui

import android.content.ClipData
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.utap.R
import dev.utap.data.BodyTransformTool
import dev.utap.data.ReplayTaskManager
import dev.utap.data.ReplayTaskStatus
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.utap.data.BodyInspection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MaxToolInputChars = 262144

@Composable fun ToolsScreen(initial: String = "", wide: Boolean = false) {
    if (initial.isNotBlank()) {
        ToolsWorkbench(initial, wide, onBack = null)
        return
    }
    var activeTool by rememberSaveable { mutableStateOf<String?>(null) }
    var composeRequest by remember { mutableStateOf(false) }
    val back = { activeTool = null }
    BackHandler(enabled = activeTool != null, onBack = back)
    if (composeRequest) ReplayDialog(packet = null) { composeRequest = false }
    when (activeTool) {
        "codec" -> ToolsWorkbench("", wide, onBack = back)
        "ws" -> WebSocketClientTool(back)
        "tasks" -> ReplayTasksTool(back)
        "diff" -> TextDiffTool(back)
        "aes" -> AesManualTool(back)
        "hash" -> HashTool(back)
        "jwt" -> JwtTool(back)
        "time" -> TimestampTool(back)
        "regex" -> RegexTesterTool(back)
        "qr" -> QrGeneratorTool(back)
        "unicode" -> UnicodeTool(back)
        else -> ToolboxGrid(wide) { if (it == "http") composeRequest = true else activeTool = it }
    }
}

private data class ToolTile(val id: String, @get:StringRes val titleRes: Int, val icon: ImageVector)

private val toolboxGroups = listOf(
    R.string.tools_group_debug to listOf(
        ToolTile("http", R.string.tool_http, Icons.AutoMirrored.Outlined.Send),
        ToolTile("ws", R.string.tool_ws, Icons.Outlined.SyncAlt),
        ToolTile("tasks", R.string.tool_tasks, Icons.Outlined.Repeat),
    ),
    R.string.tools_group_convert to listOf(
        ToolTile("codec", R.string.tool_codec, Icons.Outlined.DataObject),
        ToolTile("diff", R.string.tool_diff, Icons.AutoMirrored.Outlined.CompareArrows),
    ),
    R.string.tools_group_crypto to listOf(
        ToolTile("aes", R.string.tool_aes, Icons.Outlined.Lock),
        ToolTile("hash", R.string.tool_hash, Icons.Outlined.Tag),
        ToolTile("jwt", R.string.tool_jwt, Icons.Outlined.Key),
    ),
    R.string.tools_group_utils to listOf(
        ToolTile("qr", R.string.tool_qr, Icons.Outlined.QrCode2),
        ToolTile("time", R.string.tool_time, Icons.Outlined.Schedule),
        ToolTile("regex", R.string.tool_regex, Icons.AutoMirrored.Outlined.ManageSearch),
        ToolTile("unicode", R.string.tool_unicode, Icons.Outlined.Translate),
    ),
)

@Composable
private fun ToolboxGrid(wide: Boolean, open: (String) -> Unit) {
    val tasks by ReplayTaskManager.shared.tasks.collectAsStateWithLifecycle()
    val running = tasks.count { it.status == ReplayTaskStatus.RUNNING }
    val colors = MaterialTheme.colorScheme
    val semantic = LocalUTapColors.current
    val tints = listOf(semantic.info to semantic.infoContainer, colors.primary to colors.primaryContainer,
        semantic.accent to semantic.accentContainer, semantic.success to semantic.successContainer)
    LazyVerticalGrid(GridCells.Fixed(if (wide) 3 else 2), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) { PageHeading(stringResource(R.string.tools_title)) }
        toolboxGroups.forEachIndexed { index, (groupRes, tiles) ->
            item(key = groupRes, span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(groupRes), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
            }
            tiles.forEach { tile ->
                item(key = tile.id) {
                    Surface(onClick = { open(tile.id) }, shape = MaterialTheme.shapes.large,
                        color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Surface(shape = CircleShape, color = tints[index].second) {
                                    Icon(tile.icon, null, Modifier.padding(9.dp).size(22.dp), tint = tints[index].first)
                                }
                                if (tile.id == "tasks" && running > 0) Badge { Text("$running") }
                            }
                            Text(stringResource(tile.titleRes), style = MaterialTheme.typography.titleSmall,
                                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun ToolsWorkbench(initial: String, wide: Boolean, onBack: (() -> Unit)?) {
    var composeRequest by remember { mutableStateOf(false) }
    var input by remember(initial) { mutableStateOf(initial) }
    var menu by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf(BodyTransformTool.JSON_FORMAT) }
    var result by remember(initial) { mutableStateOf<Result<String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme

    if (composeRequest) ReplayDialog(packet = null) { composeRequest = false }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.action_back_packet))
            }
            Text(stringResource(R.string.nav_tools), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            FilledTonalButton(onClick = { composeRequest = true }) { Text(stringResource(R.string.tool_okhttp_btn)) }
        }
        AdaptiveColumns(wide, Modifier.weight(1f).fillMaxWidth(), spacing = 12.dp, primary = {
            Surface(color = colors.surfaceContainerLow, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SmallLabel("JSON / Base64 / Gzip / Brotli / PB")
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            FilterChip(
                                selected = false, enabled = !busy, onClick = { menu = true },
                                label = { Text(stringResource(tool.labelRes()), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                trailingIcon = { Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp)) },
                            )
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                BodyTransformTool.entries.forEach { option ->
                                    DropdownMenuItem(text = { Text(stringResource(option.labelRes())) },
                                        onClick = { tool = option; menu = false },
                                        trailingIcon = { if (tool == option) Icon(Icons.Outlined.Check, stringResource(R.string.action_selected), Modifier.size(18.dp)) })
                                }
                            }
                        }
                        IconButton(onClick = {
                            scope.launch {
                                val pasted = clipboard.getClipEntry()?.clipData?.getItemAt(0)?.text
                                when {
                                    pasted.isNullOrEmpty() -> Toast.makeText(context, context.getString(R.string.tool_clipboard_empty), Toast.LENGTH_SHORT).show()
                                    pasted.length > MaxToolInputChars -> Toast.makeText(context, context.getString(R.string.tool_input_too_long, MaxToolInputChars), Toast.LENGTH_SHORT).show()
                                    else -> input = pasted.toString()
                                }
                            }
                        }, enabled = !busy) { Icon(Icons.Outlined.ContentPaste, stringResource(R.string.tool_paste_desc), Modifier.size(20.dp)) }
                        TextButton(
                            onClick = { input = ""; result = null; focus.clearFocus() },
                            enabled = !busy && (input.isNotEmpty() || result != null),
                        ) { Text(stringResource(R.string.action_clear)) }
                    }
                    val inputLabel = stringResource(when (tool) {
                        BodyTransformTool.GZIP_DECOMPRESS, BodyTransformTool.BROTLI_DECOMPRESS,
                        BodyTransformTool.PROTOBUF, BodyTransformTool.BASE64_DECODE -> R.string.tool_b64_input
                        BodyTransformTool.HEX_TO_TEXT -> R.string.tool_hex_input
                        else -> R.string.common_input
                    })
                    val editorStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono, color = colors.onSurface)
                    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
                        BasicTextField(
                            value = input, onValueChange = { input = it.take(MaxToolInputChars) },
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = inputLabel },
                            readOnly = busy, minLines = 4, maxLines = 9,
                            textStyle = editorStyle, cursorBrush = SolidColor(colors.primary),
                            decorationBox = { inner ->
                                Box(Modifier.fillMaxWidth().padding(12.dp)) {
                                    if (input.isEmpty()) Text(stringResource(R.string.tool_input_hint), style = editorStyle, color = colors.onSurfaceVariant)
                                    inner()
                                }
                            },
                        )
                    }
                    Button(onClick = {
                        focus.clearFocus()
                        val selectedTool = tool
                        val source = input
                        busy = true
                        scope.launch {
                            try {
                                result = withContext(Dispatchers.Default) { runCatching { BodyInspection.transform(selectedTool, source) } }
                            } finally {
                                busy = false
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth(), enabled = input.isNotEmpty() && !busy) {
                        Text(stringResource(if (busy) R.string.tool_converting else R.string.tool_convert))
                    }
                }
            }
        }) {
            result?.let { conversion ->
                val output = conversion.getOrElse { stringResource(R.string.tool_convert_failed, it.message.orEmpty()) }
                val resultClipLabel = stringResource(R.string.tool_result_label)
                Surface(color = colors.surfaceContainerLow, shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.common_result), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            if (conversion.isSuccess && output.isNotEmpty()) {
                                TextButton(onClick = { input = output; result = null }, enabled = !busy) { Text(stringResource(R.string.tool_use_as_input)) }
                            }
                            IconButton(onClick = {
                                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(resultClipLabel, output))) }
                            }, enabled = output.isNotEmpty()) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.tool_copy_result), Modifier.size(20.dp)) }
                        }
                        SelectionContainer {
                            Text(output.ifEmpty { stringResource(R.string.tool_empty_result) }, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                                color = if (conversion.isFailure) colors.error else colors.onSurface)
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
