@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.utap.ui

import android.content.ClipData
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.utap.R
import dev.utap.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private data class ReplayRun(val index: Int, val url: String, val result: ReplayResult)
private enum class ReplayViewMode { PREVIEW, TEXT, HEX }

@Composable
fun ReplayDialog(packet: Packet? = null, onClose: () -> Unit) {
    key(packet?.id) {
        // A capture can continue updating while its request is being edited.
        val original = remember { packet }
        val initial by produceState<ReplayRequest?>(if (original == null) PacketReplay.blank() else null) {
            if (original != null) value = withContext(Dispatchers.Default) { PacketReplay.fromPacket(original) }
        }
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                val draft = initial
                if (draft == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else {
                    ReplayContent(original, draft, onClose)
                }
            }
        }
    }
}

@Composable
private fun ReplayContent(packet: Packet?, initial: ReplayRequest, onClose: () -> Unit) {
    var request by remember { mutableStateOf(initial) }
    var options by remember { mutableStateOf(ReplayOptions()) }
    // Each body editor retains its draft and its corresponding Content-Encoding.
    val originalByteEncoding = remember {
        if (initial.bodyMode == ReplayBodyMode.TEXT) BodyPreview.header(packet?.requestHeaders.orEmpty(), "content-encoding") else ""
    }
    var otherEncoding by remember { mutableStateOf(originalByteEncoding) }
    var tab by remember { mutableIntStateOf(0) }
    var source by remember { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val history = remember { mutableStateListOf<ReplayRun>() }
    var selectedRunIndex by remember { mutableIntStateOf(-1) }
    val selectedRun = history.getOrNull(selectedRunIndex)
    val result = selectedRun?.result
    var copyError by remember(request) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    var clipboardCurl by remember { mutableStateOf<String?>(null) }
    var importText by remember { mutableStateOf<String?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var schedule by remember { mutableStateOf(false) }
    if (packet == null) {
        val window = androidx.compose.ui.platform.LocalWindowInfo.current
        LaunchedEffect(Unit) {
            snapshotFlow { window.isWindowFocused }.first { it }
            val text = clipboard.getClipEntry()?.clipData?.getItemAt(0)?.text?.toString()
            clipboardCurl = text?.takeIf(CurlParser::looksLikeCurl)
        }
    }
    val focus = LocalFocusManager.current
    val snackbar = remember { SnackbarHostState() }
    val colors = MaterialTheme.colorScheme
    val target = remember(request.url) {
        request.url.trim().takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }?.toHttpUrlOrNull()
    }
    val headerCount = remember(request.headersText) { PacketReplay.parseHeaders(request.headersText).size }
    val missingName = remember(request.headersText) {
        request.headersText.lineSequence().any { it.startsWith(": ") && it.substringAfter(':').isNotBlank() }
    }
    val notice = when {
        copyError.isNotEmpty() -> copyError
        packet != null && AppI18n.isUnknownHost(packet.host) && target == null -> stringResource(R.string.replay_missing_host)
        packet?.truncated == true -> stringResource(R.string.replay_truncated_warn)
        else -> null
    }

    fun importCurl(command: String) {
        CurlParser.parse(command).onSuccess {
            request = it
            otherEncoding = ""
            copyError = ""
            source = false
            tab = 0
            importText = null
            importError = null
            clipboardCurl = null
            scope.launch { snackbar.showSnackbar(context.getString(R.string.replay_curl_imported)) }
        }.onFailure {
            importText = command
            importError = it.message ?: context.getString(R.string.replay_curl_failed)
        }
    }

    importText?.let { command ->
        val close = { importText = null; importError = null }
        AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.replay_import_curl)) },
            text = {
                OutlinedTextField(command, { importText = it; importError = null }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.replay_curl_cmd)) }, minLines = 3, maxLines = 8, isError = importError != null,
                    supportingText = { importError?.let { Text(it) } })
            },
            confirmButton = { TextButton(enabled = command.isNotBlank(), onClick = { importCurl(command) }) { Text(stringResource(R.string.action_import)) } },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } })
    }
    if (schedule && target != null && !missingName) {
        RepeatDialog(onClose = { schedule = false }) { config ->
            ReplayTaskManager.shared.startTask(title = "${request.method} ${target.host}${target.encodedPath}",
                request = request, options = options, config = config)
            schedule = false
            scope.launch { snackbar.showSnackbar(context.getString(R.string.replay_task_created)) }
        }
    }

    fun selectMode(mode: ReplayBodyMode) {
        if (mode == request.bodyMode) return
        val encoding = BodyPreview.header(request.headersText, "content-encoding")
        val nextHeaders = request.headersText.lineSequence()
            .filterNot { it.trimStart().startsWith("content-encoding:", true) }
            .toMutableList()
        if (otherEncoding.isNotEmpty()) nextHeaders += "Content-Encoding: $otherEncoding"
        otherEncoding = encoding
        request = request.copy(bodyMode = mode, headersText = nextHeaders.joinToString("\n").trimEnd())
    }

    fun send() {
        val url = target ?: return
        if (sending || missingName) return
        val draft = request
        val settings = options
        focus.clearFocus()
        sending = true
        val sentUrl = url.toString()
        tab = 3
        scope.launch {
            try {
                val res = PacketReplay.execute(draft, settings)
                history.add(ReplayRun(history.size + 1, sentUrl, res))
                selectedRunIndex = history.lastIndex
            } finally {
                sending = false
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(), containerColor = colors.surface,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (packet == null) R.string.replay_new_title else R.string.replay_edit_title), style = MaterialTheme.typography.titleMedium) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, stringResource(R.string.action_close)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surface),
                actions = {
                    Box {
                        IconButton(onClick = { overflow = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.replay_more_actions)) }
                        DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.packet_copy_curl)) }, enabled = target != null && !missingName,
                                leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                                onClick = {
                                    overflow = false
                                    val draft = request
                                    scope.launch {
                                        val exported = withContext(Dispatchers.Default) { runCatching { PacketReplay.toCurl(draft) } }
                                        exported.onSuccess {
                                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("cURL", it)))
                                            snackbar.showSnackbar(context.getString(R.string.action_copied_label, "cURL"))
                                        }.onFailure { copyError = it.message ?: context.getString(R.string.replay_curl_export_failed) }
                                    }
                                },
                            )
                            DropdownMenuItem(text = { Text(stringResource(R.string.replay_import_curl)) },
                                onClick = { overflow = false; importText = "" })
                            DropdownMenuItem(text = { Text(stringResource(R.string.replay_schedule)) }, enabled = target != null && !missingName,
                                onClick = { overflow = false; schedule = true })
                            if (packet != null) DropdownMenuItem(
                                text = { Text(stringResource(R.string.replay_restore)) }, leadingIcon = { Icon(Icons.Outlined.Restore, null) },
                                onClick = {
                                    overflow = false
                                    focus.clearFocus()
                                    request = initial
                                    options = ReplayOptions()
                                    otherEncoding = originalByteEncoding
                                    copyError = ""
                                    source = false
                                    tab = 0
                                },
                            )
                        }
                    }
                    Button(
                        onClick = ::send, enabled = !sending && target != null && !missingName,
                        modifier = Modifier.padding(end = 12.dp),
                    ) {
                        if (sending) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Text(stringResource(R.string.replay_send))
                    }
                },
            )
        },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
            RequestBar(request.method, request.url, { request = request.copy(method = it) }, { request = request.copy(url = it) })
            clipboardCurl?.let { command ->
                Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(12.dp),
                    color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.replay_clipboard_curl), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { importCurl(command) }) { Text(stringResource(R.string.action_import)) }
                        IconButton(onClick = { clipboardCurl = null }) { Icon(Icons.Outlined.Close, stringResource(R.string.replay_dismiss_clipboard)) }
                    }
                }
            }
            if (notice != null) {
                Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(12.dp),
                    color = colors.errorContainer, contentColor = colors.onErrorContainer) {
                    Text(notice, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            val responseTitle = when (val status = result?.statusCode) {
                null -> stringResource(R.string.replay_tab_response)
                0 -> stringResource(R.string.replay_tab_response_failed)
                else -> stringResource(R.string.replay_tab_response_status, status)
            }
            val tabs = listOf(
                if (headerCount > 0) stringResource(R.string.replay_tab_headers_count, headerCount) else stringResource(R.string.replay_tab_headers),
                stringResource(R.string.replay_tab_body),
                stringResource(R.string.replay_tab_options),
                responseTitle,
            )
            PrimaryTabRow(selectedTabIndex = tab, containerColor = colors.surface) {
                tabs.forEachIndexed { index, title ->
                    Tab(selected = tab == index, onClick = { focus.clearFocus(); tab = index }) {
                        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 2.dp), contentAlignment = Alignment.Center) {
                            Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                when (tab) {
                    0 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        QueryParamsEditor(request.url) { request = request.copy(url = it) }
                        HeaderEditor(request.headersText, { request = request.copy(headersText = it) }, source, { source = it })
                    }
                    1 -> BodyEditor(request, ::selectMode, { request = it })
                    2 -> ReplayOptionControls(options) { options = it }
                    3 -> Column {
                        if (history.size > 1) {
                            val strip = rememberScrollState()
                            LaunchedEffect(history.size, strip.maxValue) { strip.scrollTo(strip.maxValue) }
                            val failedText = stringResource(R.string.replay_run_failed)
                            Row(Modifier.fillMaxWidth().horizontalScroll(strip), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                history.forEachIndexed { index, run ->
                                    val status = if (run.result.statusCode == 0) failedText else run.result.statusCode.toString()
                                    FilterChip(selected = selectedRunIndex == index, onClick = { selectedRunIndex = index },
                                        label = { Text("#${run.index} $status · ${run.result.durationMs}ms") })
                                }
                            }
                        }
                        ReplayResponse(result, sending, selectedRun?.url.orEmpty(), packet)
                    }
                }
            }
        }
    }
}

@Composable
private fun RepeatDialog(onClose: () -> Unit, onStart: (RepeatConfig) -> Unit) {
    val fields = remember { mutableStateListOf("5", "1000", "0", "0") }
    val labels = listOf(
        stringResource(R.string.replay_repeat_count),
        stringResource(R.string.replay_repeat_interval),
        stringResource(R.string.replay_repeat_jitter),
        stringResource(R.string.replay_repeat_delay),
    )
    val count = fields[0].toIntOrNull()?.takeIf { it in 1..1000 }
    val interval = fields[1].toLongOrNull()
    val jitter = fields[2].toLongOrNull()
    val delay = fields[3].toLongOrNull()
    val config = if (count != null && interval != null && jitter != null && delay != null)
        RepeatConfig(count, interval, jitter, delay) else null
    AlertDialog(onDismissRequest = onClose, title = { Text(stringResource(R.string.replay_schedule)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.forEachIndexed { index, label ->
                    OutlinedTextField(fields[index], { value ->
                        if (value.all { it in '0'..'9' }) fields[index] = value
                    }, label = { Text(label) }, singleLine = true,
                        isError = if (index == 0) count == null else fields[index].toLongOrNull() == null,
                        supportingText = if (index == 0) ({ Text("1–1000") }) else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
        },
        confirmButton = { TextButton(enabled = config != null, onClick = { config?.let(onStart) }) { Text(stringResource(R.string.replay_start_task)) } },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun QueryParamsEditor(url: String, onChange: (String) -> Unit) {
    val params = remember(url) { ToolboxEngine.parseUrlQueryParams(url) }
    var expanded by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.replay_query_params, params.size), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    stringResource(if (expanded) R.string.action_collapse else R.string.action_expand))
            }
            if (expanded) ParamRows(params, stringResource(R.string.replay_param_label)) { onChange(ToolboxEngine.applyUrlQueryParams(url, it)) }
        }
    }
}

@Composable
private fun ParamRows(rows: List<QueryParam>, kind: String, onChange: (List<QueryParam>) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        rows.forEachIndexed { index, row ->
            fun update(next: QueryParam) = onChange(rows.toMutableList().apply { set(index, next) })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(row.name, { update(row.copy(name = it)) }, Modifier.weight(1f),
                    label = { Text(stringResource(R.string.common_name)) }, singleLine = true)
                OutlinedTextField(row.value, { update(row.copy(value = it)) }, Modifier.weight(1f),
                    label = { Text(stringResource(R.string.common_value)) }, singleLine = true)
                IconButton(onClick = { onChange(rows.toMutableList().apply { removeAt(index) }) }) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.replay_delete_row, kind, index + 1))
                }
            }
        }
        TextButton(onClick = { onChange(rows + QueryParam("", "")) }) { Text(stringResource(R.string.replay_add_row, kind)) }
    }
}

@Composable
private fun RequestBar(method: String, url: String, onMethod: (String) -> Unit, onUrl: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tones = LocalUTapColors.current
    val (ink, fill) = when (methodColor(method)) {
        TagTone.Info -> tones.info to tones.infoContainer
        TagTone.Success -> tones.success to tones.successContainer
        TagTone.Warning -> tones.warning to tones.warningContainer
        TagTone.Error -> colors.onErrorContainer to colors.errorContainer
        else -> tones.accent to tones.accentContainer
    }
    var menu by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        color = colors.surfaceContainerHigh, shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.heightIn(min = 56.dp).padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box {
                Surface(onClick = { menu = true }, shape = CircleShape, color = fill, contentColor = ink) {
                    Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(method, style = MaterialTheme.typography.labelLarge)
                        Icon(Icons.Outlined.ArrowDropDown, stringResource(R.string.replay_select_method), Modifier.size(18.dp))
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    PacketReplay.methods.forEach { item ->
                        DropdownMenuItem(text = { Text(item) }, onClick = { menu = false; onMethod(item) },
                            trailingIcon = { if (item == method) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)) })
                    }
                }
            }
            VerticalDivider(Modifier.height(22.dp), thickness = 1.dp, color = colors.outlineVariant)
            ComposerField(url, onUrl, "https://api.example.com/...", stringResource(R.string.replay_url_label), Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done))
            if (url.isNotEmpty()) IconButton(onClick = { onUrl("") }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Outlined.Close, stringResource(R.string.replay_clear_url), Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ComposerField(
    value: String,
    change: (String) -> Unit,
    hint: String,
    label: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono, color = MaterialTheme.colorScheme.onSurface),
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = value, onValueChange = change, modifier = modifier.semantics { contentDescription = label },
        singleLine = singleLine, textStyle = style, cursorBrush = SolidColor(colors.primary), keyboardOptions = keyboardOptions,
        decorationBox = { input ->
            Box(contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart) {
                if (value.isEmpty()) Text(hint, style = style, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                input()
            }
        },
    )
}

@Composable
private fun CodeEditor(value: String, change: (String) -> Unit, hint: String) {
    Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        ComposerField(value, change, hint, hint, Modifier.fillMaxSize().padding(16.dp), singleLine = false)
    }
}

@Composable
private fun HeaderEditor(text: String, onChange: (String) -> Unit, source: Boolean, onSource: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            FilterChip(selected = !source, onClick = { onSource(false) }, label = { Text(stringResource(R.string.replay_form_mode)) })
            Spacer(Modifier.width(6.dp))
            FilterChip(selected = source, onClick = { onSource(true) }, label = { Text(stringResource(R.string.replay_source_mode)) })
        }
        if (source) {
            Box(Modifier.fillMaxWidth().heightIn(min = 200.dp)) { CodeEditor(text, onChange, stringResource(R.string.replay_headers_source_hint)) }
        } else {
            val lines = remember(text) { text.lines() }
            var focusNewLine by remember { mutableStateOf<Int?>(null) }
            val nameHint = stringResource(R.string.common_name)
            val headerNameLabel = stringResource(R.string.replay_header_name)
            val valueHint = stringResource(R.string.common_value)
            val fallbackHeader = stringResource(R.string.replay_header_fallback)
            Column(Modifier.fillMaxWidth()) {
                if (text.isNotBlank()) Surface(color = colors.surfaceContainerLow, shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth()) {
                        lines.forEachIndexed { index, line ->
                            if (line.isBlank()) return@forEachIndexed
                            // A pasted HTTP/2 pseudo-header can start with a colon; its separator is the next one.
                            val separator = line.indexOf(':', if (line.startsWith(':') && !line.startsWith(": ")) 1 else 0)
                            val name = if (separator < 0) line else line.take(separator)
                            val value = if (separator < 0) "" else line.substring(separator + 1).removePrefix(" ")
                            fun update(newName: String, newValue: String) {
                                val next = lines.toMutableList()
                                next[index] = "$newName: $newValue"
                                onChange(next.joinToString("\n"))
                            }
                            val requester = remember { FocusRequester() }
                            LaunchedEffect(focusNewLine) {
                                if (focusNewLine == index) {
                                    requester.requestFocus()
                                    focusNewLine = null
                                }
                            }
                            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    ComposerField(name, { update(it, value) }, nameHint, headerNameLabel,
                                        Modifier.fillMaxWidth().focusRequester(requester).heightIn(min = 28.dp),
                                        style = MaterialTheme.typography.titleSmall.copy(color = colors.primary),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                                    ComposerField(value, { update(name, it) }, valueHint,
                                        stringResource(R.string.replay_header_value_of, name.ifBlank { fallbackHeader }),
                                        Modifier.fillMaxWidth().heightIn(min = 28.dp))
                                    if (name.isBlank() && value.isNotBlank()) {
                                        Text(stringResource(R.string.replay_enter_header_name), style = MaterialTheme.typography.labelSmall, color = colors.error)
                                    }
                                }
                                IconButton(onClick = {
                                    focus.clearFocus()
                                    onChange(lines.toMutableList().apply { removeAt(index) }.joinToString("\n"))
                                }) { Icon(Icons.Outlined.Close, stringResource(R.string.replay_delete_header, name.ifBlank { (index + 1).toString() }), Modifier.size(18.dp)) }
                            }
                            if (index < lines.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.outlineVariant)
                        }
                    }
                }
                TextButton(onClick = {
                    focusNewLine = if (text.isEmpty()) 0 else lines.size
                    onChange(if (text.isEmpty()) ": " else "$text\n: ")
                }) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.replay_add_header))
                }
            }
        }
    }
}

@Composable
private fun BodyEditor(request: ReplayRequest, selectMode: (ReplayBodyMode) -> Unit, onChange: (ReplayRequest) -> Unit) {
    if (request.method in listOf("GET", "HEAD")) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            EmptyState(Icons.AutoMirrored.Outlined.Notes, stringResource(R.string.replay_no_body_title), stringResource(R.string.replay_no_body_desc))
            TextButton(onClick = { onChange(request.copy(method = "POST")) }) { Text(stringResource(R.string.replay_switch_post)) }
        }
        return
    }
    val binary = request.bodyMode == ReplayBodyMode.BASE64
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ChoiceSegments(ReplayBodyMode.entries, request.bodyMode, { if (it == ReplayBodyMode.TEXT) stringResource(R.string.common_text) else "Base64" }, selectMode)
        var form by remember { mutableStateOf(false) }
        fun withFormHeader(): ReplayRequest {
            if (request.headersText.lineSequence().any {
                    it.contains(':') && it.substringBefore(':').trim().equals("Content-Type", ignoreCase = true)
                }) return request
            return request.copy(headersText = listOf(request.headersText.trimEnd(), "Content-Type: application/x-www-form-urlencoded")
                .filter { it.isNotEmpty() }.joinToString("\n"))
        }
        if (!binary) FilterChip(selected = form, onClick = {
            form = !form
            if (form) onChange(withFormHeader())
        }, label = { Text(stringResource(R.string.replay_form_kv)) })
        if (!binary && form) {
            val fields = remember(request.bodyText) { ToolboxEngine.decodeFormUrlEncoded(request.bodyText) }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ParamRows(fields, stringResource(R.string.replay_field_label)) { onChange(withFormHeader().copy(bodyText = ToolboxEngine.encodeFormUrlEncoded(it))) }
            }
        } else CodeEditor(if (binary) request.bodyBase64 else request.bodyText, {
            onChange(if (binary) request.copy(bodyBase64 = it) else request.copy(bodyText = it))
        }, stringResource(if (binary) R.string.replay_b64_body_hint else R.string.replay_text_body_hint))
    }
}

@Composable
private fun ReplayOptionControls(options: ReplayOptions, onChange: (ReplayOptions) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerLow) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth().toggleable(options.followRedirects, role = Role.Switch) {
                    onChange(options.copy(followRedirects = it))
                }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.replay_follow_redirects), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(checked = options.followRedirects, onCheckedChange = null)
                }
                HorizontalDivider(color = colors.outlineVariant)
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.replay_protocol), style = MaterialTheme.typography.titleSmall)
                    ChoiceSegments(ReplayProtocolMode.entries, options.protocolMode, { stringResource(it.labelRes()) }) { onChange(options.copy(protocolMode = it)) }
                }
                HorizontalDivider(color = colors.outlineVariant)
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.replay_timeout), style = MaterialTheme.typography.titleSmall)
                    ChoiceSegments(listOf(10, 20, 45), options.timeoutSec, { "${it}s" }) { onChange(options.copy(timeoutSec = it)) }
                }
            }
        }
    }
}

@Composable
private fun ReplayResponse(result: ReplayResult?, sending: Boolean, sentUrl: String, packet: Packet?) {
    if (sending || result == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (sending) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    SmallLabel(stringResource(R.string.replay_sending))
                }
            } else {
                EmptyState(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.replay_not_sent_title), stringResource(R.string.replay_not_sent_desc))
            }
        }
        return
    }

    var showDiff by remember { mutableStateOf(false) }
    var onlyChanges by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerLow) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    if (result.statusCode == 0) {
                        Tag(stringResource(R.string.replay_send_failed), TagTone.Error)
                        SmallLabel("${result.durationMs}ms")
                    } else {
                        Tag("${result.statusCode} ${result.statusMessage}".trim(), statusColor(result.statusCode))
                        SmallLabel("${result.protocol} · ${result.durationMs}ms · ${formatBytes(result.bodyBytes.size.toLong())}")
                        if (packet?.status != null && packet.status != result.statusCode) {
                            SmallLabel(stringResource(R.string.replay_orig_status, packet.status))
                        }
                    }
                }
                val tls = listOf(result.tlsVersion, result.cipherSuite).filter { it.isNotBlank() }.joinToString(" · ")
                if (tls.isNotEmpty()) SmallLabel(tls)
                if (result.finalUrl.isNotEmpty() && result.finalUrl != sentUrl) {
                    SmallLabel(stringResource(R.string.replay_redirected_to, result.finalUrl))
                }
                val issue = result.error.ifEmpty { if (result.truncated) stringResource(R.string.replay_resp_truncated) else "" }
                if (issue.isNotEmpty()) Text(issue, style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
        }
        if (packet != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(showDiff, { showDiff = !showDiff }, label = { Text(stringResource(R.string.replay_compare_orig)) })
                if (showDiff) FilterChip(onlyChanges, { onlyChanges = !onlyChanges }, label = { Text(stringResource(R.string.diff_only_changes)) })
            }
        }
        if (showDiff && packet != null) {
            key(packet, result) { ReplayDiff(packet, result, onlyChanges) }
        } else if (result.statusCode != 0) {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerLow) {
                Column {
                    ResponseHeaders(stringResource(R.string.detail_resp_headers), result.headersText)
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
                    ResponseHeaders(stringResource(R.string.replay_sent_headers), result.sentHeadersText)
                }
            }
            if (result.bodyBytes.isEmpty()) {
                SmallLabel(stringResource(R.string.replay_empty_resp), Modifier.padding(horizontal = 4.dp))
            } else {
                ResponseBody(result)
            }
        }
    }
}

@Composable
private fun ReplayDiff(packet: Packet, result: ReplayResult, onlyChanges: Boolean) {
    val context = LocalContext.current
    val diffs by produceState<Pair<DiffResult, DiffResult>?>(null, packet, result) {
        value = withContext(Dispatchers.Default) {
            val encoded = packet.responseBodyBase64
            val originalBody = if (encoded.isEmpty()) {
                if (packet.responseHeaders.isBlank()) packet.response else ""
            } else {
                val bytes = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
                if (bytes == null) context.getString(R.string.replay_bad_b64_diff, encoded)
                else formatDiffBody(bytes, packet.responseHeaders, packet.responseBodyDecoded)
            }
            val replayBody = formatDiffBody(result.bodyBytes, result.headersText)
            TextDiff.diffLines(packet.responseHeaders, result.headersText) to TextDiff.diffLines(originalBody, replayBody)
        }
    }
    if (packet.truncated) SmallLabel(stringResource(R.string.replay_orig_truncated_diff))
    val comparison = diffs
    if (comparison == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
        Text(stringResource(R.string.detail_resp_headers), style = MaterialTheme.typography.titleSmall)
        DiffLinesView(comparison.first, onlyChanges)
        Text(stringResource(R.string.replay_resp_body), style = MaterialTheme.typography.titleSmall)
        DiffLinesView(comparison.second, onlyChanges)
    }
}

private fun formatDiffBody(bytes: ByteArray, headers: String, alreadyDecoded: Boolean = false): String {
    if (bytes.isEmpty()) return ""
    val body = BodyPreview.prepare(bytes, headers, alreadyDecoded)
    if (body.error.isNotEmpty()) return "${body.error}\n\n${BodyInspection.hex(bytes)}"
    return runCatching { BodyPreview.format(body, headers) }.getOrElse {
        AppI18n.bodyParseFailed(body.kind.label, it.message, body.text)
    }
}

@Composable
private fun ResponseHeaders(title: String, headers: String) {
    var expanded by remember(headers) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
        .heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            stringResource(if (expanded) R.string.action_collapse else R.string.action_expand),
            Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (expanded) Box(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
        CodeBlock(headers.ifEmpty { stringResource(R.string.common_none_available) }, "")
    }
}

@Composable
private fun ReplayViewMode.label(): String = stringResource(when (this) {
    ReplayViewMode.PREVIEW -> R.string.common_preview
    ReplayViewMode.TEXT -> R.string.common_text
    ReplayViewMode.HEX -> R.string.common_hex
})

@Composable
private fun ResponseBody(result: ReplayResult) {
    var view by remember(result) { mutableStateOf(ReplayViewMode.PREVIEW) }
    var menu by remember { mutableStateOf(false) }
    var copied by remember(result, view) { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val prepared by produceState<PreparedBody?>(null, result) {
        value = withContext(Dispatchers.Default) { BodyPreview.prepare(result.bodyBytes, result.headersText) }
    }
    val body = prepared
    val content = when (view) {
        ReplayViewMode.HEX -> {
            val hex by produceState<String?>(null, result) {
                value = withContext(Dispatchers.Default) { BodyInspection.hex(result.bodyBytes) }
            }
            hex
        }
        ReplayViewMode.TEXT -> body?.let { if (it.error.isEmpty()) it.text else result.bodyPreview }
        ReplayViewMode.PREVIEW -> result.bodyPreview
    }
    val viewLabel = view.label()
    val clipLabel = stringResource(R.string.replay_copy_body_label, viewLabel)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Box {
            FilterChip(selected = true, onClick = { menu = true }, label = { Text(viewLabel) },
                trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, stringResource(R.string.replay_body_view), Modifier.size(18.dp)) })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                ReplayViewMode.entries.forEach { choice ->
                    DropdownMenuItem(text = { Text(choice.label()) }, onClick = { view = choice; menu = false },
                        trailingIcon = { if (view == choice) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)) })
                }
            }
        }
        IconButton(enabled = content != null, onClick = {
            if (content != null) scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(clipLabel, content)))
                copied = true
            }
        }) {
            Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                if (copied) stringResource(R.string.action_copied) else stringResource(R.string.replay_copy_body_desc, viewLabel))
        }
    }
    when {
        content == null || view == ReplayViewMode.PREVIEW && body == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        view == ReplayViewMode.PREVIEW && body != null && body.error.isEmpty() && !result.bodyPreviewFailed ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StructuredBody(body, result.headersText, body.kind, content)
            }
        else -> CodeBlock(content, "")
    }
}
