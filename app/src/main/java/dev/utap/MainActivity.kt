package dev.utap

import android.content.ClipData
import android.graphics.Color.TRANSPARENT
import android.os.Bundle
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            UTapTheme(dark = isDark, dynamicColor = state.dynamicColor) { UTapApp(state, vm) }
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
@Composable private fun UTapApp(state: UiState, vm: CaptureViewModel) {
    var page by key("fourDestinations") { rememberSaveable { mutableIntStateOf(0) } }
    val capturePageState = rememberSaveableStateHolder()
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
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
    val snapshot = frozen ?: state.packets
    val source = remember(snapshot, target) { state.packetsForTarget(snapshot) }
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

    fun export(format: ExportFormat) {
        if (preparingExport || vm.pendingExport != null || filtered.isEmpty()) return
        val packets = filtered
        preparingExport = true
        scope.launch {
            try {
                val contents = withContext(Dispatchers.Default) {
                    when (format) {
                        ExportFormat.HAR -> vm.exportHar(packets)
                        ExportFormat.JSON -> vm.exportJson(packets)
                    }
                }
                vm.pendingExport = PendingExport(if (format == ExportFormat.HAR) "HAR 1.2" else "JSON", contents)
                val extension = if (format == ExportFormat.HAR) "har" else "json"
                exportDoc.launch("utap-${System.currentTimeMillis()}.$extension")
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

    val onDomain: (String, Boolean) -> Unit = { host, exclude ->
        val key = RequestFilter.domain(host)
        criteria = if (exclude) {
            criteria.copy(excluded = criteria.excluded + key, domains = criteria.domains - key)
        } else {
            criteria.copy(domains = setOf(key), excluded = criteria.excluded - key, subdomains = false)
        }
        selected = null
        page = 0
    }

    val colors = MaterialTheme.colorScheme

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
        val packet = selected?.let { id -> snapshot.firstOrNull { it.id == id } }
        Scaffold(
            containerColor = colors.surface,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!wide) NavigationBar(containerColor = colors.surfaceContainer, tonalElevation = 0.dp, windowInsets = WindowInsets(0, 0, 0, 0)) {
                    destinations.forEachIndexed { i, item ->
                        NavigationBarItem(
                            selected = page == i,
                            onClick = { if (page != i) selected = null; page = i },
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
                                    if (frozen == null) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, dismiss, onClick = togglePause)
                                val canExport = filtered.isNotEmpty() && !preparingExport
                                ActionMenuItem("导出 HAR 1.2", Icons.Outlined.FileDownload, dismiss, canExport) { export(ExportFormat.HAR) }
                                ActionMenuItem("导出 JSON", Icons.Outlined.FileDownload, dismiss, canExport) { export(ExportFormat.JSON) }
                                ActionMenuItem("清空记录", Icons.Outlined.DeleteOutline, dismiss, source.isNotEmpty()) { confirmClear = true }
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
                                onClick = { if (page != i) selected = null; page = i },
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
                                        wide = wide, selected = selected, onPacket = { selected = it.id },
                                        onReplay = { replayPacket = it },
                                        onCopyUrl = { copyPacket(it, false) }, onCopyCurl = { copyPacket(it, true) },
                                        onDomain = onDomain, onExport = ::export, preparingExport = preparingExport,
                                        onClear = { confirmClear = true },
                                        criteria = criteria,
                                        onCriteria = { criteria = it },
                                    )
                                }
                                1 -> AnalyticsScreen(state, wide) { filter ->
                                    criteria = filter
                                    selected = null
                                    page = 0
                                }
                                2 -> ToolsScreen(wide = wide)
                                else -> SettingsScreen(state, vm, wide = wide) { showWebInspector = true }
                            }
                        }
                    }
                }
                if (sideBySideDetail && packet != null && page == 0) {
                    Surface(Modifier.width(detailWidth).fillMaxHeight().padding(end = 20.dp, top = 12.dp, bottom = 16.dp), color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge) {
                        PacketDetail(packet, onClose = { selected = null }, onDomain = onDomain)
                    }
                }
            }
        }
        if (packet != null && !sideBySideDetail && page == 0) {
            ModalBottomSheet(
                onDismissRequest = { selected = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = colors.surfaceContainerLow,
            ) {
                Box(Modifier.fillMaxWidth().fillMaxHeight(.92f)) {
                    PacketDetail(packet, onClose = { selected = null }, onDomain = onDomain)
                }
            }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        icon = { Icon(Icons.Outlined.DeleteOutline, null) },
        title = { Text("清空当前记录？") },
        text = { Text("需要保留的数据可先导出 HAR 或 JSON。清空后，正在运行的抓包会继续收集新记录。") },
        confirmButton = { TextButton(onClick = { vm.clear(); frozen = null; selected = null; confirmClear = false }) { Text("清空记录") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
    if (state.message.isNotEmpty()) AlertDialog(
        onDismissRequest = vm::dismissMessage,
        title = { Text("抓包引擎提示") },
        text = { Text(state.message.take(1800), style = MaterialTheme.typography.bodySmall) },
        confirmButton = { TextButton(onClick = vm::dismissMessage) { Text("关闭") } },
        dismissButton = { TextButton(onClick = { vm.dismissMessage(); selected = null; page = 3 }) { Text("检查设置") } },
    )
}
