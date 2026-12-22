package com.skipflow.app.ui.home

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skipflow.app.R
import com.skipflow.app.ui.components.rememberAppIcon
import com.skipflow.app.ui.components.StatusGlyph
import com.skipflow.app.ui.components.StatusGlyphState
import com.skipflow.app.ui.kit.BrandMark
import com.skipflow.app.ui.kit.Chevron
import com.skipflow.app.ui.kit.CircleIconButton
import com.skipflow.app.ui.kit.Dot
import com.skipflow.app.ui.kit.V3Card
import com.skipflow.app.ui.kit.V3Container
import com.skipflow.app.ui.kit.V3SectionLabel
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import java.util.Calendar

/** 一条授权状态：客观事实，用户只能去系统里改。 */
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
 * 首页（Bento Console）：6 栏栅格，主卡不是最大的卡片，而是唯一的控制面。
 * 今日跳过 / 平均响应 / 7 天趋势 / 权限 / 应用 / 最近活动各占一个磁贴。
 */
@Composable
fun HomeScreen(
    running: Boolean,
    status: StatusGlyphState,
    subtitle: String,
    permissions: List<PermissionRow>,
    stats: List<StatItem>,
    statsFootnote: String,
    totalToday: Int,
    avgLatencyText: String,
    weeklyCounts: List<Int>,
    ruleSummary: String,
    ruleStatus: String,
    recentActivity: List<String>,
    onOpenSources: () -> Unit,
    onOpenLog: () -> Unit,
    onStatusClick: () -> Unit,
    bottomInset: Dp,
    // 可选主操作覆盖：例如「无障碍已连接但没有启用的规则源」时需要指向规则源而不是无障碍设置。
    statusActionLabel: String? = null,
    onStatusAction: (() -> Unit)? = null,
    // 「权限」卡的无障碍就绪状态独立于整体自动化状态：没有启用规则源时自动化暂停，但无障碍本身可能已连接。
    a11yConnected: Boolean = running,
) {
    val p = LocalPalette.current
    val paused = status == StatusGlyphState.Paused
    val heroAction = onStatusAction ?: if (paused) onStatusClick else null
    val heroActionLabel = when {
        onStatusAction != null -> statusActionLabel ?: stringResource(R.string.home_cd_start)
        paused -> stringResource(R.string.home_cd_start)
        else -> null
    }

    V3Container(bottomInset = bottomInset) {
        // 顶栏
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandMark(size = 34.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                text = "SkipFlow",
                style = AppType.title.copy(fontWeight = FontWeight.Bold),
                color = p.ink,
                modifier = Modifier.weight(1f),
            )
            CircleIconButton(
                icon = Icons.Outlined.Schedule,
                label = stringResource(R.string.run_log_title),
                onClick = onOpenLog,
            )
        }
        Spacer(Modifier.height(14.dp))

        // 窄屏（约 340dp 以下）或系统大字体时，并排 Bento 改为纵向堆叠，避免固定高度截断。
        val configuration = LocalConfiguration.current
        val compact = configuration.screenWidthDp < 340 || configuration.fontScale >= 1.3f

        if (compact) {
            HeroCard(
                status = status,
                subtitle = subtitle,
                onAction = heroAction,
                actionLabel = heroActionLabel,
                modifier = Modifier.fillMaxWidth().heightIn(min = 168.dp),
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 92.dp)
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TodayCard(
                    totalToday = totalToday,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                AvgCard(
                    avgLatencyText = avgLatencyText,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
            Spacer(Modifier.height(10.dp))
            TrendCard(
                counts = weeklyCounts,
                modifier = Modifier.fillMaxWidth().heightIn(min = 128.dp),
            )
            Spacer(Modifier.height(10.dp))
            PermissionCard(
                permissions = permissions,
                a11yReady = a11yConnected,
                onStatusClick = onStatusClick,
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
            )
        } else {
            // Bento 第二行：状态主卡 + 右列两张读数卡
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 206.dp)
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HeroCard(
                    status = status,
                    subtitle = subtitle,
                    onAction = heroAction,
                    actionLabel = heroActionLabel,
                    modifier = Modifier.weight(1.62f).fillMaxHeight(),
                )
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TodayCard(
                        totalToday = totalToday,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    AvgCard(
                        avgLatencyText = avgLatencyText,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            // Bento 第三行：趋势 + 权限
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 130.dp)
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TrendCard(
                    counts = weeklyCounts,
                    modifier = Modifier.weight(1.62f).fillMaxHeight(),
                )
                PermissionCard(
                    permissions = permissions,
                    a11yReady = a11yConnected,
                    onStatusClick = onStatusClick,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }

        // 我的应用
        V3SectionLabel(
            title = stringResource(R.string.home_my_apps),
            trailing = stringResource(R.string.home_manage),
            trailingTint = true,
            onClick = onOpenSources,
        )
        if (stats.isEmpty()) {
            V3Card {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.home_no_apps), style = AppType.row, color = p.ink)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        stringResource(R.string.home_no_apps_desc),
                        style = AppType.caption,
                        color = p.inkMuted,
                    )
                }
            }
        } else {
            // 窄屏/大字体下应用磁贴改为单列，避免应用名与「今日 N 次」被截断。
            val columns = if (compact) 1 else 2
            stats.take(4).chunked(columns).forEachIndexed { rowIndex, pair ->
                if (rowIndex > 0) Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    pair.forEach { item ->
                        AppTile(
                            item = item,
                            running = running,
                            onClick = onOpenSources,
                            modifier = if (columns == 1) {
                                Modifier.fillMaxWidth().heightIn(min = 124.dp)
                            } else {
                                Modifier.weight(1f).heightIn(min = 124.dp)
                            },
                        )
                    }
                    if (columns > 1 && pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        // 最近活动
        V3SectionLabel(
            title = stringResource(R.string.home_recent_activity),
            trailing = stringResource(R.string.home_all_logs),
            trailingTint = true,
            onClick = onOpenLog,
        )
        if (recentActivity.isEmpty()) {
            V3Card {
                Text(
                    text = stringResource(R.string.home_no_events),
                    style = AppType.note,
                    color = p.inkMuted,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                recentActivity.take(2).forEachIndexed { index, line ->
                    if (index > 0) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(p.hairline.copy(alpha = 0.65f)),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button, onClick = onOpenLog)
                            .padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Dot(color = if (index == 0) p.tint else p.success, size = 6.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = line,
                            style = AppType.note,
                            color = p.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = statsFootnote,
            style = AppType.caption,
            color = p.inkMuted,
            modifier = Modifier.padding(start = 2.dp),
        )
    }
}

@Composable
private fun TodayCard(totalToday: Int, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    V3Card(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.home_today_skipped),
                style = AppType.caption,
                color = p.inkMuted,
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = totalToday.toString(),
                    style = AppType.display.copy(fontSize = 27.sp, lineHeight = 30.sp),
                    color = p.ink,
                    maxLines = 1,
                )
                Text(
                    text = stringResource(R.string.home_times_suffix),
                    style = AppType.caption,
                    color = p.inkMuted,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun AvgCard(avgLatencyText: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    V3Card(
        modifier = modifier,
        background = p.tintSoft,
        borderColor = p.tint.copy(alpha = 0.20f),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.home_avg_response),
                style = AppType.caption,
                color = p.inkSoft,
            )
            Text(
                text = avgLatencyText,
                style = AppType.title.copy(fontSize = 20.sp, lineHeight = 24.sp),
                color = p.tintText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HeroCard(
    status: StatusGlyphState,
    subtitle: String,
    onAction: (() -> Unit)?,
    actionLabel: String?,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val title = stringResource(
        when (status) {
            StatusGlyphState.Running -> R.string.home_status_running
            StatusGlyphState.Paused -> R.string.home_status_paused
            StatusGlyphState.Blocked -> R.string.state_cannot_run
        },
    )
    // Blocked 表示目标应用未安装；副标题不能继续显示「无障碍已连接 · N 个规则生效中」。
    val displaySubtitle = if (status == StatusGlyphState.Blocked) {
        stringResource(R.string.state_no_target)
    } else {
        subtitle
    }
    val glowTransition = rememberInfiniteTransition(label = "heroGlow")
    val glow by glowTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "heroGlowAmount",
    )
    val shape = AppShape.hero
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(p.hero.colors),
            )
            .then(
                if (onAction != null) {
                    Modifier.clickable(role = Role.Button, onClick = onAction)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val center = Offset(w * 0.5f, h * 0.5f)
            if (status == StatusGlyphState.Running) {
                val radius = w * 0.44f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            p.brandGradientEnd.copy(alpha = 0.10f + 0.09f * glow),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            } else if (status == StatusGlyphState.Blocked) {
                val radius = w * 0.42f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(p.warn.copy(alpha = 0.10f), Color.Transparent),
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            }
            drawCircle(
                color = Color.White.copy(alpha = 0.055f),
                radius = w * 0.46f,
                center = Offset(w * 0.98f, h * 0.08f),
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.045f),
                radius = w * 0.28f,
                center = Offset(w * 0.90f, h * 0.42f),
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
        ) {
            Text(
                text = title,
                style = AppType.heading.copy(fontSize = 15.sp, lineHeight = 20.sp),
                color = Color.White.copy(alpha = 0.88f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            StatusGlyph(
                state = status,
                width = 108.dp,
                height = 52.dp,
                contentDescription = null,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = displaySubtitle,
                style = AppType.caption,
                color = Color.White.copy(alpha = 0.78f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            if (onAction != null && actionLabel != null) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = actionLabel,
                        style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(2.dp))
                    Chevron(color = Color.White, size = 9.dp)
                }
            }
        }
    }
}

@Composable
private fun TrendCard(counts: List<Int>, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val data = counts.takeLast(7).ifEmpty { List(7) { 0 } }
    val max = (data.maxOrNull() ?: 0).coerceAtLeast(1)
    val total = data.sum()
    val labels = weekdayLabels(data.size, stringArrayResource(R.array.weekdays_short))
    V3Card(modifier = modifier) {
        Column(Modifier.fillMaxSize().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.home_trend_7d),
                    style = AppType.note.copy(fontWeight = FontWeight.Medium),
                    color = p.ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.home_trend_total, total),
                    style = AppType.caption,
                    color = p.inkMuted,
                )
            }
            Spacer(Modifier.height(8.dp))
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                data.forEachIndexed { index, count ->
                    val today = index == data.lastIndex
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.Bottom,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height((4 + count * 32f / max).dp)
                                .clip(RoundedCornerShape(50))
                                .background(
                                    p.tint.copy(
                                        alpha = if (today) 1f else if (p.isDark) 0.42f else 0.25f,
                                    ),
                                ),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = labels.getOrElse(index) { "" },
                            style = AppType.caption.copy(fontSize = 12.sp, lineHeight = 14.sp),
                            color = if (today) p.inkSoft else p.inkMuted,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

private fun weekdayLabels(count: Int, names: Array<String>): List<String> {
    val today = Calendar.getInstance()
    return List(count) { i ->
        val cal = today.clone() as Calendar
        cal.add(Calendar.DAY_OF_YEAR, -(count - 1 - i))
        names[cal.get(Calendar.DAY_OF_WEEK) - 1]
    }
}

@Composable
private fun PermissionCard(
    permissions: List<PermissionRow>,
    a11yReady: Boolean,
    onStatusClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val total = permissions.size + 1
    val ready = permissions.count { it.ok } + if (a11yReady) 1 else 0
    val allOk = ready >= total
    val tone = if (allOk) p.success else p.warn
    val bg = if (allOk) p.successSoft else p.warnSoft
    val onClick = permissions.firstOrNull { !it.ok }?.onClick ?: onStatusClick
    V3Card(
        modifier = modifier,
        background = bg,
        borderColor = tone.copy(alpha = 0.25f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = tone,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.home_permission),
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = tone,
                    modifier = Modifier.weight(1f),
                )
                Chevron(color = tone, size = 10.dp)
            }
            Column {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = ready.toString(),
                        style = AppType.title.copy(
                            fontSize = 22.sp,
                            lineHeight = 24.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (allOk) tone else p.ink,
                        maxLines = 1,
                    )
                    Text(
                        text = "/$total",
                        style = AppType.caption,
                        color = if (allOk) tone else p.inkMuted,
                        modifier = Modifier.padding(bottom = 1.dp),
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (allOk) {
                        stringResource(R.string.home_all_ok)
                    } else {
                        stringResource(R.string.home_pending)
                    },
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = if (allOk) tone else p.warn,
                )
            }
        }
    }
}

@Composable
private fun AppTile(
    item: StatItem,
    running: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    V3Card(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppStatIcon(item)
                Spacer(Modifier.weight(1f))
                Chevron(color = p.inkMuted, size = 11.dp)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = item.label,
                style = AppType.row.copy(fontWeight = FontWeight.SemiBold),
                color = p.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(color = if (running) p.success else p.track, size = 6.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    text = if (running) {
                        stringResource(R.string.home_app_running_format, item.count)
                    } else {
                        stringResource(R.string.home_app_paused_format, item.count)
                    },
                    style = AppType.caption,
                    color = p.inkMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AppStatIcon(item: StatItem) {
    val px = with(LocalDensity.current) { 40.dp.roundToPx() }
    val icon = rememberAppIcon(item.packageName, px)
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (icon == null) item.fallbackColor else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = null,
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)),
            )
        } else {
            Text(
                text = item.short,
                style = AppType.heading,
                color = Color.White,
            )
        }
    }
}
