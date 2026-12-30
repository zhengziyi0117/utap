package dev.utap

import android.app.PictureInPictureParams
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    val label = state.config.targetLabel.ifBlank { state.config.targetPackage.ifBlank { "全部应用" } }
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val running = state.status == CaptureState.RUNNING
                Box(Modifier.size(7.dp).background(if (running) LocalUTapColors.current.success else colors.outline, CircleShape)
                    .semantics { contentDescription = if (running) "抓包中" else "未在抓包" })
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${packets.size} 条", style = MaterialTheme.typography.labelSmall)
            }
            if (packets.isEmpty()) Text("等待捕获流量…", style = MaterialTheme.typography.bodySmall)
            packets.take(5).forEach { packet ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Tag(packet.status?.toString() ?: "—", statusColor(packet.status))
                    Text(packet.method, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    Text(packet.host + packet.path, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private data class Destination(val name: String, val filled: ImageVector, val outlined: ImageVector)
private val destinations = listOf(
    Destination("抓包", Icons.Filled.Radar, Icons.Outlined.Radar),
    Destination("分析", Icons.Filled.Analytics, Icons.Outlined.Analytics),
    Destination("工具", Icons.Filled.DataObject, Icons.Outlined.DataObject),
    Destination("设置", Icons.Filled.Tune, Icons.Outlined.Tune),
)

@Composable private fun BrandMark() {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.requiredSize(34.dp).clip(RoundedCornerShape(10.dp)).background(colors.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_utap_mark), null, Modifier.requiredSize(22.dp), tint = colors.onPrimaryContainer)
    }
}

@Composable private fun TargetAppPill(config: CaptureConfig, locked: Boolean, onPick: () -> Unit) {
    val label = if (config.targetPackage.isBlank()) "全部应用" else config.targetLabel.ifBlank { config.targetPackage }
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onPick, enabled = !locked, shape = CircleShape, color = colors.surfaceContainerHigh,
        modifier = Modifier.semantics { contentDescription = "抓包目标，$label" },
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (config.targetPackage.isBlank()) Icon(Icons.Outlined.Apps, null, Modifier.size(22.dp))
            else AppAvatar(label, 22.dp, config.targetPackage)
            Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!locked) Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable private fun CaptureFab(state: UiState, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (state.status) {
        CaptureState.STARTING -> colors.secondaryContainer to colors.onSecondaryContainer
        CaptureState.RUNNING -> colors.errorContainer to colors.onErrorContainer
        else -> colors.primaryContainer to colors.onPrimaryContainer
    }
    ExtendedFloatingActionButton(
        onClick = onClick, modifier = modifier, containerColor = container, contentColor = content,
        icon = {
            when (state.status) {
                CaptureState.STARTING -> CircularProgressIndicator(Modifier.size(18.dp), color = content, strokeWidth = 2.dp)
                CaptureState.RUNNING -> Icon(Icons.Outlined.Stop, "停止抓包")
                else -> Icon(Icons.Outlined.PlayArrow, null)
            }
        },
        text = {
            val label = when (state.status) {
                CaptureState.STARTING -> "挂载中"
                CaptureState.RUNNING -> "%02d:%02d · ${state.packets.size} 条".format(state.elapsed / 60, state.elapsed % 60)
                else -> "开始抓包"
            }
            Text(label, maxLines = 1)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun UTapApp(state: UiState, vm: CaptureViewModel, onEnterPip: (() -> Unit)?) {
    var page by key("fourDestinations") { rememberSaveable { mutableIntStateOf(0) } }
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
    var multiSelectTrigger by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    var composeRequest by rememberSaveable { mutableStateOf(false) }
    var replayPacket by remember { mutableStateOf<Packet?>(null) }
    var appPicker by rememberSaveable { mutableStateOf(false) }
    var showLibs by remember { mutableStateOf(false) }
    var showWebInspector by remember { mutableStateOf(false) }
    var criteria by rememberSaveable(stateSaver = RequestFilterSaver) { mutableStateOf(RequestFilter()) }
    var preparingExport by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    val clipboard = LocalClipboard.current
    val running = state.status == CaptureState.RUNNING
    val targetLocked = running || state.status == CaptureState.STARTING
    val target = state.config.targetPackage
    var frozen by remember { mutableStateOf<List<Packet>?>(null) }
    LaunchedEffect(state.packets.isEmpty()) { if (state.packets.isEmpty()) frozen = null }
    val inHistory = state.activeHistorySession != null
    LaunchedEffect(inHistory) { if (inHistory) frozen = null }
    val snapshot = if (inHistory) state.historyPackets else (frozen ?: state.packets)
    val source = remember(snapshot, target, state.targetUid, inHistory) { if (inHistory) snapshot else state.packetsForTarget(snapshot) }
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
                    onToast("未捕获完整 URL")
                    return@launch
                }
                val value = if (asCurl) withContext(Dispatchers.Default) { PacketActions.curl(packet) } else url
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, value)))
                onToast("已复制 $label")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onToast("复制失败：${e.localizedMessage.orEmpty()}")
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
                onToast("${action}失败：${e.localizedMessage ?: "未知错误"}")
            }
        }
    }

    fun saveSession(name: String?) {
        runLibraryAction("保存会话", { vm.saveCurrentSession(name, source).getOrThrow() }) {
            onToast("已保存 ${it.packetCount} 条请求")
        }
    }

    fun isPacketFavorited(p: Packet) = state.favorites.any {
        it.packetId == p.id || it.packet.id == p.id || (p.nativeUuid.isNotBlank() && it.packet.nativeUuid == p.nativeUuid)
    }

    fun toggleFavorite(p: Packet) {
        runLibraryAction("更新收藏", { vm.toggleFavorite(p) }) { added ->
            onToast(if (added) "已收藏请求" else "已取消收藏")
        }
    }

    fun readDocument(uri: Uri): String = context.contentResolver.openInputStream(uri)
        ?.bufferedReader()?.use { it.readText() } ?: error("无法读取文件")

    val importSessionDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runLibraryAction("导入会话", {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                }
            }.getOrNull()?.takeIf(String::isNotBlank) ?: "导入会话"
            vm.importPacketsFromText(readDocument(uri), name).getOrThrow()
        }) { meta ->
            showHistory = false
            closeDetail()
            onToast("已导入 ${meta.packetCount} 条请求")
        }
    }
    val importFavoritesDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runLibraryAction("导入收藏", { vm.importFavoritesJson(readDocument(uri)).getOrThrow() }) { count ->
            onToast("已导入 $count 条收藏")
        }
    }
    val importTypes = arrayOf("application/json", "application/octet-stream", "*/*")

    val exportDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val export = vm.pendingExport
        vm.pendingExport = null
        if (uri != null && export == null) onToast("导出内容已失效，请重试")
        if (uri != null && export != null) scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri) ?: error("无法写入文件")
                    stream.bufferedWriter().use { it.write(export.contents) }
                }
            }
            onToast(if (result.isSuccess) "${export.label} 已导出" else "导出失败：${result.exceptionOrNull()?.message}")
        }
    }

    val saveBinaryDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val export = vm.pendingBinaryExport
        vm.pendingBinaryExport = null
        if (uri != null) {
            if (export == null) onToast("导出内容已失效，请重试")
            else runLibraryAction("保存文件", {
                val stream = context.contentResolver.openOutputStream(uri) ?: error("无法写入文件")
                stream.use { it.write(export.bytes) }
            }) { onToast("${export.label} 已保存") }
        }
    }
    val saveBodyBytes: (String, String, ByteArray) -> Unit = { suggestedName, _, bytes ->
        vm.pendingBinaryExport = PendingBinaryExport(suggestedName, bytes)
        try {
            saveBinaryDoc.launch(suggestedName)
        } catch (e: android.content.ActivityNotFoundException) {
            vm.pendingBinaryExport = null
            onToast("无法打开文件选择器")
        }
    }

    fun exportText(label: String, filename: String, producer: suspend () -> String) {
        if (preparingExport || vm.pendingExport != null) {
            onToast("正在导出，请稍候")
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
                onToast("准备导出失败：${e.message}")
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
            runLibraryAction("打开会话", { vm.openHistorySession(session.id).getOrThrow() }) {
                closeDetail()
                showHistory = false
                onToast("已打开历史会话")
            }
        },
        onRenameSession = { session, name ->
            runLibraryAction("重命名会话", { vm.renameHistorySession(session.id, name) }) { onToast("已更新会话名称") }
        },
        onExportSessionHar = { session ->
            exportText("会话 HAR", "utap-${session.id}.har") { vm.exportHistorySessionHar(session.id).getOrThrow() }
        },
        onDeleteSession = { session ->
            runLibraryAction("删除会话", { vm.deleteHistorySession(session.id) }) {
                if (session.id == state.activeHistorySession?.id) closeDetail()
                onToast("已删除历史会话")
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
            runLibraryAction("编辑收藏", { vm.updateFavoriteMeta(item.id, name, note) }) { onToast("已更新收藏") }
        },
        onDelete = { item ->
            runLibraryAction("删除收藏", { vm.deleteFavorite(item.id) }) { onToast("已删除收藏") }
        },
        onExportJson = {
            exportText("收藏夹 JSON", "utap-favorites-${System.currentTimeMillis()}.json") { vm.exportFavoritesJson() }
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
        onSaveRules = { vm.saveHighlightRules(it); onToast("已保存高亮规则") },
        onClose = { showHighlightRules = false },
    )

    if (appPicker && !targetLocked) AppPicker(state.config, vm::selectApp) { appPicker = false }
    if (showLibs) AlertDialog(
        onDismissRequest = { showLibs = false },
        title = { Text("已挂载 TLS 库") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { state.attachedLibs.forEach { Text(it) } } },
        confirmButton = { TextButton(onClick = { showLibs = false }) { Text("关闭") } },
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
                if (!wide) NavigationBar(containerColor = colors.surfaceContainer, tonalElevation = 0.dp, windowInsets = WindowInsets(0, 0, 0, 0)) {
                    destinations.forEachIndexed { i, item ->
                        NavigationBarItem(
                            selected = page == i,
                            onClick = { if (page != i) closeDetail(); page = i },
                            icon = { Icon(if (page == i) item.filled else item.outlined, null, Modifier.requiredSize(22.dp)) },
                            label = { Text(item.name, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }
            },
            floatingActionButton = {
                if (page == 0) CaptureFab(
                    state, Modifier.padding(end = if (sideBySideDetail && packet != null) detailWidth else 0.dp), vm::toggle,
                )
            },
            topBar = {
                TopAppBar(
                    title = {
                        if (page == 0) TargetAppPill(state.config, targetLocked) { appPicker = true }
                        else Text("uTap", style = MaterialTheme.typography.titleLarge)
                    },
                    navigationIcon = { BrandMark() },
                    modifier = Modifier.padding(horizontal = margin - 4.dp),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surface),
                    actions = {
                        if (page != 0) IconButton(onClick = { composeRequest = true }) {
                            Icon(Icons.AutoMirrored.Outlined.Send, "新建 OkHttp 请求", Modifier.requiredSize(22.dp))
                        }
                        if (page == 0) IconButton(onClick = { showHistory = true }) {
                            BadgedBox(badge = { if (inHistory) Badge() }) { Icon(Icons.Outlined.History, "历史会话") }
                        }
                        IconButton(onClick = { showWebInspector = true }) {
                            BadgedBox(badge = {
                                if (state.webInspectorRunning) Badge(containerColor = LocalUTapColors.current.success)
                            }) {
                                Icon(
                                    Icons.Outlined.Computer,
                                    if (state.webInspectorRunning) "电脑大屏协同，运行中" else "电脑大屏协同",
                                    Modifier.requiredSize(22.dp),
                                )
                            }
                        }
                        if (page == 0) Box {
                            var overflow by remember { mutableStateOf(false) }
                            val dismiss = { overflow = false }
                            IconButton(onClick = { overflow = true }) {
                                Icon(Icons.Outlined.MoreVert, "更多抓包操作")
                            }
                            DropdownMenu(expanded = overflow, onDismissRequest = dismiss) {
                                if (onEnterPip != null) ActionMenuItem("悬浮小窗 (画中画)",
                                    Icons.Outlined.PictureInPictureAlt, dismiss, onClick = onEnterPip)
                                ActionMenuItem("历史会话 (${state.historySessions.size})", Icons.Outlined.History, dismiss) { showHistory = true }
                                ActionMenuItem("保存当前会话", Icons.Outlined.Save, dismiss, source.isNotEmpty()) { saveSession(null) }
                                ActionMenuItem("导入 HAR / JSON", Icons.Outlined.FileOpen, dismiss) { importSessionDoc.launch(importTypes) }
                                ActionMenuItem("收藏夹 (${state.favorites.size})", Icons.Outlined.StarOutline, dismiss) { showFavorites = true }
                                ActionMenuItem("高亮与已读规则", Icons.Outlined.Tune, dismiss) { showHighlightRules = true }
                                ActionMenuItem("自动解密规则 (${state.cryptoRules.count { it.enabled }})", Icons.Outlined.EnhancedEncryption, dismiss) { showCryptoRules = true }
                                ActionMenuItem("域名拦截 (${state.blockRules.count { it.enabled }})", Icons.Outlined.GppBad, dismiss) { showBlockRules = true }
                                ActionMenuItem("多选批量操作", Icons.Outlined.Checklist, dismiss, filtered.isNotEmpty()) { multiSelectTrigger++ }
                                HorizontalDivider()
                                ActionMenuItem("新建 OkHttp 请求", Icons.AutoMirrored.Outlined.Send, dismiss) { composeRequest = true }
                                if (running && target.isNotBlank()) {
                                    ActionMenuItem("冷重启目标应用", Icons.Outlined.RestartAlt, dismiss) {
                                        vm.relaunchTarget { result ->
                                            onToast(if (result.isSuccess) "已冷重启目标应用" else "重启失败：${result.exceptionOrNull()?.message}")
                                        }
                                    }
                                }
                                if (running && target.isBlank()) {
                                    ActionMenuItem("发送自检请求", Icons.Outlined.NetworkCheck, dismiss) { vm.testRequest() }
                                }
                                if (state.attachedLibs.isNotEmpty()) {
                                    ActionMenuItem("查看已挂载 TLS 库", Icons.Outlined.Layers, dismiss) { showLibs = true }
                                }
                                HorizontalDivider()
                                ActionMenuItem(if (frozen == null) "暂停实时显示" else "恢复实时显示",
                                    if (frozen == null) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, dismiss, enabled = !inHistory, onClick = togglePause)
                                val canExport = filtered.isNotEmpty() && !preparingExport
                                ActionMenuItem("导出 HAR 1.2", Icons.Outlined.FileDownload, dismiss, canExport) { export(filtered, ExportFormat.HAR) }
                                ActionMenuItem("导出 JSON", Icons.Outlined.FileDownload, dismiss, canExport) { export(filtered, ExportFormat.JSON) }
                                ActionMenuItem("清空实时记录", Icons.Outlined.DeleteOutline, dismiss, !inHistory && source.isNotEmpty()) { confirmClear = true }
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
                                label = { Text(item.name, style = MaterialTheme.typography.labelMedium) },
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
                                        source = source, filtered = filtered, captureActive = targetLocked,
                                        paused = frozen != null, onTogglePause = togglePause,
                                        wide = wide, selected = selected, onPacket = {
                                            inspectedFavorite = null
                                            selected = it.id
                                            if (state.autoMarkRead) vm.markPacketRead(it.id)
                                        },
                                        onReplay = { replayPacket = it },
                                        onCopyUrl = { copyPacket(it, false) }, onCopyCurl = { copyPacket(it, true) },
                                        onDomain = onDomain, onExport = { export(filtered, it) }, preparingExport = preparingExport,
                                        onClear = { confirmClear = true },
                                        activeHistorySession = state.activeHistorySession,
                                        onExitHistory = { closeDetail(); vm.exitHistorySession() },
                                        favorites = state.favorites, onToggleFavorite = ::toggleFavorite,
                                        highlightRules = state.highlightRules, manualHighlights = state.manualHighlights,
                                        autoMarkRead = state.autoMarkRead, readPacketIds = state.readPacketIds,
                                        onSetManualHighlight = vm::setManualHighlight,
                                        onDeletePackets = { ids ->
                                            runLibraryAction("删除请求", { vm.deletePackets(ids) }) {
                                                frozen = frozen?.filterNot { it.id in ids }
                                                if (selected?.let(ids::contains) == true) closeDetail()
                                                onToast("已删除所选请求")
                                            }
                                        },
                                        onBlockDomain = { host ->
                                            vm.addBlockDomain(host).onSuccess { domain ->
                                                showBlockRules = true
                                                onToast("已添加拦截域名：$domain")
                                            }.onFailure { onToast(it.message ?: "无效域名") }
                                        },
                                        onComparePackets = { left, right -> diffPair = left to right },
                                        onExportPackets = ::export, multiSelectTrigger = multiSelectTrigger,
                                        criteria = criteria,
                                        onCriteria = { criteria = it },
                                    )
                                }
                                1 -> AnalyticsScreen(state, wide) { filter ->
                                    criteria = filter
                                    closeDetail()
                                    vm.exitHistorySession()
                                    page = 0
                                }
                                2 -> ToolsScreen(wide = wide)
                                else -> SettingsScreen(
                                    state, vm, wide = wide,
                                    onOpenBlockRules = { showBlockRules = true },
                                    onOpenCryptoRules = { showCryptoRules = true },
                                    onOpenWebInspector = { showWebInspector = true },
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
            ModalBottomSheet(
                onDismissRequest = ::closeDetail,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = colors.surfaceContainerLow,
            ) {
                Box(Modifier.fillMaxWidth().fillMaxHeight(.92f)) {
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
    if (confirmClear && !inHistory) AlertDialog(
        onDismissRequest = { confirmClear = false },
        icon = { Icon(Icons.Outlined.DeleteOutline, null) },
        title = { Text("清空当前记录？") },
        text = { Text("需要保留的数据可先导出 HAR 或 JSON。清空后，正在运行的抓包会继续收集新记录。") },
        confirmButton = { TextButton(onClick = { vm.clear(); frozen = null; closeDetail(); confirmClear = false }) { Text("清空记录") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
    if (state.message.isNotEmpty()) AlertDialog(
        onDismissRequest = vm::dismissMessage,
        title = { Text("抓包引擎提示") },
        text = { Text(state.message.take(1800), style = MaterialTheme.typography.bodySmall) },
        confirmButton = { TextButton(onClick = vm::dismissMessage) { Text("关闭") } },
        dismissButton = { TextButton(onClick = { vm.dismissMessage(); closeDetail(); page = 3 }) { Text("检查设置") } },
    )
}
