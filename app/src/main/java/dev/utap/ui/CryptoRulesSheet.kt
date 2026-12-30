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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.utap.R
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
                Text(stringResource(R.string.crypto_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                FilledTonalButton(onClick = {
                    editing = CryptoRule(id = UUID.randomUUID().toString(), name = "", urlPattern = "", key = "")
                }) { Text(stringResource(R.string.crypto_new_rule)) }
            }
            SmallLabel(stringResource(R.string.crypto_subtitle))
            LazyColumn(contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rules.isEmpty()) item { EmptyState(Icons.Outlined.Lock, stringResource(R.string.crypto_empty_title), stringResource(R.string.crypto_empty_desc)) }
                items(rules, key = { it.id }) { rule ->
                    val enableDesc = stringResource(R.string.common_enabled_rule, rule.name)
                    val editDesc = stringResource(R.string.common_edit_rule, rule.name)
                    val deleteDesc = stringResource(R.string.common_delete_rule, rule.name)
                    Card {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(rule.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Switch(rule.enabled, onCheckedChange = { enabled ->
                                    onSaveRules(rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
                                }, modifier = Modifier.semantics { contentDescription = enableDesc })
                                IconButton({ editing = rule }) { Icon(Icons.Outlined.Edit, editDesc) }
                                IconButton({ onSaveRules(rules.filterNot { it.id == rule.id }) }) {
                                    Icon(Icons.Outlined.Delete, deleteDesc)
                                }
                            }
                            Text(rule.urlPattern, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (rule.isRegex) Tag(stringResource(R.string.common_regex))
                                Tag(rule.mode.label)
                                Tag(stringResource(rule.scope.labelRes()))
                            }
                            if (rule.jsonFieldPath.isNotBlank()) SmallLabel(stringResource(R.string.crypto_json_path_fmt, rule.jsonFieldPath))
                        }
                    }
                }
            }
        }
    }
    editing?.let { initial ->
        val exists = rules.any { it.id == initial.id }
        val title = stringResource(if (exists) R.string.crypto_edit_rule else R.string.crypto_new_rule)
        CryptoRuleEditor(initial, title, onClose = { editing = null }) { updated ->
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
            RuleField(stringResource(R.string.crypto_rule_name), rule.name, { rule = rule.copy(name = it) })
            OutlinedTextField(rule.urlPattern, { rule = rule.copy(urlPattern = it) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.crypto_url_pattern)) }, singleLine = true, isError = invalidPattern,
                supportingText = { Text(stringResource(if (invalidPattern) R.string.common_invalid_regex else R.string.crypto_url_hint)) })
            FilterChip(rule.isRegex, { rule = rule.copy(isRegex = !rule.isRegex) }, { Text(stringResource(R.string.common_regex)) })
            RuleChoices(stringResource(R.string.crypto_scope), CryptoScope.entries, rule.scope, { stringResource(it.labelRes()) }) { rule = rule.copy(scope = it) }
            RuleChoices(stringResource(R.string.crypto_mode), AesMode.entries, rule.mode, { it.label }) { rule = rule.copy(mode = it) }
            RuleField(stringResource(R.string.crypto_key), rule.key, { rule = rule.copy(key = it) }, secret = true)
            RuleChoices(stringResource(R.string.crypto_key_enc), CryptoEncoding.entries, rule.keyEncoding, { it.displayLabel() }) {
                rule = rule.copy(keyEncoding = it)
            }
            if (rule.mode.needsIv) {
                Row(Modifier.fillMaxWidth().toggleable(rule.ivFromPrefix, role = Role.Switch,
                    onValueChange = { rule = rule.copy(ivFromPrefix = it) }), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.crypto_iv_prefix), Modifier.weight(1f))
                    Switch(rule.ivFromPrefix, onCheckedChange = null)
                }
                RuleField("IV", rule.iv, { rule = rule.copy(iv = it) }, enabled = !rule.ivFromPrefix)
                RuleChoices(stringResource(R.string.crypto_iv_enc), CryptoEncoding.entries, rule.ivEncoding, { it.displayLabel() }, enabled = !rule.ivFromPrefix) {
                    rule = rule.copy(ivEncoding = it)
                }
            }
            RuleChoices(stringResource(R.string.crypto_input_enc), CryptoEncoding.entries, rule.inputEncoding, { it.displayLabel() }) {
                rule = rule.copy(inputEncoding = it)
            }
            OutlinedTextField(rule.jsonFieldPath, { rule = rule.copy(jsonFieldPath = it) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.crypto_json_field_path)) }, singleLine = true,
                supportingText = { Text(stringResource(R.string.crypto_json_field_hint)) })
            HorizontalDivider()
            CryptoQuickTest(rule)
        }
    }, confirmButton = {
        TextButton(onClick = { onSave(rule) }, enabled = rule.name.isNotBlank() && rule.urlPattern.isNotBlank()
            && !invalidPattern && rule.key.isNotEmpty()) { Text(stringResource(R.string.action_save)) }
    }, dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun RuleField(label: String, value: String, onChange: (String) -> Unit, enabled: Boolean = true, secret: Boolean = false) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(label) },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable
private fun <T> RuleChoices(
    title: String, choices: List<T>, selected: T, label: @Composable (T) -> String,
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
        Text(stringResource(if (expanded) R.string.crypto_quick_test_hide else R.string.crypto_quick_test_show))
    }
    if (expanded) {
        OutlinedTextField(sample, { sample = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
            label = { Text(stringResource(R.string.crypto_sample_label)) })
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
            }) { Text(stringResource(if (running) R.string.crypto_testing else R.string.crypto_test)) }
            result?.fold(onSuccess = { body ->
                SmallLabel(stringResource(if (body.plaintext.isEmpty()) R.string.crypto_empty_plaintext else R.string.crypto_plaintext))
                SelectionContainer { Text(body.plaintext, fontFamily = Mono, style = MaterialTheme.typography.bodySmall) }
            }, onFailure = { error ->
                Text(error.message ?: error.toString(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            })
        }
    }
}
