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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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
        domain.isNotBlank() && !valid -> "请输入有效域名，例如 example.com"
        duplicate -> "该域名已有规则"
        else -> null
    }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(horizontal = 16.dp)) {
            Text("域名拦截屏蔽", style = MaterialTheme.typography.titleLarge)
            LazyColumn(
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Card {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("基于 Root 独立防火墙链 (UTAP_BLOCK) 按域名阻断连接，免证书、不占 VPN；关闭开关或停止抓包时自动清理。仅阻断连接，不做改包或路径级拦截。",
                                style = MaterialTheme.typography.bodyMedium)
                            Tag(if (targetLabel.isNotBlank()) "作用范围：仅 $targetLabel" else "作用范围：全局应用")
                        }
                    }
                }
                item {
                    Card {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("启用域名拦截", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Switch(checked = enabled, onCheckedChange = onToggleEnabled, enabled = !busy,
                                    modifier = Modifier.semantics { contentDescription = "启用域名拦截" })
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = onApplyNow, enabled = enabled && !busy) { Text("重新应用") }
                                TextButton(onClick = onClearFirewall, enabled = !busy) { Text("清理防火墙链") }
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
                                label = { Text("域名") }, singleLine = true,
                                isError = domain.isNotBlank() && !valid,
                                supportingText = domainHint?.let { hint -> { Text(hint) } })
                            FilterChip(selected = includeSubdomains, onClick = { includeSubdomains = !includeSubdomains },
                                label = { Text("包含子域名") })
                            OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(),
                                label = { Text("备注（可选）") }, singleLine = true)
                            FilledTonalButton(enabled = valid && !duplicate && !busy, onClick = {
                                onSaveRules(rules + BlockRule(id = UUID.randomUUID().toString(), domain = normalized,
                                    includeSubdomains = includeSubdomains, note = note.trim()))
                                domain = ""
                                note = ""
                            }) { Text("添加规则") }
                        }
                    }
                }
                if (rules.isEmpty()) item {
                    EmptyState(Icons.Outlined.GppBad, "暂无拦截规则", "输入域名后即可添加第一条规则。")
                }
                items(rules, key = { it.id }) { rule ->
                    Card {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(rule.domain, style = MaterialTheme.typography.titleMedium)
                                if (rule.includeSubdomains) Tag("含子域名")
                                if (rule.note.isNotBlank()) SmallLabel(rule.note)
                            }
                            Switch(checked = rule.enabled, enabled = !busy, onCheckedChange = { checked ->
                                onSaveRules(rules.map { if (it.id == rule.id) it.copy(enabled = checked) else it })
                            }, modifier = Modifier.semantics { contentDescription = "启用规则 ${rule.domain}" })
                            IconButton(enabled = !busy, onClick = { onSaveRules(rules.filterNot { it.id == rule.id }) }) {
                                Icon(Icons.Outlined.Delete, "删除规则 ${rule.domain}")
                            }
                        }
                    }
                }
            }
        }
    }
}
