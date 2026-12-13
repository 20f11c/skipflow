package com.skipflow.app.ui.home

import androidx.compose.ui.unit.sp
import com.skipflow.app.ui.kit.GradientButton
import com.skipflow.app.ui.kit.Chevron
import com.skipflow.app.ui.components.PowerRing
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.Icons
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
    /** 今日总数（设计稿：已跳过广告 N 次）。 */
    totalToday: Int,
    /** 平均响应耗时文案（真实测量，不是估算）。 */
    avgLatencyText: String,
    /** 柱状图数据 0..1。 */
    weeklyBars: List<Float>,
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

        // ① 电源环 + 状态标题（设计稿的核心视觉）
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(AppSpace.s))
            PowerRing(
                running = running,
                size = 168.dp,
                gradientStart = p.brandGradientStart,
                gradientEnd = p.brandGradientEnd,
                idleColor = p.inkMuted,
            )
            Spacer(Modifier.height(AppSpace.l))
            Text(
                text = headline,
                style = AppType.title,
                color = p.ink,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(AppSpace.xs))
            Text(
                text = subtitle,
                style = AppType.note,
                color = p.inkSoft,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = AppSpace.xl),
            )
        }

        // ② 主操作：渐变按钮（运行中显示暂停，否则显示启用）
        Spacer(Modifier.height(AppSpace.xl))
        GradientButton(
            text = actionLabel ?: if (running) "暂停自动化" else "启用自动化",
            onClick = if (actionLabel != null) onAction else onStatusClick,
            modifier = Modifier.padding(horizontal = AppSpace.l),
            leading = {
                Icon(
                    imageVector = if (running) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            },
        )

        // ③ 应用状态卡列表（设计稿：每个应用一行，非数字统计）
        if (stats.isNotEmpty()) {
            SectionLabel("正在运行")
            Card {
                stats.forEachIndexed { index, item ->
                    if (index > 0) Divider()
                    AppStatusRow(
                        item = item,
                        running = running,
                        onClick = onOpenSources,
                    )
                }
            }
        }

        // ④ 今日运行统计（设计稿：数字 + 柱状图）
        SectionLabel("今日运行统计")
        Card {
            Column(modifier = Modifier.padding(AppSpace.l)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("已跳过广告", style = AppType.caption, color = p.inkMuted)
                        Spacer(Modifier.height(AppSpace.xs))
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = "$totalToday",
                                style = AppType.display.copy(fontSize = 30.sp),
                                color = p.ink,
                            )
                            Text(
                                text = " 次",
                                style = AppType.note,
                                color = p.inkMuted,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        // 这里原来显示「节省时间」，但那个数字是编的：
                        // 节省时间需要知道广告原本多长，而绝大多数信息流广告
                        // 读不到倒计时（实测 949 个快照只有 6 个带秒数，还都是
                        // 「3s 后可上滑」的滑动锁）。换成真实可测的响应耗时。
                        Text("平均响应", style = AppType.caption, color = p.inkMuted)
                        Spacer(Modifier.height(AppSpace.xs))
                        Text(
                            text = avgLatencyText,
                            style = AppType.heading,
                            color = p.ink,
                        )
                    }
                    WeeklyBars(
                        values = weeklyBars,
                        startColor = p.brandGradientStart,
                        endColor = p.brandGradientEnd,
                    )
                }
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

        // ⑤ 最近活动 —— 这也是运行日志的唯一入口。
        // 日志是低频的诊断工具，不值得占一个一级 tab；但用户遇到问题时
        // 需要能从这里进去，所以「最近几条 + 查看全部」是它的自然入口。
        SectionLabel("最近活动")
        Card {
            if (recentActivity.isEmpty()) {
                Column(modifier = Modifier.fillMaxWidth().padding(AppSpace.l)) {
                    Text(
                        text = "还没有运行记录",
                        style = AppType.row,
                        color = p.ink,
                    )
                    Spacer(Modifier.height(AppSpace.xs))
                    Text(
                        text = "规则命中并执行动作后，这里会显示最近几条",
                        style = AppType.caption,
                        color = p.inkMuted,
                    )
                }
                Divider()
            } else {
                recentActivity.take(3).forEach { line ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpace.l, vertical = AppSpace.m),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = line,
                            style = AppType.note,
                            color = p.inkSoft,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Divider()
                }
            }
            ListRow(title = "查看全部日志", onClick = onOpenLog)
        }

        // ⑥ 其他权限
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

        Spacer(Modifier.height(AppSpace.xl))
    }
}

/** 单个应用的状态卡行：图标 + 名称 + 运行状态 + 右侧绿点。 */
@Composable
private fun AppStatusRow(
    item: StatItem,
    running: Boolean,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val density = LocalDensity.current
    val iconPx = with(density) { 38.dp.roundToPx() }
    val icon = rememberAppIcon(item.packageName, iconPx)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = AppSpace.l, vertical = AppSpace.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (icon == null) item.fallbackColor else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) {
                Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(38.dp))
            } else {
                Text(text = item.short, style = AppType.heading, color = Color.White)
            }
        }
        Spacer(Modifier.width(AppSpace.m))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = item.label, style = AppType.row, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (running) "运行中 · 已处理 ${item.count} 次" else "已暂停",
                style = AppType.caption,
                color = p.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(AppSpace.s))
        // 状态点：运行中绿色，暂停灰色。同时右侧有箭头表示可进入
        Dot(color = if (running) p.success else p.track, size = 7.dp)
        Spacer(Modifier.width(AppSpace.s))
        Chevron(color = p.inkMuted)
    }
}

/** 今日统计旁的小柱状图（设计稿右下角那组柱子）。 */
@Composable
private fun WeeklyBars(
    values: List<Float>,
    startColor: Color,
    endColor: Color,
) {
    if (values.isEmpty()) return
    Row(
        modifier = Modifier.height(36.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        values.forEach { v ->
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .height((8 + v * 28).dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Brush.verticalGradient(listOf(endColor, startColor))),
            )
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
