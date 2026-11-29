package dev.utap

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
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.utap.data.*
import dev.utap.ui.*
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
    Box(Modifier.size(36.dp).background(colors.primaryContainer, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_utap_mark), null, Modifier.size(24.dp), tint = colors.onPrimaryContainer)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun UTapApp(state: UiState, vm: CaptureViewModel) {
    var page by key("fourDestinations") { rememberSaveable { mutableIntStateOf(0) } }
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var composeRequest by rememberSaveable { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    var showWebInspector by remember { mutableStateOf(false) }
    var criteria by rememberSaveable(stateSaver = RequestFilterSaver) { mutableStateOf(RequestFilter()) }
    var preparingExport by remember { mutableStateOf(false) }
    var exportSnapshot by remember { mutableStateOf("") }
    var exportLabel by remember { mutableStateOf("抓包记录") }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    val exportDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(exportSnapshot) } ?: error("无法写入文件")
                }
            }
            snackbar.showSnackbar(if (result.isSuccess) "$exportLabel 已导出" else "导出失败：${result.exceptionOrNull()?.message}")
            exportSnapshot = ""
        } else exportSnapshot = ""
    }

    val onDomain: (String, Boolean) -> Unit = { host, exclude ->
        val key = RequestFilter.domain(host)
        criteria = if (exclude) criteria.copy(excluded = criteria.excluded + key, domains = criteria.domains - key) else RequestFilter(domains = setOf(key))
        selected = null; page = 0
    }

    val colors = MaterialTheme.colorScheme
    LaunchedEffect(state.message) {
        if (state.message.isNotEmpty()) { about = false }
    }

    if (composeRequest) ReplayDialog(packet = null) { composeRequest = false }
    if (showWebInspector) WebInspectorDialog(state, vm) { showWebInspector = false }

    BoxWithConstraints(Modifier.fillMaxSize().background(colors.surface).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val wide = maxWidth >= 700.dp
        val detailWidth = (maxWidth * .4f).coerceIn(280.dp, 480.dp)
        val packet = state.packets.firstOrNull { it.id == selected }
        Scaffold(
            containerColor = colors.surface,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!wide) NavigationBar(containerColor = colors.surfaceContainer, tonalElevation = 0.dp, windowInsets = WindowInsets(0, 0, 0, 0)) {
                    destinations.forEachIndexed { i, item ->
                        NavigationBarItem(
                            selected = page == i,
                            onClick = { if (page != i) selected = null; page = i },
                            icon = { Icon(if (page == i) item.filled else item.outlined, null, Modifier.size(22.dp)) },
                            label = { Text(item.name, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }
            },
            topBar = {
                Row(
                    Modifier.fillMaxWidth().padding(start = if (wide) 24.dp else 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BrandMark()
                    Text("uTap", style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, letterSpacing = (-.5).sp), modifier = Modifier.weight(1f))
                    if (preparingExport) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    IconButton(onClick = { composeRequest = true }) {
                        Icon(Icons.AutoMirrored.Outlined.Send, "新建 OkHttp 请求", tint = colors.onSurfaceVariant)
                    }
                    Box {
                        IconButton(onClick = { showWebInspector = true }) {
                            Icon(Icons.Outlined.Computer, if (state.webInspectorRunning) "电脑大屏协同，运行中" else "电脑大屏协同", Modifier.size(21.dp), tint = if (state.webInspectorRunning) LocalUTapColors.current.success else colors.onSurfaceVariant)
                        }
                        if (state.webInspectorRunning) {
                            Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(8.dp).background(LocalUTapColors.current.success, CircleShape))
                        }
                    }
                    IconButton(onClick = { about = true }) {
                        Icon(Icons.AutoMirrored.Outlined.HelpOutline, "使用说明", Modifier.size(21.dp), tint = colors.onSurfaceVariant)
                    }
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide) NavigationRail(containerColor = colors.surfaceContainerLow, modifier = Modifier.width(84.dp).fillMaxHeight(), windowInsets = WindowInsets(0, 0, 0, 0)) {
                    Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                        destinations.forEachIndexed { i, item ->
                            NavigationRailItem(
                                selected = page == i,
                                onClick = { if (page != i) selected = null; page = i },
                                icon = { Icon(if (page == i) item.filled else item.outlined, null, Modifier.size(22.dp)) },
                                label = { Text(item.name, style = MaterialTheme.typography.labelMedium) },
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                        SmallLabel("v${BuildConfig.VERSION_NAME}", Modifier.padding(vertical = 12.dp))
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight().padding(start = if (wide) 12.dp else 14.dp, end = if (wide) 24.dp else 14.dp, top = if (wide) 12.dp else 4.dp)) {
                    AnimatedContent(page, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "navigation") { current ->
                        when (current) {
                            0 -> CaptureScreen(
                                state = state,
                                vm = vm,
                                wide = wide,
                                selected = selected,
                                onPacket = { selected = it.id },
                                onExport = { packets, format ->
                                    if (!preparingExport) {
                                        preparingExport = true
                                        scope.launch {
                                            try {
                                                val ts = System.currentTimeMillis()
                                                when (format) {
                                                    ExportFormat.HAR -> {
                                                        exportLabel = "HAR 1.2"
                                                        exportSnapshot = withContext(Dispatchers.Default) { vm.exportHar(packets) }
                                                        exportDoc.launch("utap-$ts.har")
                                                    }
                                                    ExportFormat.JSON -> {
                                                        exportLabel = "JSON"
                                                        exportSnapshot = withContext(Dispatchers.Default) { vm.exportJson(packets) }
                                                        exportDoc.launch("utap-$ts.json")
                                                    }
                                                }
                                            } catch (e: Exception) {
                                                snackbar.showSnackbar("准备导出失败：${e.message}")
                                            } finally {
                                                preparingExport = false
                                            }
                                        }
                                    }
                                },
                                onClear = { confirmClear = true },
                                onToast = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                                criteria = criteria,
                                onCriteria = { criteria = it },
                            )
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
                if (wide && packet != null && page == 0) {
                    Surface(Modifier.width(detailWidth).fillMaxHeight().padding(end = 20.dp, top = 12.dp, bottom = 16.dp), color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge) {
                        PacketDetail(packet, onClose = { selected = null }, onDomain = onDomain)
                    }
                }
            }
        }
        if (packet != null && !wide && page == 0) {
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
        confirmButton = { TextButton(onClick = { vm.clear(); selected = null; confirmClear = false }) { Text("清空记录") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
    if (about) AlertDialog(
        onDismissRequest = { about = false },
        icon = { BrandMark() },
        title = { Text("开始使用 uTap ${BuildConfig.VERSION_NAME}") },
        text = { Text("1. 选择目标应用并点击「开始」，探针就绪后将自动冷重启并打开目标应用，确保 HTTP/2 连接完整解码。\n2. 点顶部电脑图标可开启「电脑大屏协同」，在电脑浏览器实时分析、复制 cURL 或导出标准 HAR 1.2。\n3. 在报文详情点「重发」可编辑原请求。点顶栏发送图标可新建 OkHttp 请求。") },
        confirmButton = { TextButton(onClick = { about = false }) { Text("知道了") } },
    )
    if (state.message.isNotEmpty()) AlertDialog(
        onDismissRequest = vm::dismissMessage,
        title = { Text("抓包引擎提示") },
        text = { Text(state.message.take(1800), style = MaterialTheme.typography.bodySmall) },
        confirmButton = { TextButton(onClick = vm::dismissMessage) { Text("关闭") } },
        dismissButton = { TextButton(onClick = { vm.dismissMessage(); selected = null; page = 3 }) { Text("检查设置") } },
    )
}
