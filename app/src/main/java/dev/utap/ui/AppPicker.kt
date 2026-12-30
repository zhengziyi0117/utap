@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.utap.ui

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.utap.R
import dev.utap.data.CaptureConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private data class InstalledApp(val packageName: String, val label: String, val system: Boolean)

@Composable
fun AppPicker(config: CaptureConfig, onSelect: (String, String) -> Unit, onClose: () -> Unit) {
    val context=LocalContext.current
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var error by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        runCatching { withContext(Dispatchers.IO) {
            val pm=context.packageManager
            @Suppress("DEPRECATION")
            val visible=pm.getInstalledApplications(0)
            // Some rooted ROMs / app-list isolation layers expose only this app to broad
            // PackageManager queries. Direct metadata lookup still works for known packages.
            val restricted=visible.size<=1
            val candidates=if(!restricted) visible else {
                val process=ProcessBuilder("su","-c","cmd package list packages -U").redirectErrorStream(true).start()
                val output=StringBuilder()
                val reader=Thread {process.inputStream.bufferedReader().useLines { lines -> lines.forEach {if(output.length<1_000_000) output.appendLine(it)} }}.apply {start()}
                try {
                    check(process.waitFor(15,TimeUnit.SECONDS)) { context.getString(R.string.app_picker_root_timeout) };reader.join(1000)
                    check(process.exitValue()==0) { context.getString(R.string.app_picker_root_failed) }
                    val names=output.lineSequence().filter {it.startsWith("package:")}.map {it.substringAfter("package:").substringBefore(' ').trim()}.filter {it.isNotEmpty()}.toList()
                    check(names.isNotEmpty()) { context.getString(R.string.app_picker_empty_list) }
                    names.mapNotNull {pkg -> runCatching {pm.getApplicationInfo(pkg,0)}.getOrNull()}
                } finally {process.destroy()}
            }
            candidates.filter {pm.checkPermission(Manifest.permission.INTERNET,it.packageName)==PackageManager.PERMISSION_GRANTED}
                .map {a -> InstalledApp(a.packageName,pm.getApplicationLabel(a).toString(),a.flags and ApplicationInfo.FLAG_SYSTEM!=0)}
                .distinctBy {it.packageName}.sortedWith(compareBy<InstalledApp> {it.system}.thenBy {it.label.lowercase()})
        } }.onSuccess { apps=it }.onFailure { error=it.message ?: context.getString(R.string.app_picker_read_failed) }
    }
    val colors = MaterialTheme.colorScheme
    val filtered = remember(apps, query) {
        apps.orEmpty().filter { it.label.contains(query, true) || it.packageName.contains(query, true) }
    }
    fun select(packageName: String, label: String) {
        onSelect(packageName, label)
        onClose()
    }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.app_picker_title), style = MaterialTheme.typography.titleLarge)
                if (apps != null) {
                    Surface(shape = CircleShape, color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer) {
                        Text("${filtered.size}", Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            PickerSearchField(query, { query = it }, stringResource(R.string.app_picker_search))
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.fillMaxWidth().weight(1f).selectableGroup(), contentPadding = PaddingValues(bottom = 16.dp)) {
                item {
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = config.targetPackage.isBlank(), role = Role.RadioButton,
                            onClick = { select("", "") },
                        ).heightIn(min = 60.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Apps, null, tint = colors.primary)
                        }
                        Text(stringResource(R.string.common_all_apps), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        RadioButton(selected = config.targetPackage.isBlank(), onClick = null)
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                }
                when {
                    error.isNotBlank() -> item { Text(error, Modifier.padding(vertical = 16.dp), color = colors.error) }
                    apps == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    filtered.isEmpty() -> item { SmallLabel(stringResource(R.string.app_picker_empty), Modifier.padding(vertical = 16.dp)) }
                }
                items(filtered, key = { it.packageName }) { app ->
                    val selected = config.targetPackage == app.packageName
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = selected, role = Role.RadioButton, onClick = { select(app.packageName, app.label) },
                        ).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AppAvatar(app.label, 38.dp, app.packageName)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(app.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            SmallLabel(app.packageName, maxLines = 1)
                        }
                        RadioButton(selected = selected, onClick = null)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PickerSearchField(
    query: String,
    onChange: (String) -> Unit,
    hint: String,
    action: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = CircleShape, color = colors.surfaceContainerHigh) {
        BasicTextField(
            value = query, onValueChange = onChange, singleLine = true,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint },
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            decorationBox = { input ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(start = 16.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) SmallLabel(hint, maxLines = 1)
                        input()
                    }
                    action()
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onChange("") }, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Outlined.Close, stringResource(R.string.action_clear_search_alt), Modifier.size(18.dp))
                        }
                    }
                }
            },
        )
    }
}
