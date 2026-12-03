@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.utap.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.utap.data.CaptureSessionMeta
import dev.utap.data.FavoriteItem
import dev.utap.data.HighlightColor
import dev.utap.data.HighlightRule
import dev.utap.data.HistoryRetention
import dev.utap.data.compileSearchRegex
import dev.utap.data.formatBytes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private val sheetDate = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)

private fun displayDate(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(sheetDate)

@Composable
private fun LibrarySheet(
    title: String,
    onClose: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                actions()
            }
            LazyColumn(contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}

@Composable
private fun LibraryCard(
    actionLabel: String,
    onOpen: () -> Unit,
    menu: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Card(onClick = onOpen) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
            Box {
                IconButton(onClick = { expanded = true }) { Icon(Icons.Outlined.MoreVert, actionLabel) }
                DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                    menu { expanded = false }
                }
            }
        }
    }
}

@Composable
private fun LibraryEditDialog(
    title: String,
    initialName: String,
    onClose: () -> Unit,
    initialNote: String? = null,
    autoName: Boolean = false,
    onSave: (String, String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var note by rememberSaveable { mutableStateOf(initialNote.orEmpty()) }
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("名称") }, placeholder = { if (autoName) Text("留空使用当前时间") })
            if (initialNote != null) OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(),
                label = { Text("备注") }, minLines = 2, maxLines = 4)
        }
    }, confirmButton = {
        TextButton(enabled = autoName || name.isNotBlank(), onClick = {
            onSave(name.trim(), note)
            onClose()
        }) { Text("保存") }
    }, dismissButton = { TextButton(onClick = onClose) { Text("取消") } })
}

@Composable
fun HistorySheet(
    sessions: List<CaptureSessionMeta>,
    activeSessionId: String?,
    retention: HistoryRetention,
    canSaveCurrent: Boolean,
    onSelectRetention: (HistoryRetention) -> Unit,
    onSaveCurrent: (String) -> Unit,
    onImportHar: () -> Unit,
    onOpenSession: (CaptureSessionMeta) -> Unit,
    onRenameSession: (CaptureSessionMeta, String) -> Unit,
    onExportSessionHar: (CaptureSessionMeta) -> Unit,
    onDeleteSession: (CaptureSessionMeta) -> Unit,
    onClose: () -> Unit,
) {
    var saving by rememberSaveable { mutableStateOf(false) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    LibrarySheet("历史会话", onClose, actions = {
        FilledTonalButton(onClick = { saving = true }, enabled = canSaveCurrent) { Text("保存当前") }
        OutlinedButton(onClick = onImportHar) { Text("导入") }
    }) {
        item {
            Column {
                SmallLabel("自动保留策略")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HistoryRetention.entries.forEach { choice ->
                        FilterChip(choice == retention, { onSelectRetention(choice) }, { Text(choice.label) })
                    }
                }
            }
        }
        if (sessions.isEmpty()) item {
            EmptyState(Icons.Outlined.History, "暂无历史会话", "保存当前会话或导入 HAR 文件")
        }
        items(sessions, key = { it.id }) { session ->
            LibraryCard("会话操作", { onOpenSession(session) }, menu = { dismiss ->
                ActionMenuItem("重命名", Icons.Outlined.Edit, dismiss) { renameId = session.id }
                ActionMenuItem("导出 HAR", Icons.Outlined.Upload, dismiss) { onExportSessionHar(session) }
                ActionMenuItem("删除", Icons.Outlined.Delete, dismiss) { onDeleteSession(session) }
            }) {
                Text(session.name, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                SmallLabel("${displayDate(session.updatedAtMs)} · ${session.packetCount} 条 · ${formatBytes(session.totalBytes)}")
                if (session.targetLabel.isNotBlank()) SmallLabel(session.targetLabel, maxLines = 1)
                if (session.autoSaved || session.id == activeSessionId) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (session.autoSaved) Tag("自动")
                    if (session.id == activeSessionId) Tag("查看中", TagTone.Primary)
                }
            }
        }
    }
    if (saving && canSaveCurrent) LibraryEditDialog("保存当前会话", "", { saving = false }, autoName = true) { name, _ ->
        onSaveCurrent(name)
    }
    sessions.find { it.id == renameId }?.let { session ->
        key(session.id) {
            LibraryEditDialog("重命名", session.name, { renameId = null }) { name, _ -> onRenameSession(session, name) }
        }
    }
}

@Composable
fun FavoritesSheet(
    favorites: List<FavoriteItem>,
    onInspect: (FavoriteItem) -> Unit,
    onReplay: (FavoriteItem) -> Unit,
    onEditMeta: (FavoriteItem, String, String) -> Unit,
    onDelete: (FavoriteItem) -> Unit,
    onExportJson: () -> Unit,
    onImportJson: () -> Unit,
    onClose: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    val term = search.trim()
    val matches = remember(favorites, term) {
        if (term.isEmpty()) favorites else favorites.filter { item ->
            with(item.packet) {
                listOf(item.name, item.note, host, path, method).any { it.contains(term, ignoreCase = true) }
            }
        }
    }
    LibrarySheet("收藏夹", onClose, actions = {
        Badge { Text(favorites.size.toString()) }
        IconButton(onClick = onImportJson) { Icon(Icons.Outlined.Download, "导入收藏") }
        IconButton(onClick = onExportJson) { Icon(Icons.Outlined.Upload, "导出收藏") }
    }) {
        item {
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("搜索收藏") }, leadingIcon = { Icon(Icons.Outlined.Search, null) })
        }
        if (matches.isEmpty()) item {
            if (favorites.isEmpty()) EmptyState(Icons.Outlined.StarOutline, "暂无收藏", "在请求详情中点星标即可收藏")
            else EmptyState(Icons.Outlined.Search, "没有匹配的收藏", "试试其他名称、备注、域名、路径或方法")
        }
        items(matches, key = { it.id }) { item ->
            LibraryCard("收藏操作", { onInspect(item) }, menu = { dismiss ->
                ActionMenuItem("编辑名称与备注", Icons.Outlined.Edit, dismiss) { editId = item.id }
                ActionMenuItem("编辑重发", Icons.Outlined.Replay, dismiss) { onReplay(item) }
                ActionMenuItem("删除", Icons.Outlined.Delete, dismiss) { onDelete(item) }
            }) {
                val packet = item.packet
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tag(packet.method, methodColor(packet.method))
                    Tag(packet.status?.toString() ?: "无状态码", statusColor(packet.status))
                }
                Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (item.note.isNotBlank()) Text(item.note, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(packet.host + packet.path, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                SmallLabel(displayDate(item.savedAtMs))
            }
        }
    }
    favorites.find { it.id == editId }?.let { item ->
        key(item.id) {
            LibraryEditDialog("编辑名称与备注", item.name, { editId = null }, item.note) { name, note ->
                onEditMeta(item, name, note)
            }
        }
    }
}

@Composable
fun HighlightRulesSheet(
    rules: List<HighlightRule>,
    autoMarkRead: Boolean,
    onToggleAutoMarkRead: (Boolean) -> Unit,
    onSaveRules: (List<HighlightRule>) -> Unit,
    onClose: () -> Unit,
) {
    var keyword by rememberSaveable { mutableStateOf("") }
    var color by rememberSaveable { mutableStateOf(HighlightColor.BLUE) }
    var isRegex by rememberSaveable { mutableStateOf(false) }
    var caseSensitive by rememberSaveable { mutableStateOf(false) }
    val invalid = remember(keyword, isRegex, caseSensitive) {
        isRegex && compileSearchRegex(keyword, caseSensitive).isFailure
    }
    LibrarySheet("高亮与已读", onClose) {
        item {
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().toggleable(autoMarkRead, role = Role.Switch, onValueChange = onToggleAutoMarkRead)
                    .padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("查看后自动标记已读", style = MaterialTheme.typography.titleSmall)
                        SmallLabel("已查看的请求在列表中轻微变灰")
                    }
                    Switch(autoMarkRead, onCheckedChange = null)
                }
            }
        }
        item {
            Card {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(keyword, { keyword = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("关键词") }, isError = invalid,
                        supportingText = if (invalid) ({ Text("正则表达式格式无效") }) else null)
                    Row(Modifier.selectableGroup()) {
                        HighlightColor.entries.forEach { choice ->
                            val stripe = highlightStripeAndTint(choice).first
                            Box(Modifier.size(48.dp).selectable(color == choice, role = Role.RadioButton,
                                onClick = { color = choice }).semantics { contentDescription = choice.label },
                                contentAlignment = Alignment.Center) {
                                Box(Modifier.size(28.dp).background(stripe, CircleShape), contentAlignment = Alignment.Center) {
                                    if (choice == color) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = Color.White)
                                }
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(isRegex, { isRegex = !isRegex }, { Text("正则") })
                        FilterChip(caseSensitive, { caseSensitive = !caseSensitive }, { Text("区分大小写") })
                    }
                    Button(onClick = {
                        val rule = HighlightRule(UUID.randomUUID().toString(), keyword, color, isRegex, caseSensitive)
                        onSaveRules(rules + rule)
                        keyword = ""
                    }, enabled = keyword.isNotBlank() && !invalid, modifier = Modifier.align(Alignment.End)) {
                        Text("添加规则")
                    }
                }
            }
        }
        items(rules, key = { it.id }) { rule ->
            Card {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).background(highlightStripeAndTint(rule.color).first, CircleShape)
                        .semantics { contentDescription = rule.color.label })
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(rule.keyword, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (rule.isRegex || rule.caseSensitive) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (rule.isRegex) Tag("正则")
                            if (rule.caseSensitive) Tag("大小写")
                        }
                    }
                    Switch(rule.enabled, onCheckedChange = { enabled ->
                        onSaveRules(rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
                    }, modifier = Modifier.semantics { contentDescription = "启用规则 ${rule.keyword}" })
                    IconButton(onClick = { onSaveRules(rules.filterNot { it.id == rule.id }) }) {
                        Icon(Icons.Outlined.Delete, "删除规则 ${rule.keyword}")
                    }
                }
            }
        }
    }
}
