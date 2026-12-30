package dev.utap.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.GppBad
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.utap.R
import dev.utap.data.BlockRule
import dev.utap.data.BlockRuleCodec
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockRulesSheet(
    rules: List<BlockRule>,
    enabled: Boolean,
    busy: Boolean,
    statusText: String,
    targetLabel: String,
    onToggleEnabled: (Boolean) -> Unit,
    onSaveRules: (List<BlockRule>) -> Unit,
    onApplyNow: () -> Unit,
    onClearFirewall: () -> Unit,
    onClose: () -> Unit,
) {
    var domain by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var includeSubdomains by rememberSaveable { mutableStateOf(true) }
    val normalized = remember(domain) { BlockRuleCodec.normalizeDomain(domain) }
    val valid = remember(domain) { BlockRuleCodec.isValidDomain(domain) }
    val duplicate = remember(normalized, rules) {
        rules.any { BlockRuleCodec.normalizeDomain(it.domain) == normalized }
    }
    val domainHint = when {
        domain.isNotBlank() && !valid -> stringResource(R.string.block_domain_invalid)
        duplicate -> stringResource(R.string.block_domain_duplicate)
        else -> null
    }
    val enableDesc = stringResource(R.string.block_enable)
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.block_title), style = MaterialTheme.typography.titleLarge)
            LazyColumn(
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Card {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.block_desc), style = MaterialTheme.typography.bodyMedium)
                            Tag(if (targetLabel.isNotBlank()) stringResource(R.string.block_scope_app, targetLabel) else stringResource(R.string.block_scope_all))
                        }
                    }
                }
                item {
                    Card {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(enableDesc, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Switch(checked = enabled, onCheckedChange = onToggleEnabled, enabled = !busy,
                                    modifier = Modifier.semantics { contentDescription = enableDesc })
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = onApplyNow, enabled = enabled && !busy) { Text(stringResource(R.string.block_reapply)) }
                                TextButton(onClick = onClearFirewall, enabled = !busy) { Text(stringResource(R.string.block_clear_chain)) }
                            }
                            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (statusText.isNotBlank()) SmallLabel(statusText)
                        }
                    }
                }
                item {
                    Card {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(domain, { domain = it }, Modifier.fillMaxWidth(),
                                label = { Text(stringResource(R.string.block_domain_label)) }, singleLine = true,
                                isError = domain.isNotBlank() && !valid,
                                supportingText = domainHint?.let { hint -> { Text(hint) } })
                            FilterChip(selected = includeSubdomains, onClick = { includeSubdomains = !includeSubdomains },
                                label = { Text(stringResource(R.string.filter_include_subdomains)) })
                            OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(),
                                label = { Text(stringResource(R.string.common_note_optional)) }, singleLine = true)
                            FilledTonalButton(enabled = valid && !duplicate && !busy, onClick = {
                                onSaveRules(rules + BlockRule(id = UUID.randomUUID().toString(), domain = normalized,
                                    includeSubdomains = includeSubdomains, note = note.trim()))
                                domain = ""
                                note = ""
                            }) { Text(stringResource(R.string.highlight_add_rule)) }
                        }
                    }
                }
                if (rules.isEmpty()) item {
                    EmptyState(Icons.Outlined.GppBad, stringResource(R.string.block_empty_title), stringResource(R.string.block_empty_desc))
                }
                items(rules, key = { it.id }) { rule ->
                    val ruleEnableDesc = stringResource(R.string.common_enabled_rule, rule.domain)
                    val ruleDeleteDesc = stringResource(R.string.common_delete_rule, rule.domain)
                    Card {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(rule.domain, style = MaterialTheme.typography.titleMedium)
                                if (rule.includeSubdomains) Tag(stringResource(R.string.block_tag_subdomains))
                                if (rule.note.isNotBlank()) SmallLabel(rule.note)
                            }
                            Switch(checked = rule.enabled, enabled = !busy, onCheckedChange = { checked ->
                                onSaveRules(rules.map { if (it.id == rule.id) it.copy(enabled = checked) else it })
                            }, modifier = Modifier.semantics { contentDescription = ruleEnableDesc })
                            IconButton(enabled = !busy, onClick = { onSaveRules(rules.filterNot { it.id == rule.id }) }) {
                                Icon(Icons.Outlined.Delete, ruleDeleteDesc)
                            }
                        }
                    }
                }
            }
        }
    }
}
