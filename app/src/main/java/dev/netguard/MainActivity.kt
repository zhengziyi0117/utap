package dev.netguard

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.view.WindowCompat
import dev.netguard.data.*
import dev.netguard.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val vm by viewModels<CaptureViewModel>()
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if(android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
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
            NetGuardTheme(state.dark) { NetGuardApp(state, vm) }
        }
    }
}

private data class Destination(val name: String, val icon: ImageVector)
private val destinations = listOf(Destination("抓包", Icons.Outlined.Radar), Destination("流量", Icons.Outlined.BarChart), Destination("应用", Icons.Outlined.Apps), Destination("工具", Icons.Outlined.DataObject), Destination("设置", Icons.Outlined.Tune))

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun NetGuardApp(state: UiState, vm: CaptureViewModel) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    var appFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    var criteria by rememberSaveable(stateSaver=RequestFilterSaver) {mutableStateOf(RequestFilter())}
    var preparingExport by remember {mutableStateOf(false)}
    var exportSnapshot by remember { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri != null) scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(exportSnapshot) } ?: error("无法写入文件") } }
            snackbar.showSnackbar(if(result.isSuccess) "抓包记录已导出" else "导出失败：${result.exceptionOrNull()?.message}")
            exportSnapshot = ""
        } else exportSnapshot=""
    }
    val onDomain: (String,Boolean)->Unit = {host,exclude ->
        val key=RequestFilter.domain(host)
        criteria=if(exclude) criteria.copy(excluded=criteria.excluded+key,domains=criteria.domains-key) else RequestFilter(domains=setOf(key))
        selected=null;appFilter=null;page=0
    }
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(state.message) {
        if(state.message.isNotEmpty()) { about = false }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val wide = maxWidth >= 700.dp
        val expanded = maxWidth >= 1200.dp
        val packet = state.packets.firstOrNull { it.id == selected }
        Scaffold(
            containerColor = colors.background,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if(!wide) NavigationBar(containerColor = colors.background, tonalElevation = 0.dp, windowInsets = WindowInsets(0,0,0,0)) {
                    destinations.forEachIndexed { i, item -> NavigationBarItem(selected = page == i, onClick = { page = i; appFilter = null }, icon = { Icon(item.icon, item.name, Modifier.size(23.dp)) }, label = { Text(item.name, style = MaterialTheme.typography.labelMedium) }) }
                }
            },
            topBar = {
                Row(Modifier.fillMaxWidth().padding(start = if(wide) 24.dp else 20.dp, end = 14.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(34.dp).background(colors.primary, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Shield, null, Modifier.size(21.dp), tint = colors.onPrimary) }
                    Text("NetGuard", style = MaterialTheme.typography.titleLarge.copy(fontSize = 23.sp, letterSpacing = (-.7).sp), modifier = Modifier.weight(1f))
                    if(preparingExport) CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
                    Tag("eCapture · Root")
                    IconButton(onClick = { about = true }) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, "使用说明", Modifier.size(21.dp), tint = colors.onSurfaceVariant) }
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if(wide) NavigationRail(containerColor = colors.background, modifier = Modifier.width(88.dp).fillMaxHeight().padding(top = 21.dp), windowInsets = WindowInsets(0,0,0,0)) {
                    destinations.forEachIndexed { i, item -> NavigationRailItem(selected = page == i, onClick = { page = i; appFilter = null }, icon = { Icon(item.icon, item.name, Modifier.size(23.dp)) }, label = { Text(item.name, style = MaterialTheme.typography.labelMedium) }, modifier = Modifier.padding(bottom = 18.dp)) }
                    Spacer(Modifier.weight(1f))
                    SmallLabel("v0.4.0", Modifier.padding(bottom = 24.dp))
                }
                Box(Modifier.weight(1f).fillMaxHeight().padding(start = if(wide) 16.dp else 20.dp, end = if(wide) 32.dp else 20.dp, top = if(wide) 25.dp else 18.dp)) {
                    AnimatedContent(page, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "navigation") { current ->
                        when(current) {
                            0 -> CaptureScreen(state, vm, wide, selected, { selected = it.id }, {
                                packets -> if(!preparingExport) {
                                    preparingExport=true
                                    scope.launch {
                                        try {exportSnapshot=withContext(Dispatchers.Default) {vm.exportJson(packets)};export.launch("netguard-${System.currentTimeMillis()}.json")}
                                        catch(e: Exception) {snackbar.showSnackbar("准备导出失败：${e.message}")}
                                        finally {preparingExport=false}
                                    }
                                }
                            }, { confirmClear = true },criteria,{criteria=it})
                            1 -> TrafficScreen(state)
                            2 -> AppsScreen(state) { appFilter = it }
                            3 -> ToolsScreen()
                            else -> SettingsScreen(state, vm)
                        }
                    }
                }
                if(expanded && packet != null && page == 0) Surface(Modifier.width(380.dp).fillMaxHeight().padding(end = 20.dp, top = 20.dp, bottom = 20.dp), shape = RoundedCornerShape(24.dp)) { PacketDetail(packet,onClose={selected=null},onDomain=onDomain) }
            }
        }
        if(packet != null && (!expanded || page != 0)) ModalBottomSheet(onDismissRequest = { selected = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = colors.surface) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(.9f)) { PacketDetail(packet,onClose={selected=null},onDomain=onDomain) }
        }
        appFilter?.let { name ->
            ModalBottomSheet(onDismissRequest = { appFilter = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = colors.surface) {
                LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.8f)) {
                    item { Text("$name 的记录", Modifier.padding(24.dp), style = MaterialTheme.typography.titleLarge) }
                    items(state.packets.filter { it.app == name }, key = { it.id }) { p -> PacketRow(p, false, false) { appFilter = null; selected = p.id } }
                }
            }
        }
    }
    if(confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, icon = { Icon(Icons.Outlined.DeleteOutline, null) }, title = { Text("清空当前记录？") }, text = { Text("需要保留的数据可以先导出。清空后，正在运行的抓包会继续收集新记录。") }, confirmButton = { TextButton(onClick = { vm.clear(); selected = null; confirmClear = false }) { Text("清空记录") } }, dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
    if(about) AlertDialog(onDismissRequest = { about = false }, icon = { Icon(Icons.Outlined.Shield, null) }, title = { Text("开始使用 NetGuard") }, text = { Text("内置 eCapture v2.11.0。授权 Root 后点击开始抓包，可切换到其他应用产生流量，抓包在前台服务中持续运行。\n\n点击发送测试请求会真实访问 example.com；记录只来自 eBPF 事件。可在抓包页选择目标应用。自动扫描 APK 与已加载的独立 TLS 库；HTTP/2 按连接解码，解析工具只在本机处理数据。") }, confirmButton = { TextButton(onClick = { about = false }) { Text("知道了") } })
    if(state.message.isNotEmpty()) AlertDialog(onDismissRequest = vm::dismissMessage, title = { Text("抓包引擎提示") }, text = { Text(state.message.take(1800), style = MaterialTheme.typography.bodySmall) }, confirmButton = { TextButton(onClick = vm::dismissMessage) { Text("关闭") } }, dismissButton = { TextButton(onClick = { vm.dismissMessage(); page = 4 }) { Text("检查设置") } })
}
