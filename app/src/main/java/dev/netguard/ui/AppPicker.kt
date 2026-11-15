package dev.netguard.ui

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.netguard.data.CaptureConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private data class InstalledApp(val packageName: String,val label: String,val uid: Int,val system: Boolean)
@Composable fun AppPicker(config: CaptureConfig,onSelect: (String,String) -> Unit,onClose: () -> Unit) {
    val context=LocalContext.current
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var viaRoot by remember { mutableStateOf(false) }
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
                    check(process.waitFor(15,TimeUnit.SECONDS)) {"Root 读取应用列表超时"};reader.join(1000)
                    check(process.exitValue()==0) {"Root 应用列表读取失败"}
                    val names=output.lineSequence().filter {it.startsWith("package:")}.map {it.substringAfter("package:").substringBefore(' ').trim()}.filter {it.isNotEmpty()}.toList()
                    check(names.isNotEmpty()) {"系统未返回已安装应用"}
                    names.mapNotNull {pkg -> runCatching {pm.getApplicationInfo(pkg,0)}.getOrNull()}
                } finally {process.destroy()}
            }
            val found=candidates.filter {pm.checkPermission(Manifest.permission.INTERNET,it.packageName)==PackageManager.PERMISSION_GRANTED}
                .map {a -> InstalledApp(a.packageName,pm.getApplicationLabel(a).toString(),a.uid,a.flags and ApplicationInfo.FLAG_SYSTEM!=0)}
                .distinctBy {it.packageName}.sortedWith(compareBy<InstalledApp> {it.system}.thenBy {it.label.lowercase()})
            found to restricted
        } }.onSuccess { apps=it.first;viaRoot=it.second }.onFailure { error=it.message ?: "无法读取应用列表" }
    }
    Dialog(onDismissRequest=onClose) {
        Surface(shape=MaterialTheme.shapes.extraLarge,modifier=Modifier.widthIn(max=560.dp).fillMaxWidth().fillMaxHeight(.85f)) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("选择抓包应用",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    IconButton(onClick=onClose) { Icon(Icons.Outlined.Close,"关闭应用选择") }
                }
                SmallLabel("按应用 UID 捕获，包含该 UID 的主进程和子进程。")
                OutlinedTextField(query,{query=it},Modifier.fillMaxWidth().padding(vertical=12.dp),singleLine=true,placeholder={Text("搜索应用名或包名")},leadingIcon={Icon(Icons.Outlined.Search,null)})
                ListItem(headlineContent={Text("全部应用")},supportingContent={Text("捕获已挂载 TLS 库的应用")},leadingContent={RadioButton(config.targetPackage.isBlank(),{onSelect("","");onClose()})},modifier=Modifier.fillMaxWidth(),trailingContent={TextButton(onClick={onSelect("","");onClose()}) {Text("选择")}})
                HorizontalDivider()
                if(apps==null && error.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
                val filtered=apps.orEmpty().filter { query.isBlank() || "${it.label} ${it.packageName}".contains(query,true) }
                if(apps!=null) SmallLabel("${filtered.size} 个匹配应用${if(viaRoot) " · 已通过 Root 读取" else ""}",Modifier.padding(vertical=8.dp))
                if(apps!=null && filtered.isEmpty()) Text("未找到应用，请检查名称或包名",style=MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f)) {
                    items(filtered,key={it.packageName}) { a ->
                        Surface(onClick={onSelect(a.packageName,a.label);onClose()}) {
                            Row(Modifier.fillMaxWidth().padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                AppAvatar(a.label,40.dp,a.packageName)
                                Column(Modifier.weight(1f)) { Text(a.label,maxLines=1,overflow=TextOverflow.Ellipsis); SmallLabel(a.packageName); SmallLabel("UID ${a.uid}") }
                                RadioButton(config.targetPackage==a.packageName,{onSelect(a.packageName,a.label);onClose()})
                            }
                        }
                    }
                }
            }
        }
    }
}
