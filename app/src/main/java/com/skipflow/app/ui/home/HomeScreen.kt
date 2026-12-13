package com.skipflow.app.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.ui.components.rememberAppIcon
import com.skipflow.app.ui.kit.Card
import com.skipflow.app.ui.kit.Divider
import com.skipflow.app.ui.kit.Dot
import com.skipflow.app.ui.kit.ListRow
import com.skipflow.app.ui.kit.PrimaryButton
import com.skipflow.app.ui.kit.Screen
import com.skipflow.app.ui.kit.SectionLabel
import com.skipflow.app.ui.kit.Tone
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette

/** 一条授权状态：客观事实，用户只能去系统里改，所以整行可点。 */
data class PermissionRow(
    val title: String,
    val subtitle: String?,
    val value: String,
    val ok: Boolean,
    val onClick: () -> Unit,
)

/** 统计里的一个应用。 */
data class StatItem(
    val label: String,
    val packageName: String,
    val short: String,
    val count: Int,
    val fallbackColor: Color,
)

/**
 * 首页。整屏只回答一个问题：现在生效吗。
 *
 * - 生效：状态卡用淡蓝底，圆点是强调色——这是全 App 唯一一处大面积着色面
 * - 不生效：卡片退回白底，把「怎么修」的那一步直接放进卡里
 * 下面的三组内容语义分开：用户偏好（开关）、系统授权（只能去系统改）、已发生的事实（统计）。
 */
@Composable
fun HomeScreen(
    running: Boolean,
    headline: String,
    subtitle: String,
    permissions: List<PermissionRow>,
    stats: List<StatItem>,
    statsFootnote: String,
    /** 规则概览：方案 §5.1 第 4 项，显示已启用规则与状态。 */
    ruleSummary: String,
    ruleStatus: String,
    /** 最近活动：方案 §5.1 第 5 项，展示最近几条记录。 */
    recentActivity: List<String>,
    actionLabel: String?,
    onOpenSources: () -> Unit,
    onOpenLog: () -> Unit,
    onAction: () -> Unit,
    onStatusClick: () -> Unit,
    bottomInset: Dp,
) {
    val p = LocalPalette.current
    Screen(title = "SkipFlow", bottomInset = bottomInset) {
        Spacer(Modifier.height(AppSpace.xs))

        // —— 主状态区：全屏唯一的品牌色面 ——
        // 方案 §5.1 要求「运行状态成为第一视觉重点」，所以运行中用饱和的
        // brandSurface（不是淡色底），让它在深色背景上一眼就能看到。
        // 未运行时不铺满品牌色 —— 那会让人误以为一切正常。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpace.l)
                .clip(AppShape.card)
                .background(if (running) p.brandSurface else p.card)
                .then(
                    if (running || p.isDark) Modifier
                    else Modifier.border(1.dp, p.hairline, AppShape.card),
                )
                .clickable(
                    role = Role.Button,
                    onClickLabel = "打开无障碍设置",
                    onClick = onStatusClick,
                )
                .semantics(mergeDescendants = true) {}
                .padding(AppSpace.xl),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Box(modifier = Modifier.padding(top = 9.dp)) {
                    // 圆点用品牌蓝：运行中是实心亮点，暂停时退回轨道色
                    Dot(color = if (running) p.brandGradientStart else p.track, size = 9.dp)
                }
                Spacer(Modifier.width(AppSpace.m))
                Column {
                    Text(
                        text = headline,
                        style = AppType.title,
                        color = if (running) Color.White else p.ink,
                    )
                    Spacer(Modifier.height(AppSpace.xs))
                    Text(
                        text = subtitle,
                        style = AppType.note,
                        color = if (running) Color(0xCCFFFFFF) else p.inkSoft,
                    )
                }
            }
            if (actionLabel != null) {
                Spacer(Modifier.height(AppSpace.l))
                PrimaryButton(text = actionLabel, onClick = onAction)
            }
        }

        // —— 规则概览：方案 §5.1 第 4 项 ——
        SectionLabel("规则")
        Card {
            ListRow(
                title = ruleSummary,
                subtitle = ruleStatus,
                onClick = onOpenSources,
            )
        }

        SectionLabel("其他权限")
        Card {
            permissions.forEachIndexed { index, row ->
                if (index > 0) Divider()
                ListRow(
                    title = row.title,
                    subtitle = row.subtitle,
                    value = row.value,
                    valueTone = if (row.ok) Tone.Success else Tone.Danger,
                    onClick = row.onClick,
                )
            }
        }

        SectionLabel("本周续播", trailing = "本周")
        Card {
            Column(modifier = Modifier.padding(vertical = AppSpace.l)) {
                if (stats.isEmpty()) {
                    Text(
                        text = "还没有记录。播完一集后，这里会显示续播过的应用。",
                        style = AppType.note,
                        color = p.inkMuted,
                        modifier = Modifier.padding(horizontal = AppSpace.l),
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpace.m),
                        horizontalArrangement = Arrangement.spacedBy(AppSpace.m),
                    ) {
                        stats.forEach { item -> StatCell(item, Modifier.weight(1f)) }
                    }
                }
                if (statsFootnote.isNotEmpty()) {
                    Spacer(Modifier.height(AppSpace.m))
                    Text(
                        text = statsFootnote,
                        style = AppType.caption,
                        color = p.inkMuted,
                        modifier = Modifier.padding(horizontal = AppSpace.l),
                    )
                }
            }
        }

        // —— 最近活动：方案 §5.1 第 5 项，最多几条 + 查看全部 ——
        if (recentActivity.isNotEmpty()) {
            SectionLabel("最近活动", trailing = "查看全部")
            Card {
                recentActivity.take(3).forEachIndexed { index, line ->
                    if (index > 0) Divider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(AppSpace.l),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = line,
                            style = AppType.note,
                            color = p.inkSoft,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (recentActivity.size > 3) {
                    Divider()
                    ListRow(title = "查看全部", value = "${recentActivity.size} 条", onClick = onOpenLog)
                } else {
                    Divider()
                    ListRow(title = "打开运行日志", onClick = onOpenLog)
                }
            }
        }
    }
}

@Composable
private fun StatCell(item: StatItem, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        AppIconTile(item)
        Spacer(Modifier.height(6.dp))
        Text(text = "${item.count} 次", style = AppType.number, color = p.ink)
        Spacer(Modifier.height(2.dp))
        Text(
            text = item.label,
            style = AppType.caption,
            color = p.inkMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** 40dp 圆角图标：优先画目标 App 的真实图标，取不到才退回「纯色块 + 一个字」。 */
@Composable
private fun AppIconTile(item: StatItem) {
    val density = LocalDensity.current
    val sizePx = with(density) { 40.dp.roundToPx() }
    val icon = rememberAppIcon(item.packageName, sizePx)
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(if (icon == null) item.fallbackColor else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(40.dp))
        } else {
            Text(
                text = item.short,
                style = AppType.heading,
                color = Color.White,
            )
        }
    }
}
