package dev.utap

import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.util.Rational
import android.content.ClipData
import android.graphics.Color.TRANSPARENT
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.utap.data.*
import dev.utap.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val vm by viewModels<CaptureViewModel>()
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private var inPipMode by mutableStateOf(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    private fun canEnterPip() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun buildPipParams(autoEnter: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 10))
        val decor = window.decorView
        if (decor.width > 0 && decor.height > 0) {
            val rect = android.graphics.Rect()
            decor.getGlobalVisibleRect(rect)
            if (!rect.isEmpty) builder.setSourceRectHint(rect)
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
        }
        return builder.build()
    }

    private fun enterCapturePip(): Boolean = runCatching {
        val state = vm.state.value
        val autoEnter = state.autoPipWhileCapturing && state.status == CaptureState.RUNNING
        enterPictureInPictureMode(buildPipParams(autoEnter))
    }.getOrDefault(false)

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
            val state = vm.state.value
            if (state.autoPipWhileCapturing && state.status == CaptureState.RUNNING && canEnterPip()) enterCapturePip()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipMode = isInPictureInPictureMode
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLocaleManager.syncProcessLocale(this)
        vm.refreshAppLanguage()
        inPipMode = isInPictureInPictureMode
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            val state by vm.state.collectAsStateWithLifecycle()
            val isDark = when (state.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            DisposableEffect(isDark) {
                val style = if (isDark) SystemBarStyle.dark(TRANSPARENT) else SystemBarStyle.light(TRANSPARENT, TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose { }
            }
            LaunchedEffect(state.autoPipWhileCapturing, state.status) {
                if (canEnterPip() && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    runCatching {
                        setPictureInPictureParams(
                            buildPipParams(state.autoPipWhileCapturing && state.status == CaptureState.RUNNING)
                        )
                    }
                }
            }
            UTapTheme(dark = isDark, dynamicColor = state.dynamicColor, amoledBlack = state.amoledBlack) {
                val screens = rememberSaveableStateHolder()
                if (inPipMode) CapturePipOverlay(state) else screens.SaveableStateProvider("main") {
                    UTapApp(state, vm, onEnterPip = if (canEnterPip()) ({ enterCapturePip(); Unit }) else null)
                }
            }
        }
    }
}

@Composable
private fun CapturePipOverlay(state: UiState) {
    val colors = MaterialTheme.colorScheme
    val packets = state.packets
    val label = state.config.targetLabel.ifBlank { state.config.targetPackage.ifBlank { stringResource(R.string.common_all_apps) } }
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val running = state.status == CaptureState.RUNNING
                val statusDesc = stringResource(if (running) R.string.pip_capturing else R.string.pip_idle)
                Box(Modifier.size(7.dp).background(if (running) LocalUTapColors.current.success else colors.outline, CircleShape)
                    .semantics { contentDescription = statusDesc })
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(pluralStringResource(R.plurals.common_items_count, packets.size, packets.size), style = MaterialTheme.typography.labelSmall)
            }
            if (packets.isEmpty()) Text(stringResource(R.string.pip_waiting), style = MaterialTheme.typography.bodySmall)
            packets.take(5).forEach { packet ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Tag(packet.status?.toString() ?: "—", statusColor(packet.status))
                    Text(packet.method, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    Text(displayHostAndPath(packet), style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private data class Destination(@get:androidx.annotation.StringRes val nameRes: Int, val filled: ImageVector, val outlined: ImageVector)
private val destinations = listOf(
    Destination(R.string.nav_capture, Icons.Filled.Radar, Icons.Outlined.Radar),
    Destination(R.string.nav_analytics, Icons.Filled.Analytics, Icons.Outlined.Analytics),
    Destination(R.string.nav_tools, Icons.Filled.DataObject, Icons.Outlined.DataObject),
    Destination(R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings),
)

@Composable private fun BrandMark() {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.requiredSize(30.dp).clip(RoundedCornerShape(9.dp)).background(colors.primary), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_utap_mark), null, Modifier.requiredSize(22.dp), tint = colors.onPrimary)
    }
}

@Composable private fun CaptureTarget(config: CaptureConfig, locked: Boolean, showBrand: Boolean, onPick: () -> Unit) {
    val label = if (config.targetPackage.isBlank()) stringResource(R.string.common_all_apps) else config.targetLabel.ifBlank { config.targetPackage }
    val description = stringResource(R.string.target_pill_desc, label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (showBrand) {
            Text("uTap", style = MaterialTheme.typography.titleMedium)
            VerticalDivider(Modifier.padding(start = 12.dp).height(18.dp))
        }
        Surface(
            onClick = onPick, enabled = !locked, shape = MaterialTheme.shapes.small,
            modifier = Modifier.semantics { contentDescription = description },
        ) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!locked) Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp))
            }
        }
    }
}

@Composable private fun CaptureButton(status: CaptureState, onClick: () -> Unit) {
    val active = status == CaptureState.RUNNING || status == CaptureState.STARTING
    val description = stringResource(if (active) R.string.action_stop_capture else R.string.fab_start)
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick, shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 12.dp),
        colors = if (active) ButtonDefaults.buttonColors(colors.errorContainer, colors.onErrorContainer)
            else ButtonDefaults.buttonColors(),
        modifier = Modifier.semantics { contentDescription = description },
    ) {
        if (status == CaptureState.STARTING) CircularProgressIndicator(Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
        else Icon(if (active) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(stringResource(if (active) R.string.capture_stop_short else R.string.capture_start_short), maxLines = 1)
    }
}

private enum class CaptureMenu(@get:androidx.annotation.StringRes val title: Int) {
    MAIN(R.string.menu_more_capture_actions), FILES(R.string.menu_sessions_files),
    TOOLS(R.string.menu_capture_tools), EXPORT(R.string.menu_export_current)
}

@Composable private fun SubmenuItem(menu: CaptureMenu, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(menu.title)) }, leadingIcon = { Icon(icon, null, Modifier.size(20.dp)) },
        trailingIcon = { Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp)) },
        enabled = enabled, onClick = onClick)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun UTapApp(state: UiState, vm: CaptureViewModel, onEnterPip: (() -> Unit)?) {
    var page by key("fourDestinations") { rememberSaveable { mutableIntStateOf(0) } }
    var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.HOME) }
    val capturePageState = rememberSaveableStateHolder()
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    var inspectedFavorite by remember { mutableStateOf<Packet?>(null) }
    fun closeDetail() {
        selected = null
        inspectedFavorite = null
    }
    var showHistory by remember { mutableStateOf(false) }
    var showFavorites by remember { mutableStateOf(false) }
    var showBlockRules by remember { mutableStateOf(false) }
    var showCryptoRules by remember { mutableStateOf(false) }
    var diffPair by remember { mutableStateOf<Pair<Packet, Packet>?>(null) }
    var showHighlightRules by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var composeRequest by rememberSaveable { mutableStateOf(false) }
    var replayPacket by remember { mutableStateOf<Packet?>(null) }
    var appPicker by rememberSaveable { mutableStateOf(false) }
    var showLibs by remember { mutableStateOf(false) }
    var showWebInspector by remember { mutableStateOf(false) }
    var criteria by rememberSaveable(stateSaver = RequestFilterSaver) { mutableStateOf(RequestFilter()) }
    var groupByDomain by rememberSaveable { mutableStateOf(false) }
    var preparingExport by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    val clipboard = LocalClipboard.current
    val running = state.status == CaptureState.RUNNING
    val targetLocked = running || state.status == CaptureState.STARTING
    val updates = viewModel<UpdateViewModel>()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (!targetLocked) updates.check(manual = false)
    }
    LaunchedEffect(updates.prompt, targetLocked) {
        val version = updates.prompt ?: return@LaunchedEffect
        if (targetLocked) return@LaunchedEffect
        if (page != 3 || settingsPage != SettingsPage.UPDATES) {
            val result = snackbar.showSnackbar(context.getString(R.string.update_new_version, version),
                context.getString(R.string.action_view), duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) {
                closeDetail()
                settingsPage = SettingsPage.UPDATES
                page = 3
            }
        }
        updates.dismissPrompt()
    }
    val target = state.config.targetPackage
    val inHistory = state.activeHistorySession != null
    var frozen by remember(running, inHistory, state.packets.isEmpty()) { mutableStateOf<List<Packet>?>(null) }
    val snapshot = if (inHistory) state.historyPackets else (frozen ?: state.packets)
    val source = remember(snapshot, target, state.targetUid, inHistory) { if (inHistory) snapshot else state.packetsForTarget(snapshot) }
    var multiSelect by rememberSaveable(page, state.activeHistorySession?.id, source.isEmpty()) { mutableStateOf(false) }
    LaunchedEffect(state.historyPackets, criteria.protocol) {
        if (criteria.protocol == "HTTP/3" && !RequestFilter.http3Available(state.historyPackets, inHistory)) {
            criteria = criteria.copy(protocol = "")
        }
    }
    val filtered = remember(source, criteria) { criteria.apply(source) }
    val togglePause = { frozen = if (frozen == null) state.packets else null }
    val onToast: (String) -> Unit = { message ->
        snackbar.currentSnackbarData?.dismiss()
        scope.launch { snackbar.showSnackbar(message) }
    }
    LaunchedEffect(state.testResult) {
        if (state.testResult.isNotBlank()) onToast(state.testResult)
    }

    fun copyPacket(packet: Packet, asCurl: Boolean) {
        val label = if (asCurl) "cURL" else "URL"
        scope.launch {
            try {
                val url = PacketActions.url(packet)
                if (url.isBlank()) {
                    onToast(context.getString(R.string.toast_no_full_url))
                    return@launch
                }
                val value = if (asCurl) withContext(Dispatchers.Default) { PacketActions.curl(packet) } else url
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, value)))
                onToast(context.getString(R.string.action_copied_label, label))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onToast(context.getString(R.string.action_copy_failed, e.localizedMessage.orEmpty()))
            }
        }
    }

    fun <T> runLibraryAction(action: String, work: () -> T, onSuccess: (T) -> Unit) {
        scope.launch {
            try {
                onSuccess(withContext(Dispatchers.IO) { work() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onToast(context.getString(R.string.action_failed_fmt, action, e.localizedMessage ?: context.getString(R.string.action_unknown_error)))
            }
        }
    }

    fun saveSession(name: String?) {
        runLibraryAction(context.getString(R.string.label_save_session), { vm.saveCurrentSession(name, source).getOrThrow() }) {
            onToast(context.getString(R.string.toast_saved_requests, it.packetCount))
        }
    }

    fun isPacketFavorited(p: Packet) = state.favorites.any {
        it.packetId == p.id || it.packet.id == p.id || (p.nativeUuid.isNotBlank() && it.packet.nativeUuid == p.nativeUuid)
    }

    fun toggleFavorite(p: Packet) {
        runLibraryAction(context.getString(R.string.label_update_favorite), { vm.toggleFavorite(p) }) { added ->
            onToast(context.getString(if (added) R.string.toast_favorited else R.string.toast_unfavorited))
        }
    }

    fun readDocument(uri: Uri): String = context.contentResolver.openInputStream(uri)
        ?.bufferedReader()?.use { it.readText() } ?: error(context.getString(R.string.err_cannot_read_file))

    val importSessionDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runLibraryAction(context.getString(R.string.label_import_session), {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                }
            }.getOrNull()?.takeIf(String::isNotBlank) ?: context.getString(R.string.label_import_session)
            vm.importPacketsFromText(readDocument(uri), name).getOrThrow()
        }) { meta ->
            showHistory = false
            closeDetail()
            onToast(context.getString(R.string.toast_imported_requests, meta.packetCount))
        }
    }
    val importFavoritesDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runLibraryAction(context.getString(R.string.label_import_favorites), { vm.importFavoritesJson(readDocument(uri)).getOrThrow() }) { count ->
            onToast(context.getString(R.string.toast_imported_favorites, count))
        }
    }
    val importTypes = arrayOf("application/json", "application/octet-stream", "*/*")

    val exportDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val export = vm.pendingExport
        vm.pendingExport = null
        if (uri != null && export == null) onToast(context.getString(R.string.toast_export_expired))
        if (uri != null && export != null) scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri) ?: error(context.getString(R.string.err_cannot_write_file))
                    stream.bufferedWriter().use { it.write(export.contents) }
                }
            }
            onToast(if (result.isSuccess) context.getString(R.string.toast_exported_label, export.label)
                else context.getString(R.string.toast_export_failed, result.exceptionOrNull()?.message.orEmpty()))
        }
    }

    val saveBinaryDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val export = vm.pendingBinaryExport
        vm.pendingBinaryExport = null
        if (uri != null) {
            if (export == null) onToast(context.getString(R.string.toast_export_expired))
            else runLibraryAction(context.getString(R.string.label_save_file), {
                val stream = context.contentResolver.openOutputStream(uri) ?: error(context.getString(R.string.err_cannot_write_file))
                stream.use { it.write(export.bytes) }
            }) { onToast(context.getString(R.string.toast_saved_label, export.label)) }
        }
    }
    val saveBodyBytes: (String, String, ByteArray) -> Unit = { suggestedName, _, bytes ->
        vm.pendingBinaryExport = PendingBinaryExport(suggestedName, bytes)
        try {
            saveBinaryDoc.launch(suggestedName)
        } catch (e: android.content.ActivityNotFoundException) {
            vm.pendingBinaryExport = null
            onToast(context.getString(R.string.toast_cannot_open_picker))
        }
    }

    fun exportText(label: String, filename: String, producer: suspend () -> String) {
        if (preparingExport || vm.pendingExport != null) {
            onToast(context.getString(R.string.toast_export_in_progress))
            return
        }
        preparingExport = true
        scope.launch {
            try {
                val contents = withContext(Dispatchers.IO) { producer() }
                vm.pendingExport = PendingExport(label, contents)
                exportDoc.launch(filename)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.pendingExport = null
                onToast(context.getString(R.string.toast_prepare_export_failed, e.message.orEmpty()))
            } finally {
                preparingExport = false
            }
        }
    }

    fun export(packets: List<Packet>, format: ExportFormat) {
        if (packets.isEmpty()) return
        val har = format == ExportFormat.HAR
        val extension = if (har) "har" else "json"
        exportText(if (har) "HAR 1.2" else "JSON", "utap-${System.currentTimeMillis()}.$extension") {
            if (har) vm.exportHar(packets) else vm.exportJson(packets)
        }
    }

    val onDomain: (String, Boolean) -> Unit = { host, exclude ->
        val key = RequestFilter.domain(host)
        criteria = if (exclude) {
            criteria.copy(excluded = criteria.excluded + key, domains = criteria.domains - key)
        } else {
            groupByDomain = false
            criteria.copy(domains = setOf(key), excluded = criteria.excluded - key, subdomains = false)
        }
        closeDetail()
        page = 0
    }

    val colors = MaterialTheme.colorScheme

    if (showHistory) HistorySheet(
        sessions = state.historySessions, activeSessionId = state.activeHistorySession?.id,
        retention = state.historyRetention, canSaveCurrent = source.isNotEmpty(),
        onSelectRetention = vm::setHistoryRetention, onSaveCurrent = ::saveSession,
        onImportHar = { importSessionDoc.launch(importTypes) },
        onOpenSession = { session ->
            runLibraryAction(context.getString(R.string.label_open_session), { vm.openHistorySession(session.id).getOrThrow() }) {
                closeDetail()
                showHistory = false
                onToast(context.getString(R.string.toast_opened_history))
            }
        },
        onRenameSession = { session, name ->
            runLibraryAction(context.getString(R.string.label_rename_session), { vm.renameHistorySession(session.id, name) }) {
                onToast(context.getString(R.string.toast_renamed_session))
            }
        },
        onExportSessionHar = { session ->
            exportText(context.getString(R.string.label_session_har), "utap-${session.id}.har") { vm.exportHistorySessionHar(session.id).getOrThrow() }
        },
        onDeleteSession = { session ->
            runLibraryAction(context.getString(R.string.label_delete_session), { vm.deleteHistorySession(session.id) }) {
                if (session.id == state.activeHistorySession?.id) closeDetail()
                onToast(context.getString(R.string.toast_deleted_session))
            }
        },
        onClose = { showHistory = false },
    )
    if (showFavorites) FavoritesSheet(
        favorites = state.favorites,
        onInspect = { item ->
            selected = null
            inspectedFavorite = item.packet
            showFavorites = false
        },
        onReplay = { item -> showFavorites = false; replayPacket = item.packet },
        onEditMeta = { item, name, note ->
            runLibraryAction(context.getString(R.string.label_edit_favorite), { vm.updateFavoriteMeta(item.id, name, note) }) {
                onToast(context.getString(R.string.toast_updated_favorite))
            }
        },
        onDelete = { item ->
            runLibraryAction(context.getString(R.string.label_delete_favorite), { vm.deleteFavorite(item.id) }) {
                onToast(context.getString(R.string.toast_deleted_favorite))
            }
        },
        onExportJson = {
            exportText(context.getString(R.string.label_favorites_json), "utap-favorites-${System.currentTimeMillis()}.json") { vm.exportFavoritesJson() }
        },
        onImportJson = { importFavoritesDoc.launch(importTypes) },
        onClose = { showFavorites = false },
    )
    if (showBlockRules) BlockRulesSheet(
        rules = state.blockRules,
        enabled = state.blockEnabled,
        busy = state.blockBusy,
        statusText = state.blockStatus,
        targetLabel = if (target.isBlank()) "" else state.config.targetLabel.ifBlank { target },
        onToggleEnabled = vm::setBlockEnabled,
        onSaveRules = vm::saveBlockRules,
        onApplyNow = vm::applyBlockRules,
        onClearFirewall = vm::clearBlockRules,
        onClose = { showBlockRules = false },
    )
    if (showCryptoRules) CryptoRulesSheet(state.cryptoRules, vm::saveCryptoRules) { showCryptoRules = false }
    diffPair?.let { (left, right) -> PacketDiffDialog(left, right) { diffPair = null } }
    if (showHighlightRules) HighlightRulesSheet(
        rules = state.highlightRules, autoMarkRead = state.autoMarkRead,
        onToggleAutoMarkRead = vm::setAutoMarkRead,
        onSaveRules = { vm.saveHighlightRules(it); onToast(context.getString(R.string.toast_saved_highlight_rules)) },
        onClose = { showHighlightRules = false },
    )

    if (appPicker && !targetLocked) AppPicker(state.config, vm::selectApp) { appPicker = false }
    if (showLibs) AlertDialog(
        onDismissRequest = { showLibs = false },
        title = { Text(stringResource(R.string.libs_dialog_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { state.attachedLibs.forEach { Text(it) } } },
        confirmButton = { TextButton(onClick = { showLibs = false }) { Text(stringResource(R.string.action_close)) } },
    )
    replayPacket?.let { ReplayDialog(packet = it) { replayPacket = null } }
    if (composeRequest) ReplayDialog(packet = null) { composeRequest = false }
    if (showWebInspector) WebInspectorDialog(state, vm) { showWebInspector = false }

    BoxWithConstraints(Modifier.fillMaxSize().background(colors.surface).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val wide = maxWidth >= 700.dp
        val sideBySideDetail = maxWidth >= 900.dp
        val detailWidth = (maxWidth * .4f).coerceIn(360.dp, 480.dp)
        val margin = if (wide) 20.dp else 16.dp
        val packet = inspectedFavorite ?: selected?.let { id -> snapshot.firstOrNull { it.id == id } }
        Scaffold(
            containerColor = colors.surface,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!wide && (page != 3 || settingsPage == SettingsPage.HOME)) NavigationBar(
                    containerColor = colors.surfaceContainer, tonalElevation = 0.dp, windowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    destinations.forEachIndexed { i, item ->
                        NavigationBarItem(
                            selected = page == i,
                            onClick = { if (page != i) closeDetail(); page = i },
                            icon = { Icon(if (page == i) item.filled else item.outlined, null, Modifier.requiredSize(22.dp)) },
                            label = { Text(stringResource(item.nameRes), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            },
            topBar = {
                if (page != 3) TopAppBar(
                    title = {
                        if (page == 0) CaptureTarget(state.config, targetLocked, maxWidth >= 360.dp) { appPicker = true }
                        else Text("uTap", style = MaterialTheme.typography.titleLarge)
                    },
                    navigationIcon = { BrandMark() },
                    modifier = Modifier.padding(start = margin, end = margin - 8.dp),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surface),
                    actions = {
                        if (page != 0) {
                            IconButton(onClick = { composeRequest = true }) {
                                Icon(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.menu_new_okhttp), Modifier.requiredSize(22.dp))
                            }
                            IconButton(onClick = { showWebInspector = true }) {
                                BadgedBox(badge = { if (state.webInspectorRunning) Badge(containerColor = LocalUTapColors.current.success) }) {
                                    Icon(Icons.Outlined.Computer, stringResource(R.string.menu_web_inspector), Modifier.requiredSize(22.dp))
                                }
                            }
                        } else {
                            CaptureButton(state.status, vm::toggle)
                            Box {
                                var menuExpanded by remember { mutableStateOf(false) }
                                var menu by remember { mutableStateOf(CaptureMenu.MAIN) }
                                // Keep the current page composed during DropdownMenu's exit animation.
                                val dismiss = { menuExpanded = false }
                                IconButton(onClick = {
                                    menu = CaptureMenu.MAIN
                                    menuExpanded = true
                                }) {
                                    BadgedBox(badge = { if (state.webInspectorRunning) Badge(containerColor = LocalUTapColors.current.success) }) {
                                        Icon(Icons.Outlined.MoreVert, stringResource(CaptureMenu.MAIN.title))
                                    }
                                }
                                DropdownMenu(
                                    expanded = menuExpanded, onDismissRequest = dismiss,
                                    shape = MaterialTheme.shapes.large, containerColor = colors.surfaceContainerLowest,
                                ) {
                                    val current = menu
                                    if (current != CaptureMenu.MAIN) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(current.title), style = MaterialTheme.typography.titleMedium) },
                                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.menu_back)) },
                                            onClick = { menu = if (current == CaptureMenu.EXPORT) CaptureMenu.FILES else CaptureMenu.MAIN },
                                        )
                                        HorizontalDivider()
                                    }
                                    val canExport = filtered.isNotEmpty() && !preparingExport
                                    when (current) {
                                        CaptureMenu.MAIN -> {
                                            ActionMenuItem(stringResource(if (frozen == null) R.string.menu_pause_live else R.string.menu_resume_live),
                                                if (frozen == null) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                                dismiss, !inHistory && running && (source.isNotEmpty() || frozen != null), onClick = togglePause)
                                            ActionMenuItem(stringResource(if (multiSelect) R.string.menu_exit_multi else R.string.menu_multi_select),
                                                Icons.Outlined.Checklist, dismiss, filtered.isNotEmpty() || multiSelect) { multiSelect = !multiSelect }
                                            HorizontalDivider()
                                            SubmenuItem(CaptureMenu.FILES, Icons.Outlined.Folder) { menu = CaptureMenu.FILES }
                                            SubmenuItem(CaptureMenu.TOOLS, Icons.Outlined.Build) { menu = CaptureMenu.TOOLS }
                                            HorizontalDivider()
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.menu_clear_live)) },
                                                leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(20.dp)) },
                                                colors = MenuDefaults.itemColors(textColor = colors.error, leadingIconColor = colors.error),
                                                enabled = !inHistory && source.isNotEmpty(),
                                                onClick = { dismiss(); confirmClear = true },
                                            )
                                        }
                                        CaptureMenu.FILES -> {
                                            ActionMenuItem(stringResource(R.string.menu_history), Icons.Outlined.History, dismiss) { showHistory = true }
                                            ActionMenuItem(stringResource(R.string.favorites_title), Icons.Outlined.StarOutline, dismiss) { showFavorites = true }
                                            ActionMenuItem(stringResource(R.string.menu_save_session), Icons.Outlined.Save, dismiss, source.isNotEmpty()) { saveSession(null) }
                                            HorizontalDivider()
                                            ActionMenuItem(stringResource(R.string.menu_import_har_json), Icons.Outlined.FileOpen, dismiss) { importSessionDoc.launch(importTypes) }
                                            SubmenuItem(CaptureMenu.EXPORT, Icons.Outlined.FileDownload, canExport) { menu = CaptureMenu.EXPORT }
                                        }
                                        CaptureMenu.EXPORT -> {
                                            ActionMenuItem(stringResource(R.string.menu_export_har), Icons.Outlined.FileDownload, dismiss, canExport) { export(filtered, ExportFormat.HAR) }
                                            ActionMenuItem(stringResource(R.string.menu_export_json), Icons.Outlined.FileDownload, dismiss, canExport) { export(filtered, ExportFormat.JSON) }
                                        }
                                        CaptureMenu.TOOLS -> {
                                            if (onEnterPip != null) ActionMenuItem(stringResource(R.string.menu_pip), Icons.Outlined.PictureInPictureAlt, dismiss, onClick = onEnterPip)
                                            ActionMenuItem(stringResource(if (state.webInspectorRunning) R.string.menu_web_inspector_running else R.string.menu_web_inspector),
                                                Icons.Outlined.Computer, dismiss) { showWebInspector = true }
                                            if (running || state.attachedLibs.isNotEmpty()) HorizontalDivider()
                                            if (running && target.isNotBlank()) {
                                                ActionMenuItem(stringResource(R.string.menu_relaunch_target), Icons.Outlined.RestartAlt, dismiss) {
                                                    vm.relaunchTarget { result ->
                                                        onToast(if (result.isSuccess) context.getString(R.string.toast_relaunched_target)
                                                            else context.getString(R.string.toast_relaunch_failed, result.exceptionOrNull()?.message.orEmpty()))
                                                    }
                                                }
                                            }
                                            if (running && target.isBlank()) {
                                                ActionMenuItem(stringResource(R.string.menu_self_test), Icons.Outlined.NetworkCheck, dismiss) { vm.testRequest() }
                                            }
                                            if (state.attachedLibs.isNotEmpty()) {
                                                ActionMenuItem(stringResource(R.string.menu_attached_libs), Icons.Outlined.Layers, dismiss) { showLibs = true }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                )
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide) NavigationRail(containerColor = colors.surfaceContainerLow, modifier = Modifier.width(84.dp).fillMaxHeight(), windowInsets = WindowInsets(0, 0, 0, 0)) {
                    Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                        destinations.forEachIndexed { i, item ->
                            NavigationRailItem(
                                selected = page == i,
                                onClick = { if (page != i) closeDetail(); page = i },
                                icon = { Icon(if (page == i) item.filled else item.outlined, null, Modifier.requiredSize(22.dp)) },
                                label = { Text(stringResource(item.nameRes), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight().padding(top = if (wide) 12.dp else 4.dp)) {
                    AnimatedContent(page, modifier = Modifier.fillMaxSize(), transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "navigation") { current ->
                        Box(Modifier.fillMaxSize().padding(horizontal = if (current == 0) 0.dp else margin)) {
                            when (current) {
                                0 -> capturePageState.SaveableStateProvider("capture") {
                                    CaptureScreen(
                                        source = source, filtered = filtered, status = state.status, elapsed = state.elapsed,
                                        showApp = inHistory || target.isBlank(),
                                        groupByDomain = groupByDomain, onGroup = { groupByDomain = it },
                                        paused = frozen != null, onTogglePause = togglePause,
                                        wide = wide, selected = selected, onPacket = {
                                            inspectedFavorite = null
                                            selected = it.id
                                            if (state.autoMarkRead) vm.markPacketRead(it.id)
                                        },
                                        onReplay = { replayPacket = it },
                                        onCopyUrl = { copyPacket(it, false) }, onCopyCurl = { copyPacket(it, true) },
                                        onDomain = onDomain, preparingExport = preparingExport,
                                        activeHistorySession = state.activeHistorySession,
                                        onExitHistory = { closeDetail(); vm.exitHistorySession() },
                                        favorites = state.favorites, onToggleFavorite = ::toggleFavorite,
                                        highlightRules = state.highlightRules, manualHighlights = state.manualHighlights,
                                        autoMarkRead = state.autoMarkRead, readPacketIds = state.readPacketIds,
                                        onSetManualHighlight = vm::setManualHighlight,
                                        onDeletePackets = { ids ->
                                            runLibraryAction(context.getString(R.string.label_delete_requests), { vm.deletePackets(ids) }) {
                                                frozen = frozen?.filterNot { it.id in ids }
                                                if (selected?.let(ids::contains) == true) closeDetail()
                                                onToast(context.getString(R.string.toast_deleted_selected))
                                            }
                                        },
                                        onBlockDomain = { host ->
                                            vm.addBlockDomain(host).onSuccess { domain ->
                                                showBlockRules = true
                                                onToast(context.getString(R.string.toast_added_block_domain, domain))
                                            }.onFailure { onToast(it.message ?: context.getString(R.string.toast_invalid_domain)) }
                                        },
                                        onComparePackets = { left, right -> diffPair = left to right },
                                        onExportPackets = ::export, multiSelectMode = multiSelect, onMultiSelect = { multiSelect = it },
                                        criteria = criteria,
                                        onCriteria = { criteria = it },
                                    )
                                }
                                1 -> AnalyticsScreen(state, wide) { filter ->
                                    criteria = filter
                                    groupByDomain = false
                                    closeDetail()
                                    vm.exitHistorySession()
                                    page = 0
                                }
                                2 -> ToolsScreen(wide = wide)
                                else -> SettingsScreen(
                                    state, vm, updates, page = settingsPage, onPage = { settingsPage = it }, wide = wide,
                                    onOpenBlockRules = { showBlockRules = true },
                                    onOpenCryptoRules = { showCryptoRules = true },
                                    onOpenWebInspector = { showWebInspector = true },
                                    onOpenHighlightRules = { showHighlightRules = true },
                                )
                            }
                        }
                    }
                }
                if (sideBySideDetail && packet != null && page == 0) {
                    Surface(Modifier.width(detailWidth).fillMaxHeight().padding(end = 20.dp, top = 12.dp, bottom = 16.dp), color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge) {
                        PacketDetail(
                            packet, onClose = ::closeDetail, onDomain = onDomain,
                            isFavorited = isPacketFavorited(packet), onToggleFavorite = { toggleFavorite(packet) },
                            cryptoRules = state.cryptoRules,
                            onExportSingleHar = { export(listOf(it), ExportFormat.HAR) },
                            onSaveBodyBytes = saveBodyBytes,
                        )
                    }
                }
            }
        }
        if (packet != null && !sideBySideDetail && page == 0) {
            PacketDetailSheet(onDismiss = ::closeDetail) { expanded, dismiss ->
                PacketDetail(
                    packet, onClose = dismiss, onDomain = onDomain, expanded = expanded,
                    isFavorited = isPacketFavorited(packet), onToggleFavorite = { toggleFavorite(packet) },
                    cryptoRules = state.cryptoRules,
                    onExportSingleHar = { export(listOf(it), ExportFormat.HAR) },
                    onSaveBodyBytes = saveBodyBytes,
                )
            }
        }
    }
    if (confirmClear && !inHistory) AlertDialog(
        onDismissRequest = { confirmClear = false },
        icon = { Icon(Icons.Outlined.DeleteOutline, null) },
        title = { Text(stringResource(R.string.clear_dialog_title)) },
        text = { Text(stringResource(R.string.clear_dialog_body)) },
        confirmButton = { TextButton(onClick = { vm.clear(); frozen = null; closeDetail(); confirmClear = false }) { Text(stringResource(R.string.clear_dialog_confirm)) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
    if (state.message.isNotEmpty()) AlertDialog(
        onDismissRequest = vm::dismissMessage,
        title = { Text(stringResource(R.string.engine_notice_title)) },
        text = { Text(state.message.take(1800), style = MaterialTheme.typography.bodySmall) },
        confirmButton = { TextButton(onClick = vm::dismissMessage) { Text(stringResource(R.string.action_close)) } },
        dismissButton = {
            TextButton(onClick = {
                vm.dismissMessage()
                closeDetail()
                settingsPage = if (state.status == CaptureState.ERROR) SettingsPage.ADVANCED else SettingsPage.HOME
                page = 3
            }) { Text(stringResource(R.string.engine_notice_check_settings)) }
        },
    )
}
