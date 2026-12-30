package dev.utap.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.utap.R
import dev.utap.*
import dev.utap.data.*

internal enum class SettingsPage(@get:StringRes val title: Int) {
    HOME(R.string.nav_settings), APPEARANCE(R.string.settings_appearance),
    CAPTURE(R.string.settings_ui_capture), HISTORY(R.string.menu_history),
    RULES(R.string.settings_ui_rules), ADVANCED(R.string.settings_ui_advanced),
    ENGINE(R.string.engine_title), LOGS(R.string.engine_logs),
    UPDATES(R.string.settings_ui_updates),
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
                    SettingsLink(Icons.Outlined.Palette, SettingsPage.APPEARANCE.title, stringResource(state.themeMode.labelRes())) { onPage(SettingsPage.APPEARANCE) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.Radar, SettingsPage.CAPTURE.title) { onPage(SettingsPage.CAPTURE) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.History, SettingsPage.HISTORY.title, stringResource(state.historyRetention.labelRes())) { onPage(SettingsPage.HISTORY) }
                }
                SettingsCard {
                    SettingsLink(Icons.Outlined.Shield, SettingsPage.RULES.title) { onPage(SettingsPage.RULES) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.Computer, R.string.inspector_title,
                        if (state.webInspectorRunning) stringResource(R.string.settings_inspector_running, state.webInspectorPort) else stringResource(R.string.settings_inspector_idle),
                        onClick = onOpenWebInspector)
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.Tune, SettingsPage.ADVANCED.title,
                        if (state.status == CaptureState.ERROR) stringResource(R.string.settings_ui_engine_error) else "") { onPage(SettingsPage.ADVANCED) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.SystemUpdate, SettingsPage.UPDATES.title,
                        if (updates.available != null) stringResource(R.string.settings_ui_update_available) else "v${BuildConfig.VERSION_NAME}") { onPage(SettingsPage.UPDATES) }
                }
                TextButton(onClick = { help = true }) {
                    Icon(Icons.AutoMirrored.Outlined.HelpOutline, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.settings_help))
                }
            }
            SettingsPage.UPDATES -> UpdateSettings(updates, locked)
            SettingsPage.APPEARANCE -> AppearanceSettings(state, vm)
            SettingsPage.CAPTURE -> {
                Text(stringResource(R.string.settings_ui_during_capture), color = colors.primary, style = MaterialTheme.typography.titleSmall)
                SettingsCard {
                    SettingsSwitch(stringResource(R.string.settings_auto_relaunch), state.autoLaunchTarget, vm::setAutoLaunchTarget)
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant.copy(alpha = .5f))
                    SettingsSwitch(stringResource(R.string.settings_auto_pip), state.autoPipWhileCapturing, vm::setAutoPipWhileCapturing)
                }
                Text(stringResource(R.string.settings_ui_notifications), color = colors.primary, style = MaterialTheme.typography.titleSmall)
                SettingsCard { LiveNotificationSettings() }
            }
            SettingsPage.HISTORY -> SettingsCard {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.settings_auto_retention), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HistoryRetention.entries.forEach { retention ->
                            FilterChip(state.historyRetention == retention, { vm.setHistoryRetention(retention) },
                                { Text(stringResource(retention.labelRes())) })
                        }
                    }
                }
                SettingsSwitch(stringResource(R.string.settings_auto_mark_read), state.autoMarkRead, vm::setAutoMarkRead)
            }
            SettingsPage.RULES -> SettingsCard {
                SettingsLink(Icons.Outlined.FormatColorText, R.string.menu_highlight_rules,
                    subtitle = stringResource(R.string.settings_crypto_summary, state.highlightRules.count { it.enabled }, state.highlightRules.size),
                    onClick = onOpenHighlightRules)
                if (onOpenCryptoRules != null) SettingsLink(Icons.Outlined.EnhancedEncryption, R.string.settings_crypto_title,
                    subtitle = stringResource(R.string.settings_crypto_summary, state.cryptoRules.count { it.enabled }, state.cryptoRules.size),
                    onClick = onOpenCryptoRules)
                if (onOpenBlockRules != null) SettingsLink(Icons.Outlined.GppBad, R.string.settings_block_title,
                    subtitle = stringResource(R.string.settings_block_summary,
                        stringResource(if (state.blockEnabled) R.string.settings_block_active else R.string.settings_block_inactive),
                        state.blockRules.count { it.enabled }),
                    onClick = onOpenBlockRules)
            }
            SettingsPage.ADVANCED -> {
                if (state.status == CaptureState.ERROR) {
                    Text(stringResource(R.string.settings_ui_engine_warning), color = colors.error)
                } else SmallLabel(stringResource(R.string.settings_ui_advanced_hint))
                SettingsCard {
                    SettingsLink(Icons.Outlined.Tune, SettingsPage.ENGINE.title, subtitle = stringResource(R.string.settings_ui_engine_details)) { onPage(SettingsPage.ENGINE) }
                    SettingsDivider()
                    SettingsLink(Icons.Outlined.Description, SettingsPage.LOGS.title, subtitle = stringResource(R.string.settings_ui_log_details)) { onPage(SettingsPage.LOGS) }
                }
                OutlinedButton(onClick = { vm.inspect(); onPage(SettingsPage.LOGS) }, enabled = !locked) {
                    Icon(Icons.Outlined.NetworkCheck, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.engine_inspect))
                }
            }
            SettingsPage.ENGINE -> EngineSettings(state, vm, locked)
            SettingsPage.LOGS -> {
                if (state.diagnostic.isBlank() && state.logTail.isBlank()) SmallLabel(stringResource(R.string.settings_ui_logs_empty))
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
        title = { Text(stringResource(R.string.settings_help)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.settings_ui_guide_capture))
                Text(stringResource(R.string.settings_ui_guide_details))
                SmallLabel(stringResource(R.string.help_p3))
            }
        },
        confirmButton = { TextButton(onClick = { help = false }) { Text(stringResource(R.string.action_got_it)) } },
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
                if (!home) IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.settings_ui_back)) }
                PageHeading(stringResource(page.title), compact = !home)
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
    icon: ImageVector, @StringRes label: Int, value: String = "", subtitle: String = "", onClick: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)) {
        val stacked = maxWidth < 328.dp || LocalDensity.current.fontScale > 1.15f
        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                if (subtitle.isNotEmpty()) SmallLabel(subtitle)
                if (stacked && value.isNotEmpty()) SmallLabel(value)
            }
            if (!stacked && value.isNotEmpty()) SmallLabel(value, Modifier.widthIn(max = 126.dp))
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
            Text(stringResource(R.string.settings_ui_channel), style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                UpdateChannel.entries.forEachIndexed { index, channel ->
                    SegmentedButton(
                        selected = updates.channel == channel, onClick = { updates.changeChannel(channel) },
                        enabled = !updates.busy, shape = SegmentedButtonDefaults.itemShape(index, UpdateChannel.entries.size),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text(stringResource(channel.label)) }
                }
            }
            SmallLabel(stringResource(if (updates.channel == UpdateChannel.PREVIEW) R.string.settings_ui_preview_hint
                else R.string.settings_ui_stable_hint))
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        SettingsSwitch(stringResource(R.string.settings_ui_auto_update), updates.automatic, updates::changeAutomatic)
        SmallLabel(stringResource(R.string.settings_ui_auto_update_hint),
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
    }
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.settings_ui_current_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.titleMedium)
            val release = updates.available
            val progress = updates.progress
            if (release != null) {
                Text(stringResource(R.string.settings_ui_new_version, release.version, release.size / 1048576.0))
            }
            val error = updates.errorText
            when {
                !error.isNullOrBlank() -> SmallLabel(error)
                updates.upToDate -> SmallLabel(stringResource(R.string.update_no_new_release))
                updates.apk != null -> SmallLabel(stringResource(R.string.update_verified))
            }
            if (locked) SmallLabel(stringResource(R.string.settings_ui_stop_before_update))
            if (progress != null) {
                LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                SmallLabel(stringResource(R.string.settings_ui_progress, progress))
            } else {
                if (release != null && !updates.checking) {
                    if (updates.apk == null) {
                        Button(onClick = updates::download, enabled = !locked) { Text(stringResource(R.string.settings_ui_download)) }
                    } else {
                        if (!context.packageManager.canRequestPackageInstalls()) SmallLabel(stringResource(R.string.settings_ui_install_hint))
                        Button(onClick = {
                            if (context.packageManager.canRequestPackageInstalls()) updates.install(context)
                            else try {
                                permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
                            } catch (_: Exception) {
                                Toast.makeText(context, R.string.settings_ui_install_permission, Toast.LENGTH_LONG).show()
                            }
                        }, enabled = !locked) { Text(stringResource(R.string.settings_ui_install)) }
                    }
                }
                OutlinedButton(onClick = { updates.check() }, enabled = !updates.busy && !locked) {
                    Text(stringResource(if (updates.checking) R.string.settings_ui_checking else R.string.settings_ui_check))
                }
            }
        }
    }
}

@Composable private fun AppearanceSettings(state: UiState, vm: CaptureViewModel) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val supported = supportsDynamicColor()
    var showLanguageDialog by remember { mutableStateOf(false) }
    val monetLabel = stringResource(R.string.settings_monet)
    val amoledLabel = stringResource(R.string.settings_amoled)
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.settings_appearance), style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ThemeMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = state.themeMode == mode, onClick = { vm.setThemeMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text(stringResource(mode.labelRes()), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { showLanguageDialog = true },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.titleSmall)
                    SmallLabel(state.appLanguage.displayName())
                }
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(monetLabel, style = MaterialTheme.typography.titleSmall)
                    SmallLabel(stringResource(if (supported) R.string.settings_monet_on else R.string.settings_monet_off))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    listOf(colors.primary, colors.secondary, colors.tertiary, colors.primaryContainer).forEach { swatch ->
                        Spacer(Modifier.requiredSize(8.dp).background(swatch, CircleShape))
                    }
                }
                Switch(
                    checked = state.dynamicColor && supported, onCheckedChange = vm::setDynamicColor, enabled = supported,
                    modifier = Modifier.semantics { contentDescription = monetLabel },
                )
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(amoledLabel, style = MaterialTheme.typography.titleSmall)
                    SmallLabel(stringResource(R.string.settings_amoled_desc))
                }
                Switch(checked = state.amoledBlack, onCheckedChange = vm::setAmoledBlack,
                    modifier = Modifier.semantics { contentDescription = amoledLabel })
            }
        }
    }
    if (showLanguageDialog) AlertDialog(
        onDismissRequest = { showLanguageDialog = false },
        title = { Text(stringResource(R.string.settings_language_dialog_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AppLanguage.entries.forEach { lang ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(state.appLanguage == lang, role = Role.RadioButton) {
                            showLanguageDialog = false
                            if (lang != state.appLanguage) {
                                vm.setAppLanguage(lang, AppLocaleManager.findActivity(context))
                            }
                        }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = state.appLanguage == lang, onClick = null)
                        Text(lang.displayName(), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { showLanguageDialog = false }) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable private fun LiveNotificationSettings() {
    val context = LocalContext.current
    var canPostPromoted by remember(context) { mutableStateOf<Boolean?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canPostPromoted = CaptureLiveIsland.canPostPromoted(context)
    }
    val subtitle = stringResource(when (canPostPromoted) {
        true -> R.string.settings_live_granted
        false -> R.string.settings_live_denied
        null -> if (Build.VERSION.SDK_INT < 36) R.string.settings_live_legacy else R.string.settings_live_unknown
    })
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.settings_live_title), style = MaterialTheme.typography.titleSmall)
            SmallLabel(subtitle)
        }
        OutlinedButton(onClick = { CaptureLiveIsland.openLiveNotificationSettings(context) }) { Text(stringResource(R.string.action_go_settings)) }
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
    SmallLabel(if (locked) stringResource(R.string.settings_ui_locked) else "eCapture v2.11.0 · Root")
    EngineField(stringResource(R.string.engine_binary_path), config.binary, !locked, { update(config.copy(binary = it)) })
    EngineField(stringResource(R.string.engine_library_path), config.library, !locked, { update(config.copy(library = it)) })
    EngineField(stringResource(R.string.engine_ssl_version), config.sslVersion, !locked, { update(config.copy(sslVersion = it)) })
    EngineField(stringResource(R.string.engine_pid), config.pid, !locked, { update(config.copy(pid = it)) }, KeyboardType.Number)
    Button(onClick = { vm.saveConfig(config); saved = true }, enabled = !locked) { Text(stringResource(if (saved) R.string.action_saved else R.string.engine_save_config)) }
}
