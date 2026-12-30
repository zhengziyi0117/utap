package dev.utap.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.utap.*
import dev.utap.data.*

internal enum class SettingsPage(val title: String) {
    HOME("设置"), APPEARANCE("外观"), CAPTURE("抓包与通知"), HISTORY("历史记录"),
    RULES("规则管理"), ADVANCED("高级设置"), ENGINE("引擎配置"), LOGS("引擎日志"),
    UPDATES("版本更新"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun SettingsScreen(
    state: UiState,
    vm: CaptureViewModel,
    updates: UpdateViewModel,
    page: SettingsPage,
    onPage: (SettingsPage) -> Unit,
    wide: Boolean = false,
    onOpenCryptoRules: (() -> Unit)? = null,
    onOpenBlockRules: (() -> Unit)? = null,
    onOpenWebInspector: () -> Unit,
    onOpenHighlightRules: () -> Unit,
) {
    var help by rememberSaveable { mutableStateOf(false) }
    val back = {
        onPage(when (page) {
            SettingsPage.ENGINE, SettingsPage.LOGS -> SettingsPage.ADVANCED
            else -> SettingsPage.HOME
        })
    }
    BackHandler(enabled = page != SettingsPage.HOME, onBack = back)
    val locked = state.status == CaptureState.RUNNING || state.status == CaptureState.STARTING
    val colors = MaterialTheme.colorScheme
    SettingsLayout(page, wide, back) {
        when (page) {
            SettingsPage.HOME -> {
                SettingsCard {
                    SettingsLink(Icons.Outlined.Palette, "外观", state.themeMode.label) { onPage(SettingsPage.APPEARANCE) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.Radar, "抓包与通知") { onPage(SettingsPage.CAPTURE) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.History, "历史记录", state.historyRetention.label) { onPage(SettingsPage.HISTORY) }
                }
                SettingsCard {
                    SettingsLink(Icons.Outlined.Shield, "规则管理") { onPage(SettingsPage.RULES) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.Computer, "电脑协同",
                        if (state.webInspectorRunning) "运行中 · 端口 ${state.webInspectorPort}" else "未开启",
                        onClick = onOpenWebInspector)
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.Tune, "高级设置",
                        if (state.status == CaptureState.ERROR) "引擎异常" else "") { onPage(SettingsPage.ADVANCED) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.SystemUpdate, "版本更新",
                        if (updates.available != null) "有新版本" else "v${BuildConfig.VERSION_NAME}") { onPage(SettingsPage.UPDATES) }
                }
                TextButton(onClick = { help = true }) {
                    Icon(Icons.AutoMirrored.Outlined.HelpOutline, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("使用说明")
                }
            }
            SettingsPage.UPDATES -> UpdateSettings(updates, locked)
            SettingsPage.APPEARANCE -> AppearanceSettings(state, vm)
            SettingsPage.CAPTURE -> {
                Text("抓包时", color = colors.primary, style = MaterialTheme.typography.titleSmall)
                SettingsCard {
                    SettingsSwitch("自动冷重启目标应用", state.autoLaunchTarget, vm::setAutoLaunchTarget)
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant.copy(alpha = .5f))
                    SettingsSwitch("切到后台时开启画中画", state.autoPipWhileCapturing, vm::setAutoPipWhileCapturing)
                }
                Text("通知", color = colors.primary, style = MaterialTheme.typography.titleSmall)
                SettingsCard { LiveNotificationSettings() }
            }
            SettingsPage.HISTORY -> SettingsCard {
                Column(Modifier.padding(16.dp)) {
                    Text("自动保留历史", style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HistoryRetention.entries.forEach { retention ->
                            FilterChip(state.historyRetention == retention, { vm.setHistoryRetention(retention) },
                                { Text(retention.label) })
                        }
                    }
                }
                SettingsSwitch("查看后自动标记已读", state.autoMarkRead, vm::setAutoMarkRead)
            }
            SettingsPage.RULES -> SettingsCard {
                SettingsLink(Icons.Outlined.FormatColorText, "高亮与已读规则",
                    subtitle = "已启用 ${state.highlightRules.count { it.enabled }} / ${state.highlightRules.size} 条",
                    onClick = onOpenHighlightRules)
                if (onOpenCryptoRules != null) SettingsLink(Icons.Outlined.EnhancedEncryption, "自动解密规则 (AES)",
                    subtitle = "已启用 ${state.cryptoRules.count { it.enabled }} / ${state.cryptoRules.size} 条",
                    onClick = onOpenCryptoRules)
                if (onOpenBlockRules != null) SettingsLink(Icons.Outlined.GppBad, "域名拦截屏蔽 (Root)",
                    subtitle = "${if (state.blockEnabled) "生效中" else "未启用"} · ${state.blockRules.count { it.enabled }} 条规则",
                    onClick = onOpenBlockRules)
            }
            SettingsPage.ADVANCED -> {
                if (state.status == CaptureState.ERROR) {
                    Text("抓包引擎异常，请检查配置与日志", color = colors.error)
                } else SmallLabel("一般情况下无需修改")
                SettingsCard {
                    SettingsLink(Icons.Outlined.Tune, "引擎配置", subtitle = "二进制路径、TLS 库、PID") { onPage(SettingsPage.ENGINE) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.Description, "引擎日志", subtitle = "排查启动与挂载问题") { onPage(SettingsPage.LOGS) }
                }
                OutlinedButton(onClick = { vm.inspect(); onPage(SettingsPage.LOGS) }, enabled = !locked) {
                    Icon(Icons.Outlined.NetworkCheck, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("检查设备")
                }
            }
            SettingsPage.ENGINE -> EngineSettings(state, vm, locked)
            SettingsPage.LOGS -> {
                if (state.diagnostic.isBlank() && state.logTail.isBlank()) SmallLabel("暂无检查结果或引擎日志")
                listOf(state.diagnostic, state.logTail.takeLast(10000)).forEach { text ->
                    if (text.isNotBlank()) SelectionContainer {
                        Text(text, Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(12.dp)).padding(12.dp),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
                    }
                }
            }
        }
    }
    if (help) AlertDialog(
        onDismissRequest = { help = false },
        title = { Text("使用说明") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("在抓包页选择应用并开始抓包。需要冷重启目标应用时，在右上角菜单中打开「抓包工具」。自动冷重启默认关闭。")
                Text("点记录查看请求、响应和原始字节。在「工具」中打开 HTTP 构造器可新建请求。")
                SmallLabel("实时抓包支持 HTTP/1 和 HTTP/2，暂不覆盖 QUIC / HTTP/3 与隐藏符号的静态 TLS 库。")
            }
        },
        confirmButton = { TextButton(onClick = { help = false }) { Text("知道了") } },
    )
}

@Composable private fun SettingsLayout(
    page: SettingsPage, wide: Boolean, back: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    val home = page == SettingsPage.HOME
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val pane = if (wide) Modifier.widthIn(max = 640.dp) else Modifier
        Column(pane.fillMaxSize()) {
            Row(Modifier.heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!home) IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
                PageHeading(page.title, compact = !home)
            }
            key(page) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(color = if (colors.surface.luminance() > .5f) colors.surfaceContainerLowest else colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable private fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(start = 50.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
}

@Composable private fun SettingsLink(
    icon: ImageVector, label: String, value: String = "", subtitle: String = "", onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 58.dp).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) SmallLabel(subtitle)
        }
        if (value.isNotEmpty()) SmallLabel(value, Modifier.widthIn(max = 126.dp))
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun SettingsSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, onCheckedChange = null)
    }
}

@Composable private fun UpdateSettings(updates: UpdateViewModel, locked: Boolean) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (!locked && context.packageManager.canRequestPackageInstalls()) updates.install(context)
    }
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("更新渠道", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                UpdateChannel.entries.forEachIndexed { index, channel ->
                    SegmentedButton(
                        selected = updates.channel == channel, onClick = { updates.changeChannel(channel) },
                        enabled = !updates.busy, shape = SegmentedButtonDefaults.itemShape(index, UpdateChannel.entries.size),
                    ) { Text(channel.label) }
                }
            }
            SmallLabel(if (updates.channel == UpdateChannel.PREVIEW) "接收预览版和更新的正式版，预览功能可能不稳定。"
                else "只接收正式版，切换渠道不会降级。")
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        SettingsSwitch("自动检查更新", updates.automatic, updates::changeAutomatic)
        SmallLabel("未抓包时回到前台，每 24 小时通过 GitHub 检查一次。下载和安装前会征求确认。",
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
    }
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("当前版本 v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
            val release = updates.available
            val progress = updates.progress
            if (release != null) {
                Text("新版本 v${release.version} · %.1f MB".format(release.size / 1048576.0))
            }
            if (updates.message.isNotBlank()) SmallLabel(updates.message)
            if (locked) SmallLabel("请先停止抓包再更新")
            if (progress != null) {
                LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                SmallLabel("正在下载 $progress%")
            } else {
                if (release != null && !updates.checking) {
                    if (updates.apk == null) {
                        Button(onClick = updates::download, enabled = !locked) { Text("下载更新") }
                    } else {
                        if (!context.packageManager.canRequestPackageInstalls()) SmallLabel("首次安装需在系统设置中允许来自 uTap 的应用。")
                        Button(onClick = {
                            if (context.packageManager.canRequestPackageInstalls()) updates.install(context)
                            else try {
                                permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                            } catch (_: Exception) {
                                Toast.makeText(context, "请在系统设置中允许 uTap 安装应用", Toast.LENGTH_LONG).show()
                            }
                        }, enabled = !locked) { Text("安装更新") }
                    }
                }
                OutlinedButton(onClick = { updates.check() }, enabled = !updates.busy && !locked) {
                    Text(if (updates.checking) "正在检查…" else "检查更新")
                }
            }
        }
    }
}

@Composable private fun AppearanceSettings(state: UiState, vm: CaptureViewModel) {
    val colors = MaterialTheme.colorScheme
    val supported = supportsDynamicColor()
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("外观模式", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ThemeMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = state.themeMode == mode, onClick = { vm.setThemeMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text(mode.label, maxLines = 1) }
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("莫奈动态取色", style = MaterialTheme.typography.titleSmall)
                    SmallLabel(if (supported) "跟随系统壁纸配色" else "需要 Android 12+")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    listOf(colors.primary, colors.secondary, colors.tertiary, colors.primaryContainer).forEach { swatch ->
                        Spacer(Modifier.requiredSize(8.dp).background(swatch, CircleShape))
                    }
                }
                Switch(
                    checked = state.dynamicColor && supported, onCheckedChange = vm::setDynamicColor, enabled = supported,
                    modifier = Modifier.semantics { contentDescription = "莫奈动态取色" },
                )
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("AMOLED 纯黑模式", style = MaterialTheme.typography.titleSmall)
                    SmallLabel("深色模式下使用纯黑背景")
                }
                Switch(checked = state.amoledBlack, onCheckedChange = vm::setAmoledBlack,
                    modifier = Modifier.semantics { contentDescription = "AMOLED 纯黑模式" })
            }
        }
    }
}

@Composable private fun LiveNotificationSettings() {
    val context = LocalContext.current
    var canPostPromoted by remember(context) { mutableStateOf<Boolean?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canPostPromoted = CaptureLiveIsland.canPostPromoted(context)
    }
    val subtitle = when (canPostPromoted) {
        true -> "已授权 Android 实况通知 · 抓包时自动上岛"
        false -> "需在系统设置中开启「实时更新」权限"
        null -> if (Build.VERSION.SDK_INT < 36) "已接入实况通知参数（视系统桌面支持）" else "暂无法读取实况通知授权状态"
    }
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("实况通知 / 灵动岛", style = MaterialTheme.typography.titleSmall)
            SmallLabel(subtitle)
        }
        OutlinedButton(onClick = { CaptureLiveIsland.openLiveNotificationSettings(context) }) { Text("去设置") }
    }
}

@Composable private fun EngineField(
    label: String, value: String, enabled: Boolean, onChange: (String) -> Unit, keyboard: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(label) }, shape = RoundedCornerShape(12.dp), textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard))
}

@Composable private fun EngineSettings(state: UiState, vm: CaptureViewModel, locked: Boolean) {
    var config by remember(state.config) { mutableStateOf(state.config) }
    var saved by remember { mutableStateOf(false) }
    val update: (CaptureConfig) -> Unit = { config = it; saved = false }
    SmallLabel(if (locked) "抓包期间无法修改，请先停止抓包" else "eCapture v2.11.0 · Root")
    EngineField("二进制路径", config.binary, !locked, { update(config.copy(binary = it)) })
    EngineField("TLS 动态库路径", config.library, !locked, { update(config.copy(library = it)) })
    EngineField("SSL 版本标识（可选）", config.sslVersion, !locked, { update(config.copy(sslVersion = it)) })
    EngineField("目标进程 PID（可选）", config.pid, !locked, { update(config.copy(pid = it)) }, KeyboardType.Number)
    Button(onClick = { vm.saveConfig(config); saved = true }, enabled = !locked) { Text(if (saved) "已保存" else "保存配置") }
}
