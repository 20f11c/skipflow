package com.skipflow.app.ui.subscribe

import androidx.compose.material3.Icon
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.Icons
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.kit.GradientButton
import com.skipflow.app.ui.kit.StatusBadge
import com.skipflow.app.rules.RulePackage
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.ui.components.rememberAppIcon
import com.skipflow.app.ui.kit.Card
import com.skipflow.app.ui.kit.Chevron
import com.skipflow.app.ui.kit.CompactButton
import com.skipflow.app.ui.kit.Divider
import com.skipflow.app.ui.kit.Dot
import com.skipflow.app.ui.kit.EmptyState
import com.skipflow.app.ui.kit.Footnote
import com.skipflow.app.ui.kit.Screen
import com.skipflow.app.ui.kit.SecondaryButton
import com.skipflow.app.ui.kit.SectionLabel
import com.skipflow.app.ui.kit.Toggle
import com.skipflow.app.ui.kit.rememberTapFeedback
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.util.relativeTime
import androidx.compose.ui.graphics.Color

/**
 * 订阅列表。
 *
 * 这一页之前的毛病是「信息给开发者看」：行里写域名、条数、版本号，
 * 用户其实只想知道「这个源现在在不在用」。所以现在一行只有两件事：
 * **名字** 和 **状态**（生效中 / 已停用 / 更新失败），失败行就地给「重试」。
 * 版本、包名、签名这些挪到详情页的「高级信息」里。
 */
@Composable
fun SubscribeScreen(
    subscriptions: List<RuleSubscription>,
    checking: Boolean,
    /** subId → 远端新版本号。检查发现更新时填充，更新后清空。 */
    pendingUpdates: Map<String, String>,
    lastCheckedText: String,
    onRefreshAll: () -> Unit,
    onAdd: () -> Unit,
    onRestoreOfficial: () -> Unit,
    onToggle: (RuleSubscription, Boolean) -> Unit,
    onOpen: (RuleSubscription) -> Unit,
    onRetry: (RuleSubscription) -> Unit,
    onUpdate: (RuleSubscription) -> Unit,
    /** 每个源的规则包（用于内联开关）。 */
    packages: Map<String, RulePackage?> = emptyMap(),
    /** 每个源的开关状态：subId → (switchId → on)。 */
    switchStates: Map<String, Map<String, Boolean>> = emptyMap(),
    onSwitchChange: (RuleSubscription, String, Boolean) -> Unit = { _, _, _ -> },
    bottomInset: Dp,
) {
    val p = LocalPalette.current
    val enabledCount = subscriptions.count { it.enabled }
    val empty = subscriptions.isEmpty()

    Screen(title = "订阅", bottomInset = bottomInset) {
        Card {
            Row(
                modifier = Modifier.fillMaxWidth().padding(AppSpace.l),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (empty) "还没有规则源" else "$enabledCount 个源生效",
                        style = AppType.row,
                        color = p.ink,
                    )
                    Spacer(Modifier.height(AppSpace.xs))
                    Text(
                        text = if (empty) {
                            "添加一个地址，或直接恢复内置官方源"
                        } else {
                            "最近检查 $lastCheckedText"
                        },
                        style = AppType.caption,
                        color = p.inkMuted,
                    )
                }
                Spacer(Modifier.width(AppSpace.m))
                CompactButton(
                    text = if (checking) "检查中…" else "全部检查",
                    onClick = onRefreshAll,
                    enabled = !checking && !empty,
                )
            }
        }

        if (empty) {
            Spacer(Modifier.height(AppSpace.m))
            Card {
                EmptyState(
                    title = "恢复内置规则就能开始",
                    message = "规则源是一段 JSON 地址，说明「看到什么文案就做什么动作」。红果与抖音两条官方规则已内置，随时可以恢复。",
                    actionLabel = "恢复内置规则",
                    onAction = onRestoreOfficial,
                )
            }
        } else {
            SectionLabel("规则来源")
            Card {
                subscriptions.forEachIndexed { index, sub ->
                    if (index > 0) Divider()
                    SourceRow(
                        sub = sub,
                        pkg = packages[sub.id],
                        switchStates = switchStates[sub.id].orEmpty(),
                        pendingVersion = pendingUpdates[sub.id],
                        onToggle = { onToggle(sub, it) },
                        onOpen = { onOpen(sub) },
                        onRetry = { onRetry(sub) },
                        onUpdate = { onUpdate(sub) },
                        onSwitchChange = { swId, on -> onSwitchChange(sub, swId, on) },
                    )
                }
            }
        }

        Spacer(Modifier.height(AppSpace.xl))
        Column(modifier = Modifier.padding(horizontal = AppSpace.l)) {
            // 设计稿：底部是渐变按钮「+ 添加第三方规则」
            GradientButton(
                text = "添加第三方规则",
                onClick = onAdd,
                leading = {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                },
            )
        }
        Footnote(
            "规则源只在本机解析，不执行远程代码，也拿不到你的剪贴板和账号。" +
                "规则文件改名后，回这里点开对应源改地址即可。",
        )
    }
}

@Composable
private fun SourceRow(
    sub: RuleSubscription,
    pkg: RulePackage?,
    switchStates: Map<String, Boolean>,
    pendingVersion: String?,
    onToggle: (Boolean) -> Unit,
    onOpen: () -> Unit,
    onRetry: () -> Unit,
    onUpdate: () -> Unit,
    onSwitchChange: (String, Boolean) -> Unit,
) {
    val p = LocalPalette.current
    val feedback = rememberTapFeedback()
    val failed = sub.lastError != null && sub.enabled

    // 官方源 id 即包名，可直接取目标 App 图标
    val density = LocalDensity.current
    val iconPx = with(density) { 40.dp.roundToPx() }
    val appIcon = if (sub.id.contains('.') && !sub.id.startsWith("http")) {
        rememberAppIcon(sub.id, iconPx)
    } else null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AppSpace.l, vertical = AppSpace.s),
    ) {
        // ① 头部：应用图标 + 名称/版本 + 运行状态徽章
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AppShape.button)
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(vertical = AppSpace.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(p.sunken),
                contentAlignment = Alignment.Center,
            ) {
                if (appIcon != null) {
                    Image(bitmap = appIcon, contentDescription = null, modifier = Modifier.size(40.dp))
                } else {
                    Icon(
                        Icons.Outlined.Description,
                        contentDescription = null,
                        tint = p.inkMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(AppSpace.m))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sub.name,
                    style = AppType.row,
                    color = p.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = sub.version?.let { "v$it" } ?: "第三方源",
                    style = AppType.caption,
                    color = p.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(AppSpace.s))
            StatusBadge(
                text = when {
                    failed -> "更新失败"
                    sub.enabled -> "运行中"
                    else -> "已停用"
                },
                color = when {
                    failed -> p.danger
                    sub.enabled -> p.success
                    else -> p.inkMuted
                },
            )
        }

        // ② 内联开关（设计稿：开关直接列在卡片里，不用点进详情）
        val switches = pkg?.switches.orEmpty()
        if (switches.isNotEmpty() && sub.enabled) {
            Spacer(Modifier.height(AppSpace.xs))
            switches.forEach { sw ->
                InlineSwitchRow(
                    label = sw.label,
                    checked = switchStates[sw.id] ?: sw.defaultOn,
                    onCheckedChange = { on -> onSwitchChange(sw.id, on) },
                )
            }
        }

        // ③ 底部：最后检查时间 + 重试/更新 + 启用开关
        Spacer(Modifier.height(AppSpace.s))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "最后检查 · ${relativeTime(sub.lastCheckedAt)}",
                style = AppType.caption,
                color = p.inkMuted,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            if (failed) {
                Text(
                    text = "重试",
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = p.danger,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { feedback.tap(); onRetry() }
                        .padding(horizontal = AppSpace.s, vertical = 2.dp),
                )
            }
            if (pendingVersion != null) {
                Spacer(Modifier.width(AppSpace.xs))
                Text(
                    text = "更新到 v$pendingVersion",
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = p.tintText,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { feedback.tap(); onUpdate() }
                        .padding(horizontal = AppSpace.s, vertical = 2.dp),
                )
            }
            Spacer(Modifier.width(AppSpace.s))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Switch) { feedback.tap(); onToggle(!sub.enabled) }
                    .padding(2.dp),
            ) {
                Toggle(checked = sub.enabled)
            }
        }
    }
}

/** 内联开关行：图标 + 文案 + 开关（设计稿订阅卡片里的那几行）。 */
@Composable
private fun InlineSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val p = LocalPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.PlayArrow,
            contentDescription = null,
            tint = if (checked) p.tintText else p.inkMuted,
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(AppSpace.s))
        Text(
            text = label,
            style = AppType.body,
            color = if (checked) p.ink else p.inkMuted,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(role = Role.Switch) { onCheckedChange(!checked) }
                .padding(2.dp),
        ) {
            Toggle(checked = checked)
        }
    }
}

/** 一行状态说明。技术字段（版本/条数）只在生效时带一个条数，其余都进详情。 */
/**
 * 一行状态：停用 / 失败优先，其余显示版本 · 条数 · 上次检查时间。
 *
 * 不显示「有新版本」——fetch 成功就会直接落盘更新，检查完即最新，
 * 这个状态没有停留窗口。用户真正需要的是「当前版本是什么」和「多久没检查了」。
 */
private fun statusOf(sub: RuleSubscription): String {
    if (!sub.enabled) {
        return if (sub.lastError != null) "已停用 · 上次更新失败" else "已停用"
    }
    if (sub.lastError != null) return "更新失败 · ${sub.lastError}"

    return buildString {
        if (sub.version != null) {
            append("v").append(sub.version)
            if (sub.ruleCount > 0) append(" · ").append(sub.ruleCount).append(" 条")
            append(" · ")
        } else {
            append("生效中 · ")
        }
        append(if (sub.lastCheckedAt > 0) relativeTime(sub.lastCheckedAt) else "从未检查")
    }
}

private val RetryShape = RoundedCornerShape(8.dp)
