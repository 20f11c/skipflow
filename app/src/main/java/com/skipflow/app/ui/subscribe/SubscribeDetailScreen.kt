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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.ui.kit.Card
import com.skipflow.app.ui.kit.ConfirmDialog
import com.skipflow.app.ui.kit.Divider
import com.skipflow.app.ui.kit.Dot
import com.skipflow.app.ui.kit.Footnote
import com.skipflow.app.ui.kit.ListRow
import com.skipflow.app.ui.kit.Notice
import com.skipflow.app.ui.kit.Pill
import com.skipflow.app.ui.kit.PrimaryButton
import com.skipflow.app.ui.kit.Screen
import com.skipflow.app.ui.kit.SectionLabel
import com.skipflow.app.ui.kit.SwitchRow
import com.skipflow.app.ui.kit.Tone
import com.skipflow.app.ui.kit.rememberTapFeedback
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.util.relativeTime

/**
 * 订阅详情。
 *
 * 顺序按「用户关心什么」排：先看它现在有没有生效，再看能对它做什么，
 * 版本号 / 包名 / 签名这些技术字段收进默认折叠的「高级信息」。
 * 移除是危险动作，放在页底、独立按钮、并走确认弹层。
 */
@Composable
fun SubscriptionDetailScreen(
    sub: RuleSubscription,
    pkg: RulePackage?,
    checking: Boolean,
    onBack: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onAutoUpdateChange: (Boolean) -> Unit,
    onCheckNow: () -> Unit,
    /** 检查发现的远端新版本；非空时显示「更新到 vX」。 */
    pendingVersion: String?,
    onUpdate: () -> Unit,
    switchStates: Map<String, Boolean>,
    onSwitchChange: (switchId: String, on: Boolean) -> Unit,
    onViewRules: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    bottomInset: Dp,
) {
    val p = LocalPalette.current
    val feedback = rememberTapFeedback()
    var confirmRemove by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }

    val official = sub.url.contains("20f11c/skipflow")
    val failed = sub.lastError != null
    val ruleCount = pkg?.rules?.size ?: sub.ruleCount
    val stateText = when {
        !sub.enabled -> "已停用"
        failed -> "更新失败"
        else -> "生效中"
    }

    Screen(title = "订阅详情", onBack = onBack, bottomInset = bottomInset) {
        Card {
            Row(
                modifier = Modifier.fillMaxWidth().padding(AppSpace.l),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = sub.name,
                            style = AppType.title,
                            color = p.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(AppSpace.s))
                        Pill(text = if (official) "官方源" else "第三方源")
                    }
                    Spacer(Modifier.height(AppSpace.xs))
                    Text(
                        text = prettyUrl(sub.url),
                        style = AppType.caption,
                        color = p.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 方案 §5.2「规则详情」第一组：基本信息（名称、包名、版本、来源）
        SectionLabel("规则信息")
        Card {
            Row(
                modifier = Modifier.fillMaxWidth().padding(AppSpace.l),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Dot(
                    color = when {
                        !sub.enabled -> p.track
                        failed -> p.danger
                        else -> p.success
                    },
                    size = 9.dp,
                )
                Spacer(Modifier.width(AppSpace.m))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stateText,
                        style = AppType.row,
                        color = if (failed) p.danger else p.ink,
                    )
                    Spacer(Modifier.height(AppSpace.xs))
                    Text(
                        text = buildString {
                            val v = sub.version ?: pkg?.version
                            if (v != null) append("v").append(v).append(" · ")
                            append("上次检查 ${relativeTime(sub.lastCheckedAt)}")
                            if (ruleCount > 0) append(" · $ruleCount 条规则")
                        },
                        style = AppType.caption,
                        color = p.inkMuted,
                    )
                }
            }
        }

        if (failed) {
            Spacer(Modifier.height(AppSpace.m))
            Notice(text = "上次更新失败：${sub.lastError}", tone = Tone.Danger)
        }
        if (pkg != null && pkg.warnings.isNotEmpty()) {
            Spacer(Modifier.height(AppSpace.m))
            Notice(text = pkg.warnings.joinToString("\n") { "· $it" }, tone = Tone.Danger)
        }

        // 功能开关放详情页顶层：这是日常要切的东西，
        // 藏在「查看/编辑规则」里要点两层，不合适。
        val switches = pkg?.switches.orEmpty()
        if (switches.isNotEmpty()) {
            SectionLabel("行为开关")
            Card {
                switches.forEachIndexed { index, sw ->
                    if (index > 0) Divider()
                    SwitchRow(
                        title = sw.label,
                        subtitle = sw.description.ifBlank { null },
                        checked = switchStates[sw.id] ?: sw.defaultOn,
                        onCheckedChange = { on -> onSwitchChange(sw.id, on) },
                    )
                }
            }
        }

        // 方案 §5.2 第二组：行为开关（启用此源属于行为，不是更新策略）
        SectionLabel("行为")
        Card {
            SwitchRow(
                title = "启用此源",
                subtitle = "关闭后它的规则立即失效，但配置保留",
                checked = sub.enabled,
                onCheckedChange = onToggle,
            )
        }

        // 方案 §5.2 第三组：更新与缓存。
        // 方案要求区分「检查更新」与「自动更新」，这里保持两个独立项。
        SectionLabel("更新与缓存")
        Card {
            SwitchRow(
                title = "自动检查更新",
                subtitle = "启动与手动刷新时顺带拉取",
                checked = sub.autoUpdate,
                onCheckedChange = onAutoUpdateChange,
            )
            Divider()
            ListRow(
                title = "立即检查更新",
                subtitle = "只比对版本，不会直接覆盖当前规则",
                value = if (checking) "检查中…" else null,
                onClick = onCheckNow,
            )
            if (pendingVersion != null) {
                Divider()
                ListRow(
                    title = "更新到 v$pendingVersion",
                    subtitle = "应用远端规则并覆盖本地缓存",
                    valueTone = Tone.Ink,
                    onClick = onUpdate,
                )
            }
            Divider()
            ListRow(
                title = "查看 / 编辑规则",
                subtitle = "查看每条规则的判据与动作，可修改关键词",
                onClick = onViewRules,
            )
            Divider()
            ListRow(
                title = "编辑订阅地址",
                subtitle = "规则文件改名后在这里改 URL",
                onClick = onEdit,
            )
        }

        // 方案 §5.2 第四组：高级信息（URL、包名等不常用信息）
        SectionLabel("高级信息")
        Card {
            ListRow(
                title = "详情",
                subtitle = "版本 · 包名 · 签名",
                value = if (advanced) "收起" else "展开",
                showChevron = false,
                onClick = { advanced = !advanced },
            )
            if (advanced) {
                Divider()
                ListRow(
                    title = "版本",
                    value = sub.version ?: pkg?.version ?: "—",
                    showChevron = false,
                )
                Divider()
                ListRow(
                    title = "最低 App 版本",
                    value = pkg?.minAppVersion ?: sub.minAppVersion ?: "不限",
                    showChevron = false,
                )
                Divider()
                ListRow(
                    title = "包名匹配",
                    value = pkg?.packageName ?: "—",
                    showChevron = false,
                )
                if (pkg?.signed == true || sub.signed) {
                    Divider()
                    ListRow(
                        title = "来源签名",
                        value = "官方签名",
                        valueTone = Tone.Success,
                        showChevron = false,
                    )
                }
            }
        }

        Spacer(Modifier.height(AppSpace.xxl))
        Column(modifier = Modifier.padding(horizontal = AppSpace.l)) {
            PrimaryButton(
                text = "移除规则源",
                danger = true,
                onClick = {
                    feedback.strong()
                    confirmRemove = true
                },
            )
        }
        Footnote("第三方源无需签名；规则只做声明式判据，不执行任何远程代码。")
    }

    ConfirmDialog(
        visible = confirmRemove,
        title = "移除「${sub.name}」？",
        message = "移除后这个源的规则立即失效，已续播的统计不会被删除。",
        confirmLabel = "移除",
        destructive = true,
        onConfirm = {
            confirmRemove = false
            onRemove()
        },
        onDismiss = { confirmRemove = false },
    )
}

/** 长 URL 压成「仓库 / 路径」的形式，详情页不用横向滚动。 */
private fun prettyUrl(url: String): String = url
    .removePrefix("https://")
    .removePrefix("http://")
    .replace("cdn.jsdelivr.net/gh/", "")
    .replace("raw.githubusercontent.com/", "")
