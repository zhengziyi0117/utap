@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.utap.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.utap.data.AesMode
import dev.utap.data.CryptoEncoding
import dev.utap.data.CryptoRule
import dev.utap.data.CryptoScope
import dev.utap.data.DecryptedBodyResult
import dev.utap.data.RequestCryptoEngine
import dev.utap.data.compileSearchRegex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun CryptoRulesSheet(
    rules: List<CryptoRule>,
    onSaveRules: (List<CryptoRule>) -> Unit,
    onClose: () -> Unit,
) {
    var editing by remember { mutableStateOf<CryptoRule?>(null) }
    ModalBottomSheet(onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("自动解密规则 (AES)", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                FilledTonalButton(onClick = {
                    editing = CryptoRule(id = UUID.randomUUID().toString(), name = "", urlPattern = "", key = "")
                }) { Text("新建规则") }
            }
            SmallLabel("仅在详情查看时本地解密，不修改任何网络流量")
            LazyColumn(contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rules.isEmpty()) item { EmptyState(Icons.Outlined.Lock, "暂无解密规则", "新建规则后，匹配的请求可在详情中解密。") }
                items(rules, key = { it.id }) { rule ->
                    Card {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(rule.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Switch(rule.enabled, onCheckedChange = { enabled ->
                                    onSaveRules(rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
                                }, modifier = Modifier.semantics { contentDescription = "启用规则 ${rule.name}" })
                                IconButton({ editing = rule }) { Icon(Icons.Outlined.Edit, "编辑规则 ${rule.name}") }
                                IconButton({ onSaveRules(rules.filterNot { it.id == rule.id }) }) {
                                    Icon(Icons.Outlined.Delete, "删除规则 ${rule.name}")
                                }
                            }
                            Text(rule.urlPattern, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (rule.isRegex) Tag("正则")
                                Tag(rule.mode.label)
                                Tag(rule.scope.label)
                            }
                            if (rule.jsonFieldPath.isNotBlank()) SmallLabel("JSON 路径: ${rule.jsonFieldPath}")
                        }
                    }
                }
            }
        }
    }
    editing?.let { initial ->
        val exists = rules.any { it.id == initial.id }
        CryptoRuleEditor(initial, if (exists) "编辑规则" else "新建规则", onClose = { editing = null }) { updated ->
            onSaveRules(if (exists) rules.map { if (it.id == updated.id) updated else it } else rules + updated)
            editing = null
        }
    }
}

@Composable
private fun CryptoRuleEditor(initial: CryptoRule, title: String, onClose: () -> Unit, onSave: (CryptoRule) -> Unit) {
    var rule by remember(initial) { mutableStateOf(initial) }
    val invalidPattern = remember(rule.urlPattern, rule.isRegex) {
        rule.isRegex && compileSearchRegex(rule.urlPattern, false).isFailure
    }
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RuleField("规则名称", rule.name, { rule = rule.copy(name = it) })
            OutlinedTextField(rule.urlPattern, { rule = rule.copy(urlPattern = it) }, Modifier.fillMaxWidth(),
                label = { Text("URL 匹配") }, singleLine = true, isError = invalidPattern,
                supportingText = { Text(if (invalidPattern) "正则表达式格式无效" else "支持 * 通配符或正则表达式") })
            FilterChip(rule.isRegex, { rule = rule.copy(isRegex = !rule.isRegex) }, { Text("正则") })
            RuleChoices("作用范围", CryptoScope.entries, rule.scope, { it.label }) { rule = rule.copy(scope = it) }
            RuleChoices("AES 模式", AesMode.entries, rule.mode, { it.label }) { rule = rule.copy(mode = it) }
            RuleField("密钥 Key", rule.key, { rule = rule.copy(key = it) }, secret = true)
            RuleChoices("密钥编码", CryptoEncoding.entries, rule.keyEncoding, { it.label }) {
                rule = rule.copy(keyEncoding = it)
            }
            if (rule.mode.needsIv) {
                Row(Modifier.fillMaxWidth().toggleable(rule.ivFromPrefix, role = Role.Switch,
                    onValueChange = { rule = rule.copy(ivFromPrefix = it) }), verticalAlignment = Alignment.CenterVertically) {
                    Text("密文前缀含 IV", Modifier.weight(1f))
                    Switch(rule.ivFromPrefix, onCheckedChange = null)
                }
                RuleField("IV", rule.iv, { rule = rule.copy(iv = it) }, enabled = !rule.ivFromPrefix)
                RuleChoices("IV 编码", CryptoEncoding.entries, rule.ivEncoding, { it.label }, enabled = !rule.ivFromPrefix) {
                    rule = rule.copy(ivEncoding = it)
                }
            }
            RuleChoices("密文输入格式", CryptoEncoding.entries, rule.inputEncoding, { it.label }) {
                rule = rule.copy(inputEncoding = it)
            }
            OutlinedTextField(rule.jsonFieldPath, { rule = rule.copy(jsonFieldPath = it) }, Modifier.fillMaxWidth(),
                label = { Text("JSON 字段路径（可选）") }, singleLine = true,
                supportingText = { Text("例如 data.payload 或 data.items[0].value") })
            HorizontalDivider()
            CryptoQuickTest(rule)
        }
    }, confirmButton = {
        TextButton(onClick = { onSave(rule) }, enabled = rule.name.isNotBlank() && rule.urlPattern.isNotBlank()
            && !invalidPattern && rule.key.isNotEmpty()) { Text("保存") }
    }, dismissButton = { TextButton(onClick = onClose) { Text("取消") } })
}

@Composable
private fun RuleField(label: String, value: String, onChange: (String) -> Unit, enabled: Boolean = true, secret: Boolean = false) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(label) },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable
private fun <T> RuleChoices(
    title: String, choices: List<T>, selected: T, label: (T) -> String,
    enabled: Boolean = true, onSelect: (T) -> Unit,
) {
    Column {
        SmallLabel(title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.forEach { choice ->
                FilterChip(selected == choice, { onSelect(choice) }, { Text(label(choice)) }, enabled = enabled)
            }
        }
    }
}

@Composable
private fun CryptoQuickTest(rule: CryptoRule) {
    var expanded by remember { mutableStateOf(false) }
    var sample by remember { mutableStateOf("") }
    OutlinedButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "收起快速测试解密" else "快速测试解密")
    }
    if (expanded) {
        OutlinedTextField(sample, { sample = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
            label = { Text("样例密文或 JSON") })
        key(rule, sample) {
            val scope = rememberCoroutineScope()
            var running by remember { mutableStateOf(false) }
            var result by remember { mutableStateOf<Result<DecryptedBodyResult>?>(null) }
            FilledTonalButton(enabled = !running && sample.isNotEmpty(), onClick = {
                running = true
                val input = sample
                scope.launch {
                    result = withContext(Dispatchers.Default) {
                        RequestCryptoEngine.decryptPayload(input.toByteArray(Charsets.UTF_8), "", rule)
                    }
                    running = false
                }
            }) { Text(if (running) "测试中…" else "测试") }
            result?.fold(onSuccess = { body ->
                SmallLabel(if (body.plaintext.isEmpty()) "明文为空" else "解密明文")
                SelectionContainer { Text(body.plaintext, fontFamily = Mono, style = MaterialTheme.typography.bodySmall) }
            }, onFailure = { error ->
                Text(error.message ?: error.toString(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            })
        }
    }
}
