@file:OptIn(ExperimentalLayoutApi::class)

package dev.utap.ui

import android.content.ClipData
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.utap.R
import dev.utap.data.AesMode
import dev.utap.data.CryptoEncoding
import dev.utap.data.DiffResult
import dev.utap.data.HashAlgorithm
import dev.utap.data.RegexTestResult
import dev.utap.data.ReplayTaskManager
import dev.utap.data.ReplayTaskStatus
import dev.utap.data.TextDiff
import dev.utap.data.ToolboxEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

@Composable
private fun ToolPage(title: String, onBack: () -> Unit, content: LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.action_back_toolbox)) }
            Text(title, style = MaterialTheme.typography.headlineSmall)
        }
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f).imePadding(),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun ToolField(label: String, value: String, change: (String) -> Unit, lines: Int = 1,
    hint: String? = null, enabled: Boolean = true) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) },
        placeholder = { if (hint != null) Text(hint) }, enabled = enabled, singleLine = lines == 1,
        minLines = lines, maxLines = if (lines == 1) 1 else 8,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono))
}

@Composable
private fun Actions(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun ToolCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@Composable
private fun CopyValue(label: String, value: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    IconButton(onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, value))) } }) {
        Icon(Icons.Outlined.ContentCopy, stringResource(R.string.action_copy_label, label))
    }
}

@Composable
private fun OutputCard(label: String, value: String, reuseLabel: String = "", reuse: (() -> Unit)? = null) {
    ToolCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (reuse != null) TextButton(onClick = reuse) { Text(reuseLabel) }
            CopyValue(label, value)
        }
        SelectionContainer { Text(value.ifEmpty { stringResource(R.string.common_empty_parens) }, fontFamily = Mono) }
    }
}

@Composable
private fun <T> Choice(title: String, selected: T, options: List<T>, label: @Composable (T) -> String, change: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("$title · ${label(selected)}") }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(label(option)) }, onClick = {
                    change(option)
                    expanded = false
                })
            }
        }
    }
}

// Key the computation to its inputs so an edit also clears any obsolete result.
private class ToolJob<T>(private val scope: CoroutineScope) {
    var result by mutableStateOf<Result<T>?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    fun clear() {
        result = null
    }

    fun run(operation: () -> T) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                result = withContext(Dispatchers.Default) { runCatching(operation) }
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun <T> toolJob(vararg inputs: Any?): ToolJob<T> = key(inputs.toList()) {
    val scope = rememberCoroutineScope()
    remember { ToolJob(scope) }
}

@Composable
private fun JobFeedback(busy: Boolean, error: Throwable?) {
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (error != null) Text(error.localizedMessage ?: stringResource(R.string.action_failed), color = MaterialTheme.colorScheme.error)
}

private enum class SocketDirection { SYSTEM, SEND, RECEIVE }
private data class SocketEntry(val direction: SocketDirection, val timestamp: Long, val payload: String)
private val websocketClient by lazy { OkHttpClient() }

@Composable
internal fun WebSocketClientTool(onBack: () -> Unit) {
    var url by remember { mutableStateOf("") }
    var headers by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var socket by remember { mutableStateOf<WebSocket?>(null) }
    var connected by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val entries = remember { mutableStateListOf<SocketEntry>() }
    var omitted by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun log(direction: SocketDirection, text: String) {
        if (entries.size == 200) {
            entries.removeAt(0)
            omitted++
        }
        val preview = if (text.length > 8192) text.take(8192) + context.getString(R.string.ws_truncated) else text
        entries.add(SocketEntry(direction, System.currentTimeMillis(), preview))
    }
    fun disconnect() {
        val previous = socket
        socket = null
        closing = false
        if (connected) previous?.close(1000, null) else previous?.cancel()
        connected = false
    }
    DisposableEffect(Unit) { onDispose { disconnect() } }
    fun connect() {
        try {
            val address = url.trim()
            require(address.startsWith("ws://", true) || address.startsWith("wss://", true)) { context.getString(R.string.ws_bad_url) }
            val builder = Request.Builder().url(address)
            headers.lineSequence().filter { it.isNotBlank() }.forEachIndexed { index, line ->
                require(line.indexOf(':') > 0) { context.getString(R.string.ws_bad_header_line, index + 1) }
                builder.addHeader(line.substringBefore(':').trim(), line.substringAfter(':').trim())
            }
            socket = websocketClient.newWebSocket(builder.build(), object : WebSocketListener() {
                // Dispatch to the UI and ignore callbacks from an earlier connection.
                private fun update(source: WebSocket, action: () -> Unit) {
                    scope.launch(Dispatchers.Main) { if (source === socket) action() }
                }
                override fun onOpen(webSocket: WebSocket, response: Response) = update(webSocket) {
                    connected = true
                    log(SocketDirection.SYSTEM, context.getString(R.string.ws_connected_code, response.code))
                }
                override fun onMessage(webSocket: WebSocket, text: String) = update(webSocket) { log(SocketDirection.RECEIVE, text) }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = update(webSocket) {
                    val preview = bytes.substring(0, minOf(bytes.size, 4096)).hex()
                    log(SocketDirection.RECEIVE, context.getString(R.string.ws_binary_bytes, bytes.size, preview))
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = update(webSocket) {
                    connected = false
                    closing = true
                    webSocket.close(1000, null)
                    log(SocketDirection.SYSTEM, context.getString(R.string.ws_peer_closing, code, reason))
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = update(webSocket) {
                    connected = false
                    socket = null
                    closing = false
                    log(SocketDirection.SYSTEM, context.getString(R.string.ws_closed_code, code, reason))
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = update(webSocket) {
                    connected = false
                    socket = null
                    closing = false
                    val detail = t.localizedMessage ?: response?.code?.toString() ?: context.getString(R.string.ws_network_error)
                    log(SocketDirection.SYSTEM, context.getString(R.string.ws_connect_failed, detail))
                }
            })
            log(SocketDirection.SYSTEM, context.getString(R.string.ws_connecting))
        } catch (e: IllegalArgumentException) {
            log(SocketDirection.SYSTEM, e.localizedMessage ?: context.getString(R.string.ws_bad_params))
        }
    }
    ToolPage(stringResource(R.string.tool_ws), onBack) {
        item { ToolField("URL", url, { url = it }, hint = "wss://echo.websocket.events", enabled = socket == null) }
        item { ToolField(stringResource(R.string.ws_headers_optional), headers, { headers = it }, 2, stringResource(R.string.ws_headers_hint), socket == null) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = {
                    if (socket == null) connect() else {
                        disconnect()
                        log(SocketDirection.SYSTEM, context.getString(R.string.ws_disconnected))
                    }
                }, enabled = socket != null || url.isNotBlank()) {
                    Text(stringResource(if (socket == null) R.string.ws_connect else R.string.ws_disconnect))
                }
                Tag(stringResource(when {
                    connected -> R.string.ws_connected
                    closing -> R.string.ws_disconnecting
                    socket != null -> R.string.ws_connecting
                    else -> R.string.ws_disconnected
                }), if (connected) TagTone.Success else TagTone.Neutral)
            }
        }
        item { ToolField(stringResource(R.string.ws_message), message, { message = it }, 2) }
        item {
            Actions {
                Button(onClick = {
                    if (socket?.send(message) == true) {
                        log(SocketDirection.SEND, message)
                        message = ""
                    } else log(SocketDirection.SYSTEM, context.getString(R.string.ws_enqueue_failed))
                }, enabled = connected) { Text(stringResource(R.string.replay_send)) }
                TextButton(onClick = { entries.clear(); omitted = 0 }, enabled = entries.isNotEmpty()) { Text(stringResource(R.string.ws_clear_log)) }
            }
        }
        if (omitted > 0) item { SmallLabel(stringResource(R.string.ws_omitted, omitted)) }
        items(entries) { entry ->
            val directionLabel = stringResource(when (entry.direction) {
                SocketDirection.SYSTEM -> R.string.ws_system
                SocketDirection.SEND -> R.string.common_direction_send
                SocketDirection.RECEIVE -> R.string.common_direction_receive
            })
            ToolCard {
                SmallLabel("$directionLabel · ${timeOf(entry.timestamp)}")
                SelectionContainer { Text(entry.payload, fontFamily = Mono) }
            }
        }
    }
}

@Composable
internal fun ReplayTasksTool(onBack: () -> Unit) {
    val manager = ReplayTaskManager.shared
    val tasks by manager.tasks.collectAsStateWithLifecycle()
    ToolPage(stringResource(R.string.tool_tasks), onBack) {
        if (tasks.isEmpty()) item {
            EmptyState(Icons.Outlined.Repeat, stringResource(R.string.tasks_empty_title), stringResource(R.string.tasks_empty_desc))
        }
        if (tasks.any { it.status == ReplayTaskStatus.COMPLETED || it.status == ReplayTaskStatus.CANCELLED }) item {
            TextButton(onClick = { manager.clearFinished() }) { Text(stringResource(R.string.tasks_clear_finished)) }
        }
        items(tasks, key = { it.id }) { task ->
            ToolCard {
                Text(task.title, style = MaterialTheme.typography.titleMedium)
                val tone = when (task.status) {
                    ReplayTaskStatus.RUNNING -> TagTone.Info
                    ReplayTaskStatus.PAUSED -> TagTone.Warning
                    ReplayTaskStatus.COMPLETED -> TagTone.Success
                    ReplayTaskStatus.CANCELLED -> TagTone.Neutral
                }
                Tag(stringResource(task.status.labelRes()), tone)
                LinearProgressIndicator(progress = { task.completed.toFloat() / task.config.count },
                    modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.tasks_progress, task.completed, task.config.count, task.succeeded, task.failed))
                SmallLabel(stringResource(R.string.tasks_last_status,
                    task.lastStatusCode?.toString() ?: "—",
                    task.lastDurationMs?.let { "$it ms" } ?: "—"))
                if (task.lastError.isNotBlank()) Text(task.lastError, color = MaterialTheme.colorScheme.error)
                Actions {
                    val running = task.status == ReplayTaskStatus.RUNNING
                    if (running || task.status == ReplayTaskStatus.PAUSED) {
                        TextButton(onClick = { if (running) manager.pause(task.id) else manager.resume(task.id) }) {
                            Text(stringResource(if (running) R.string.action_pause else R.string.action_resume))
                        }
                        TextButton(onClick = { manager.cancel(task.id) }) { Text(stringResource(R.string.action_cancel)) }
                    }
                    TextButton(onClick = { manager.remove(task.id) }) { Text(stringResource(R.string.action_delete)) }
                }
            }
        }
    }
}

@Composable
internal fun TextDiffTool(onBack: () -> Unit) {
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    var onlyChanges by remember { mutableStateOf(false) }
    val job = toolJob<DiffResult>(a, b)
    ToolPage(stringResource(R.string.tool_diff), onBack) {
        item { ToolField(stringResource(R.string.diff_tool_a), a, { a = it }, 4) }
        item { ToolField(stringResource(R.string.diff_tool_b), b, { b = it }, 4) }
        item {
            Actions {
                Button(onClick = { job.run { TextDiff.diffLines(a, b) } }, enabled = !job.busy) { Text(stringResource(R.string.action_compare)) }
                TextButton(onClick = { val original = a; a = b; b = original }) { Text(stringResource(R.string.action_swap)) }
                TextButton(onClick = { a = ""; b = ""; job.clear() }, enabled = !job.busy) { Text(stringResource(R.string.action_clear)) }
            }
        }
        item {
            FilterChip(onlyChanges, { onlyChanges = !onlyChanges }, label = { Text(stringResource(R.string.diff_only_changes)) })
        }
        item { JobFeedback(job.busy, job.result?.exceptionOrNull()) }
        job.result?.getOrNull()?.let { result -> item { DiffLinesView(result, onlyChanges) } }
    }
}

@Composable
internal fun AesManualTool(onBack: () -> Unit) {
    var mode by remember { mutableStateOf(AesMode.CBC_PKCS7) }
    var keyText by remember { mutableStateOf("") }
    var iv by remember { mutableStateOf("") }
    var keyEncoding by remember { mutableStateOf(CryptoEncoding.UTF8) }
    var ivEncoding by remember { mutableStateOf(CryptoEncoding.UTF8) }
    var encoding by remember { mutableStateOf(CryptoEncoding.BASE64) }
    var prefix by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    val job = toolJob<String>(input, mode, keyText, keyEncoding, iv, ivEncoding, encoding, prefix)
    ToolPage(stringResource(R.string.tool_aes), onBack) {
        item { Choice(stringResource(R.string.aes_mode_label), mode, AesMode.entries, { it.label }) { mode = it } }
        item { ToolField(stringResource(R.string.crypto_key), keyText, { keyText = it }) }
        item { Choice(stringResource(R.string.crypto_key_enc), keyEncoding, CryptoEncoding.entries, { it.displayLabel() }) { keyEncoding = it } }
        if (mode.needsIv) {
            item { ToolField(stringResource(R.string.aes_iv_label), iv, { iv = it }) }
            item { Choice(stringResource(R.string.crypto_iv_enc), ivEncoding, CryptoEncoding.entries, { it.displayLabel() }) { ivEncoding = it } }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.aes_iv_prefix_dec), Modifier.weight(1f))
                    Switch(prefix, { prefix = it })
                }
            }
        }
        item {
            Choice(stringResource(R.string.aes_cipher_enc), encoding, listOf(CryptoEncoding.BASE64, CryptoEncoding.HEX),
                { it.displayLabel() }) { encoding = it }
        }
        item { ToolField(stringResource(R.string.common_input), input, { input = it }, 4) }
        item {
            Actions {
                Button(onClick = {
                    job.run { ToolboxEngine.aesEncrypt(input, mode, keyText, keyEncoding, iv, ivEncoding, encoding).getOrThrow() }
                }, enabled = !job.busy) { Text(stringResource(R.string.aes_encrypt)) }
                FilledTonalButton(onClick = {
                    job.run {
                        ToolboxEngine.aesDecrypt(input, mode, keyText, keyEncoding, iv, ivEncoding,
                            encoding, mode.needsIv && prefix).getOrThrow()
                    }
                }, enabled = !job.busy) { Text(stringResource(R.string.aes_decrypt)) }
            }
        }
        item { JobFeedback(job.busy, job.result?.exceptionOrNull()) }
        job.result?.getOrNull()?.let { value ->
            item { OutputCard(stringResource(R.string.common_result), value, stringResource(R.string.aes_use_as_input)) { input = value } }
        }
    }
}

@Composable
internal fun HashTool(onBack: () -> Unit) {
    var algorithm by remember { mutableStateOf(HashAlgorithm.SHA256) }
    var input by remember { mutableStateOf("") }
    var hmacKey by remember { mutableStateOf("") }
    var uppercase by remember { mutableStateOf(false) }
    val job = toolJob<String>(input, algorithm, hmacKey)
    ToolPage(stringResource(R.string.tool_hash), onBack) {
        item { Choice(stringResource(R.string.hash_alg), algorithm, HashAlgorithm.entries, { it.label }) { algorithm = it } }
        if (algorithm == HashAlgorithm.HMAC_SHA256) item { ToolField(stringResource(R.string.hash_hmac_key), hmacKey, { hmacKey = it }) }
        item { ToolField(stringResource(R.string.common_input), input, { input = it }, 4) }
        item {
            Actions {
                Button(onClick = { job.run { ToolboxEngine.digest(input, algorithm, hmacKey).getOrThrow() } },
                    enabled = !job.busy) { Text(stringResource(R.string.hash_compute)) }
                FilterChip(uppercase, { uppercase = !uppercase }, label = { Text(stringResource(R.string.hash_uppercase)) })
            }
        }
        item { JobFeedback(job.busy, job.result?.exceptionOrNull()) }
        job.result?.getOrNull()?.let { value ->
            item { OutputCard(stringResource(R.string.hash_digest), if (uppercase) value.uppercase() else value) }
        }
    }
}

@Composable
internal fun JwtTool(onBack: () -> Unit) {
    var input by remember { mutableStateOf("") }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val decoded = remember(input) { input.takeIf { it.isNotBlank() }?.let { ToolboxEngine.decodeJwt(it) } }
    ToolPage(stringResource(R.string.tool_jwt), onBack) {
        item { ToolField("Token", input, { input = it }, 3) }
        item {
            Actions {
                TextButton(onClick = { scope.launch {
                    clipboard.getClipEntry()?.clipData?.getItemAt(0)?.text?.let { input = it.toString() }
                } }) { Text(stringResource(R.string.action_paste)) }
                TextButton(onClick = { input = "" }) { Text(stringResource(R.string.action_clear)) }
            }
        }
        decoded?.exceptionOrNull()?.let { item { JobFeedback(false, it) } }
        decoded?.getOrNull()?.let { jwt ->
            item {
                ToolCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallLabel(stringResource(R.string.jwt_validity))
                        when (jwt.expired) {
                            true -> Tag(stringResource(R.string.jwt_expired), TagTone.Warning)
                            false -> Tag(stringResource(R.string.jwt_valid), TagTone.Success)
                            null -> Tag(stringResource(R.string.jwt_no_exp))
                        }
                    }
                    SmallLabel(stringResource(R.string.jwt_sig_unverified))
                    Text("iat  ${jwt.issuedAt ?: "—"}", fontFamily = Mono)
                    Text("exp  ${jwt.expiresAt ?: "—"}", fontFamily = Mono)
                }
            }
            item { OutputCard("Header", jwt.headerJson) }
            item { OutputCard("Payload", jwt.payloadJson) }
            item { OutputCard("Signature", jwt.signature) }
        }
    }
}

@Composable
private fun CurrentTimestamp() {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000L - now % 1000L)
        }
    }
    ToolCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.time_current), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { now = System.currentTimeMillis() }) { Text(stringResource(R.string.action_refresh)) }
        }
        val secUnit = stringResource(R.string.time_sec)
        val msUnit = stringResource(R.string.time_ms)
        listOf(secUnit to now / 1000, msUnit to now).forEach { (unit, value) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$value $unit", Modifier.weight(1f), fontFamily = Mono)
                CopyValue(stringResource(R.string.time_copy_label, unit), value.toString())
            }
        }
    }
}

@Composable
internal fun TimestampTool(onBack: () -> Unit) {
    var epoch by remember { mutableStateOf("") }
    var date by remember { mutableStateOf("") }
    val dateResult = remember(epoch) { epoch.takeIf { it.isNotBlank() }?.let(ToolboxEngine::timestampToDate) }
    val epochResult = remember(date) { date.takeIf { it.isNotBlank() }?.let(ToolboxEngine::dateToTimestamp) }
    ToolPage(stringResource(R.string.tool_time), onBack) {
        item { CurrentTimestamp() }
        item { ToolField(stringResource(R.string.time_input_epoch), epoch, { epoch = it }) }
        dateResult?.let { result -> item {
            result.getOrNull()?.let { OutputCard(stringResource(R.string.time_local_utc), it) }
            JobFeedback(false, result.exceptionOrNull())
        } }
        item { ToolField(stringResource(R.string.time_input_date), date, { date = it }, hint = "2026-01-01 12:00:00") }
        epochResult?.let { result -> item {
            result.getOrNull()?.let { (seconds, millis) ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutputCard(stringResource(R.string.time_sec_label), seconds.toString())
                    OutputCard(stringResource(R.string.time_ms_label), millis.toString())
                }
            }
            JobFeedback(false, result.exceptionOrNull())
        } }
    }
}

@Composable
internal fun RegexTesterTool(onBack: () -> Unit) {
    var pattern by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var ignoreCase by remember { mutableStateOf(false) }
    var multiline by remember { mutableStateOf(false) }
    var dotAll by remember { mutableStateOf(false) }
    val job = toolJob<RegexTestResult>(pattern, input, replacement, ignoreCase, multiline, dotAll)
    ToolPage(stringResource(R.string.tool_regex), onBack) {
        item { ToolField(stringResource(R.string.regex_pattern), pattern, { pattern = it }) }
        item {
            Actions {
                FilterChip(ignoreCase, { ignoreCase = !ignoreCase }, label = { Text(stringResource(R.string.regex_ignore_case)) })
                FilterChip(multiline, { multiline = !multiline }, label = { Text(stringResource(R.string.regex_multiline)) })
                FilterChip(dotAll, { dotAll = !dotAll }, label = { Text(stringResource(R.string.regex_dotall)) })
            }
        }
        item { ToolField(stringResource(R.string.regex_test_text), input, { input = it }, 4) }
        item { ToolField(stringResource(R.string.regex_replace_opt), replacement, { replacement = it }, 2) }
        item {
            Button(onClick = { job.run {
                ToolboxEngine.testRegex(pattern, input, ignoreCase, multiline, dotAll,
                    replacement.takeIf { it.isNotEmpty() }).getOrThrow()
            } }, enabled = !job.busy) { Text(stringResource(R.string.regex_test_btn)) }
        }
        item { JobFeedback(job.busy, job.result?.exceptionOrNull()) }
        job.result?.getOrNull()?.let { result ->
            item {
                Text(stringResource(
                    if (result.matches.size == 500) R.string.regex_match_count_cap else R.string.regex_match_count,
                    result.matches.size,
                ))
            }
            result.replaced?.let { item { OutputCard(stringResource(R.string.regex_replace_preview), it) } }
            items(result.matches) { match ->
                ToolCard {
                    SmallLabel("#${match.index + 1} · [${match.range.first}, ${match.range.last + 1})")
                    SelectionContainer { Text(match.value.ifEmpty { stringResource(R.string.regex_empty_match) }, fontFamily = Mono) }
                    match.groups.forEachIndexed { i, group ->
                        SelectionContainer { Text(stringResource(R.string.regex_group_row, i + 1, group), fontFamily = Mono) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UnicodeTool(onBack: () -> Unit) {
    var input by remember { mutableStateOf("") }
    val job = toolJob<String>(input)
    ToolPage(stringResource(R.string.tool_unicode), onBack) {
        item { ToolField(stringResource(R.string.common_input), input, { input = it }, 4) }
        item {
            Actions {
                Button(onClick = { job.run { ToolboxEngine.unicodeEscape(input) } }, enabled = !job.busy) {
                    Text(stringResource(R.string.unicode_escape))
                }
                FilledTonalButton(onClick = { job.run { ToolboxEngine.unicodeUnescape(input) } }, enabled = !job.busy) {
                    Text(stringResource(R.string.unicode_unescape))
                }
            }
        }
        item { JobFeedback(job.busy, job.result?.exceptionOrNull()) }
        job.result?.getOrNull()?.let { output ->
            item { OutputCard(stringResource(R.string.common_result), output, stringResource(R.string.tool_use_as_input)) { input = output } }
        }
    }
}

@Composable
internal fun QrGeneratorTool(onBack: () -> Unit) {
    var input by remember { mutableStateOf("") }
    val bytes = remember(input) { input.toByteArray(Charsets.UTF_8).size }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    ToolPage(stringResource(R.string.tool_qr), onBack) {
        item {
            ToolCard {
                ToolField(stringResource(R.string.qr_input), input, { input = it }, lines = 3)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SmallLabel(stringResource(R.string.common_bytes_over_limit, bytes, 213), Modifier.weight(1f))
                    TextButton(onClick = {
                        scope.launch {
                            val data = clipboard.getClipEntry()?.clipData
                            if (data != null && data.itemCount > 0) {
                                data.getItemAt(0).text?.let { input = it.toString() }
                            }
                        }
                    }) { Text(stringResource(R.string.action_paste)) }
                    TextButton(onClick = { input = "" }, enabled = input.isNotEmpty()) { Text(stringResource(R.string.action_clear)) }
                }
            }
        }
        if (input.isNotBlank()) item {
            ToolCard {
                QrCodeView(input, Modifier.align(Alignment.CenterHorizontally), size = 220.dp)
            }
        }
    }
}
