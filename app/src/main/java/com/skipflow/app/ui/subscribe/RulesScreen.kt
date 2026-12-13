package com.skipflow.app.ui.subscribe

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.rules.RuleOverrideStore
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleSpec
import com.skipflow.app.ui.kit.Card
import com.skipflow.app.ui.kit.Divider
import com.skipflow.app.ui.kit.Field
import com.skipflow.app.ui.kit.Footnote
import com.skipflow.app.ui.kit.PrimaryButton
import com.skipflow.app.ui.kit.Screen
import com.skipflow.app.ui.kit.SecondaryButton
import com.skipflow.app.ui.kit.SectionLabel
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette

/**
 * 规则查看与编辑。
 *
 * 每条规则显示判据与动作，点开可编辑关键词。编辑只改本地覆盖，
 * 不动缓存里的原始规则 —— 源更新时没改过的规则照常升级。
 */
@Composable
fun RulesScreen(
    subName: String,
    pkg: RulePackage?,
    overrides: Map<String, RuleOverrideStore.Override>,
    onBack: () -> Unit,
    onSave: (ruleId: String, anyWords: List<String>, regexWords: List<String>) -> Unit,
    onResetAll: () -> Unit,
    bottomInset: Dp,
) {
    Screen(title = "规则内容", subtitle = subName, onBack = onBack, bottomInset = bottomInset) {
        if (pkg == null) {
            Card {
                Column(modifier = Modifier.padding(AppSpace.l)) {
                    Text(
                        text = "规则包还没加载。回到订阅详情点「立即检查更新」即可。",
                        style = AppType.note,
                        color = LocalPalette.current.inkMuted,
                    )
                }
            }
            return@Screen
        }

        SectionLabel("规则包", trailing = "v${pkg.version}")
        Card {
            Row(
                modifier = Modifier.fillMaxWidth().padding(AppSpace.l),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = pkg.name, style = AppType.row, color = LocalPalette.current.ink)
                    Spacer(Modifier.height(AppSpace.xs))
                    Text(
                        text = "适配 ${pkg.packageName} · ${pkg.rules.size} 条规则",
                        style = AppType.caption,
                        color = LocalPalette.current.inkMuted,
                    )
                }
            }
        }

        SectionLabel("规则列表")
        pkg.rules.forEachIndexed { index, rule ->
            RuleEditor(
                rule = rule,
                override = overrides[rule.id],
                onSave = onSave,
                modifier = Modifier.padding(bottom = AppSpace.m),
            )
            if (index < pkg.rules.size - 1) Divider()
        }

        Spacer(Modifier.height(AppSpace.xl))
        Column(modifier = Modifier.padding(horizontal = AppSpace.l)) {
            SecondaryButton(text = "恢复全部原始规则", onClick = onResetAll)
        }
        Footnote("编辑只保存在本机，不影响规则源；恢复原始规则会清除你在本机做的全部修改。")
    }
}

@Composable
private fun RuleEditor(
    rule: RuleSpec,
    override: RuleOverrideStore.Override?,
    onSave: (ruleId: String, anyWords: List<String>, regexWords: List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    var expanded by remember { mutableStateOf(false) }
    var anyText by remember {
        mutableStateOf((override?.any ?: rule.any).joinToString("\n"))
    }
    var regexText by remember {
        mutableStateOf((override?.regex ?: rule.regex).joinToString("\n"))
    }
    val edited = override != null

    Card(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth().padding(AppSpace.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = rule.note.ifBlank { rule.id },
                        style = AppType.row,
                        color = p.ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(AppSpace.xs))
                    Text(
                        text = "${rule.type} → ${rule.action}" +
                            if (edited) " · 已编辑" else "",
                        style = AppType.caption,
                        color = if (edited) p.tintText else p.inkMuted,
                    )
                }
            }

            if (expanded) {
                Spacer(Modifier.height(AppSpace.m))
                Text(text = "包含任一（每行一个）", style = AppType.caption, color = p.inkMuted)
                Spacer(Modifier.height(AppSpace.xs))
                Field(
                    value = anyText,
                    onValueChange = { anyText = it },
                    placeholder = "留空表示不修改",
                )
                Spacer(Modifier.height(AppSpace.m))
                Text(text = "正则（每行一个）", style = AppType.caption, color = p.inkMuted)
                Spacer(Modifier.height(AppSpace.xs))
                Field(
                    value = regexText,
                    onValueChange = { regexText = it },
                    placeholder = "留空表示不修改",
                )
                Spacer(Modifier.height(AppSpace.m))
                Row(modifier = Modifier.fillMaxWidth()) {
                    SecondaryButton(
                        text = "取消",
                        onClick = {
                            anyText = (override?.any ?: rule.any).joinToString("\n")
                            regexText = (override?.regex ?: rule.regex).joinToString("\n")
                            expanded = false
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(AppSpace.m))
                    PrimaryButton(
                        text = "保存",
                        onClick = {
                            onSave(
                                rule.id,
                                anyText.lines().map { it.trim() }.filter { it.isNotBlank() },
                                regexText.lines().map { it.trim() }.filter { it.isNotBlank() },
                            )
                            expanded = false
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Spacer(Modifier.height(AppSpace.s))
                SecondaryButton(text = if (edited) "修改关键词" else "编辑关键词", onClick = { expanded = true })
            }
        }
    }
}
