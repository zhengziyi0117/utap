package dev.utap.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.utap.data.*

val RequestFilterSaver = listSaver<RequestFilter, Any>(
    save = { filter ->
        listOf(
            filter.query, filter.area.name, filter.domains.joinToString("\n"), filter.excluded.joinToString("\n"),
            filter.subdomains, filter.kinds.joinToString(",") { it.name }, filter.methods.joinToString(","),
            filter.statuses.joinToString(","), filter.protocol, filter.onlyIssues, filter.order.name, filter.app,
        )
    },
    restore = { values ->
        fun strings(index: Int, delimiter: String) =
            (values[index] as String).split(delimiter).filter { it.isNotBlank() }.toSet()
        RequestFilter(
            query = values[0] as String, area = SearchArea.valueOf(values[1] as String),
            domains = strings(2, "\n"), excluded = strings(3, "\n"), subdomains = values[4] as Boolean,
            kinds = strings(5, ",").map(BodyKind::valueOf).toSet(), methods = strings(6, ","),
            statuses = strings(7, ",").map(String::toInt).toSet(), protocol = values[8] as String,
            onlyIssues = values[9] as Boolean, order = RequestOrder.valueOf(values[10] as String),
            app = values.getOrNull(11) as? String ?: "",
        )
    },
)

@Composable fun DomainPicker(packets: List<Packet>,filter: RequestFilter,onApply: (RequestFilter)->Unit,onClose: ()->Unit) {
    var draft by remember {mutableStateOf(filter)}
    var query by remember {mutableStateOf("")}
    val groups=remember(packets) {packets.groupBy {RequestFilter.domain(it.host)}.toList().sortedWith(compareByDescending<Pair<String,List<Packet>>> {it.second.size}.thenBy {it.first})}
    Dialog(onDismissRequest=onClose) {
        Surface(shape=MaterialTheme.shapes.extraLarge,modifier=Modifier.widthIn(max=620.dp).fillMaxWidth().fillMaxHeight(.88f)) {
            Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {Text("按域名筛选",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge);IconButton(onClick=onClose) {Icon(Icons.Outlined.Close,"关闭域名筛选")}}
                SmallLabel("勾选要观察的域名；屏蔽按钮排除噪声。多个域名取并集。")
                OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),label={Text("搜索或输入完整域名")},singleLine=true)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(draft.subdomains,{draft=draft.copy(subdomains=it)})
                    Text("包含子域名",Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                    val normalized=RequestFilter.domain(query.removePrefix("*."))
                    TextButton(onClick={draft=draft.copy(domains=draft.domains+normalized,excluded=draft.excluded-normalized,subdomains=draft.subdomains || query.startsWith("*."));query=""},enabled=normalized.isNotBlank() && !normalized.contains(' ') && (normalized.contains('.') || normalized.contains(':') || normalized=="localhost")) {Text("添加规则")}
                }
                if(draft.domains.isNotEmpty() || draft.excluded.isNotEmpty()) {
                    Text("观察 ${draft.domains.joinToString().ifBlank {"全部"}}${if(draft.excluded.isNotEmpty()) "\n排除 ${draft.excluded.joinToString()}" else ""}",style=MaterialTheme.typography.bodySmall,maxLines=4,overflow=TextOverflow.Ellipsis)
                }
                HorizontalDivider()
                LazyColumn(Modifier.weight(1f)) {
                    items(groups.filter {query.isBlank() || it.first.contains(query,true)},key={it.first}) { (host,rows) ->
                        Row(Modifier.fillMaxWidth().clickable {draft=if(host in draft.domains) draft.copy(domains=draft.domains-host) else draft.copy(domains=draft.domains+host,excluded=draft.excluded-host)}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(host in draft.domains,null)
                            Column(Modifier.weight(1f).padding(horizontal=8.dp)) {Text(host,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium);SmallLabel("${rows.size} 条 · ${formatBytes(rows.sumOf {it.bytes})}${if(host in draft.excluded) " · 已排除" else ""}")}
                            IconButton(onClick={draft=if(host in draft.excluded) draft.copy(excluded=draft.excluded-host) else draft.copy(excluded=draft.excluded+host,domains=draft.domains-host)}) {Icon(Icons.Outlined.Block,"排除 $host",tint=if(host in draft.excluded) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)}
                        }
                    }
                    if(groups.isEmpty()) item {SmallLabel("捕获流量后会在此按域名列出，也可先添加规则。")}
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick={draft=draft.copy(domains=emptySet(),excluded=emptySet())}) {Text("清除域名条件")}
                    Button(onClick={onApply(draft);onClose()}) {Text("应用域名筛选")}
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun AdvancedFilters(filter: RequestFilter,onApply: (RequestFilter)->Unit,onClose: ()->Unit) {
    var draft by remember {mutableStateOf(filter)}
    Dialog(onDismissRequest=onClose) {
        Surface(shape=MaterialTheme.shapes.extraLarge,modifier=Modifier.widthIn(max=620.dp).fillMaxWidth().fillMaxHeight(.88f)) {
            Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {Text("筛选请求",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge);IconButton(onClick=onClose) {Icon(Icons.Outlined.Close,"关闭请求筛选")}}
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    SmallLabel("同类条件取并集，不同类条件同时满足。类型匹配请求或响应正文。")
                    Text("内容类型",style=MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        BodyKind.entries.forEach {kind ->FilterChip(kind in draft.kinds,{draft=draft.copy(kinds=if(kind in draft.kinds) draft.kinds-kind else draft.kinds+kind)},label={Text(kind.label)})}
                    }
                    Text("状态码",style=MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {(0..5).forEach {group ->FilterChip(group in draft.statuses,{draft=draft.copy(statuses=if(group in draft.statuses) draft.statuses-group else draft.statuses+group)},label={Text(if(group==0) "等待响应" else "${group}xx")})}}
                    Text("请求方法",style=MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {listOf("GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS").forEach {method ->FilterChip(method in draft.methods,{draft=draft.copy(methods=if(method in draft.methods) draft.methods-method else draft.methods+method)},label={Text(method)})}}
                    Text("协议",style=MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {listOf("" to "全部","HTTP/1" to "HTTP/1","HTTP/2" to "HTTP/2","TLS" to "其他 TLS").forEach {(value,label) ->FilterChip(draft.protocol==value,{draft=draft.copy(protocol=value)},label={Text(label)})}}
                    Row(verticalAlignment=Alignment.CenterVertically) {Switch(draft.onlyIssues,{draft=draft.copy(onlyIssues=it)});Text("只看错误、截断或解码提示",Modifier.padding(start=12.dp),style=MaterialTheme.typography.bodyMedium)}
                    Text("搜索范围",style=MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {SearchArea.entries.forEach {area ->FilterChip(draft.area==area,{draft=draft.copy(area=area)},label={Text(area.label)})}}
                    Text("排序",style=MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {RequestOrder.entries.forEach {order ->FilterChip(draft.order==order,{draft=draft.copy(order=order)},label={Text(order.label)})}}
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick={draft=RequestFilter(query=draft.query,area=draft.area,domains=draft.domains,excluded=draft.excluded,subdomains=draft.subdomains,app=draft.app)}) {Text("重置这些条件")}
                    Button(onClick={onApply(draft);onClose()}) {Text("应用筛选")}
                }
            }
        }
    }
}
