package dev.utap

import android.os.Bundle
import androidx.activity.ComponentActivity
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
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
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            val state by vm.state.collectAsStateWithLifecycle()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !state.dark
                    isAppearanceLightNavigationBars = !state.dark
                }
            }
            UTapTheme(state.dark) { UTapApp(state, vm) }
        }
    }
}

private data class Destination(val name: String, val icon: ImageVector)
private val destinations = listOf(
    Destination("抓包", Icons.Outlined.Radar),
    Destination("流量", Icons.Outlined.BarChart),
    Destination("应用", Icons.Outlined.Apps),
    Destination("工具", Icons.Outlined.DataObject),
    Destination("设置", Icons.Outlined.Tune),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun UTapApp(state: UiState, vm: CaptureViewModel) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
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

    if (showWebInspector) WebInspectorDialog(state, vm) { showWebInspector = false }

    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val wide = maxWidth >= 700.dp
        val expanded = maxWidth >= 1200.dp
        val packet = state.packets.firstOrNull { it.id == selected }
        Scaffold(
            containerColor = colors.background,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!wide) NavigationBar(containerColor = colors.background, tonalElevation = 0.dp, windowInsets = WindowInsets(0, 0, 0, 0)) {
                    destinations.forEachIndexed { i, item ->
                        NavigationBarItem(
                            selected = page == i,
                            onClick = { page = i },
                            icon = { Icon(item.icon, item.name, Modifier.size(22.dp)) },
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
                    Box(Modifier.size(30.dp).background(colors.primary, RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Sensors, null, Modifier.size(18.dp), tint = colors.onPrimary)
                    }
                    Text("uTap", style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, letterSpacing = (-.5).sp), modifier = Modifier.weight(1f))
                    if (preparingExport) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Box {
                        IconButton(onClick = { showWebInspector = true }) {
                            Icon(Icons.Outlined.Computer, "电脑大屏协同", Modifier.size(21.dp), tint = if (state.webInspectorRunning) Green else colors.onSurfaceVariant)
                        }
                        if (state.webInspectorRunning) {
                            Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(8.dp).background(Green, CircleShape))
                        }
                    }
                    IconButton(onClick = { about = true }) {
                        Icon(Icons.AutoMirrored.Outlined.HelpOutline, "使用说明", Modifier.size(21.dp), tint = colors.onSurfaceVariant)
                    }
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide) NavigationRail(containerColor = colors.background, modifier = Modifier.width(84.dp).fillMaxHeight().padding(top = 16.dp), windowInsets = WindowInsets(0, 0, 0, 0)) {
                    destinations.forEachIndexed { i, item ->
                        NavigationRailItem(
                            selected = page == i,
                            onClick = { page = i },
                            icon = { Icon(item.icon, item.name, Modifier.size(22.dp)) },
                            label = { Text(item.name, style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.padding(bottom = 14.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    SmallLabel("v0.5.0", Modifier.padding(bottom = 20.dp))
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
                            1 -> TrafficScreen(state) { host -> onDomain(host, false) }
                            2 -> AppsScreen(state) { appName ->
                                criteria = RequestFilter(query = appName, area = SearchArea.URL)
                                page = 0
                            }
                            3 -> ToolsScreen()
                            else -> SettingsScreen(state, vm) { showWebInspector = true }
                        }
                    }
                }
                if (expanded && packet != null && page == 0) {
                    Surface(Modifier.width(420.dp).fillMaxHeight().padding(end = 20.dp, top = 12.dp, bottom = 16.dp), shape = RoundedCornerShape(22.dp)) {
                        PacketDetail(packet, onClose = { selected = null }, onDomain = onDomain)
                    }
                }
            }
        }
        if (packet != null && (!expanded || page != 0)) {
            ModalBottomSheet(
                onDismissRequest = { selected = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = colors.surface,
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
        icon = { Icon(Icons.Outlined.Sensors, null) },
        title = { Text("开始使用 uTap 0.5") },
        text = { Text("1. 选择目标应用并点击「开始」，探针就绪后将自动冷重启并打开目标应用，确保 HTTP/2 连接完整解码。\n2. 点顶部电脑图标可开启「电脑大屏协同」，在电脑浏览器实时分析、复制 cURL 或导出标准 HAR 1.2。\n3. 报文详情支持顶部一键复制 cURL 与编辑重发（Replay）。") },
        confirmButton = { TextButton(onClick = { about = false }) { Text("知道了") } },
    )
    if (state.message.isNotEmpty()) AlertDialog(
        onDismissRequest = vm::dismissMessage,
        title = { Text("抓包引擎提示") },
        text = { Text(state.message.take(1800), style = MaterialTheme.typography.bodySmall) },
        confirmButton = { TextButton(onClick = vm::dismissMessage) { Text("关闭") } },
        dismissButton = { TextButton(onClick = { vm.dismissMessage(); page = 4 }) { Text("检查设置") } },
    )
}
