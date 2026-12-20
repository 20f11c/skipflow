package com.skipflow.app.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    actionLabel: String?,
    onOpenSources: () -> Unit,
    onOpenLog: () -> Unit,
    onAction: () -> Unit,
    onStatusClick: () -> Unit,
    bottomInset: Dp,
) {
    val p = LocalPalette.current
    val primary = when {
        actionLabel != null -> onAction
        else -> onStatusClick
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

        // Bento 第二行：状态主卡 + 右列两张读数卡
        Row(
            modifier = Modifier.fillMaxWidth().height(206.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HeroCard(
                running = running,
                status = status,
                subtitle = subtitle,
                actionLabel = actionLabel,
                onClick = primary,
                modifier = Modifier.weight(1.62f).fillMaxHeight(),
            )
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                V3Card(modifier = Modifier.weight(1f)) {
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
                V3Card(
                    modifier = Modifier.weight(1f),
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
        }
        Spacer(Modifier.height(10.dp))

        // Bento 第三行：趋势 + 权限
        Row(
            modifier = Modifier.fillMaxWidth().height(130.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TrendCard(
                counts = weeklyCounts,
                modifier = Modifier.weight(1.62f).fillMaxHeight(),
            )
            PermissionCard(
                permissions = permissions,
                running = running,
                onStatusClick = onStatusClick,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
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
            stats.take(4).chunked(2).forEachIndexed { rowIndex, pair ->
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
                            modifier = Modifier.weight(1f).heightIn(min = 124.dp),
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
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
                            maxLines = 1,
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
private fun HeroCard(
    running: Boolean,
    status: StatusGlyphState,
    subtitle: String,
    actionLabel: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val actionIcon = if (running && actionLabel == null) Icons.Filled.Pause else Icons.Filled.PlayArrow
    val statusLabel = stringResource(
        when (status) {
            StatusGlyphState.Running -> R.string.home_status_running
            StatusGlyphState.Paused -> R.string.home_status_paused
            StatusGlyphState.Blocked -> R.string.state_cannot_run
        },
    )
    val statusDotColor = when (status) {
        StatusGlyphState.Running -> p.brandGradientEnd
        StatusGlyphState.Paused -> Color.White.copy(alpha = 0.5f)
        StatusGlyphState.Blocked -> p.warn
    }
    val statusNote = when {
        actionLabel != null -> actionLabel
        running -> stringResource(R.string.home_guard_idle)
        else -> stringResource(R.string.home_guard_start)
    }
    val shape = AppShape.hero
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(p.hero.colors),
            ),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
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
            modifier = Modifier.matchParentSize().padding(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.home_kicker),
                    style = AppType.caption.copy(fontSize = 9.sp, letterSpacing = 1.sp),
                    color = Color.White.copy(alpha = 0.55f),
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Dot(
                        color = statusDotColor,
                        size = 6.dp,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = statusLabel,
                        style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(1.dp, Color.White.copy(alpha = 0.30f), CircleShape)
                        .clickable(role = Role.Button, onClick = onClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = actionIcon,
                        contentDescription = actionLabel ?: if (running) {
                            stringResource(R.string.home_cd_pause)
                        } else {
                            stringResource(R.string.home_cd_start)
                        },
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    val description = stringResource(
                        when (status) {
                            StatusGlyphState.Running -> R.string.state_running
                            StatusGlyphState.Paused -> R.string.home_status_paused
                            StatusGlyphState.Blocked -> R.string.state_cannot_run
                        },
                    )
                    StatusGlyph(
                        state = status,
                        modifier = Modifier.padding(vertical = 1.dp),
                        contentDescription = description,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        style = AppType.caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        color = Color.White.copy(alpha = 0.72f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(
                    color = if (running) p.brandGradientEnd else Color.White.copy(alpha = 0.45f),
                    size = 6.dp,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = statusNote,
                    style = AppType.caption.copy(fontSize = 11.sp),
                    color = Color.White.copy(alpha = 0.68f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier.fillMaxWidth().height(70.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                data.forEachIndexed { index, count ->
                    val today = index == data.lastIndex
                    Column(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        verticalArrangement = Arrangement.Bottom,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = if (count < 10_000) "$count" else "1万+",
                            style = AppType.caption.copy(fontSize = 9.sp, lineHeight = 11.sp),
                            color = if (today) p.tintText else p.inkMuted,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Spacer(Modifier.height(2.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height((3 + count * 34f / max).dp)
                                .clip(RoundedCornerShape(50))
                                .background(
                                    p.tint.copy(
                                        alpha = if (today) 1f else if (p.isDark) 0.42f else 0.25f,
                                    ),
                                ),
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = labels.getOrElse(index) { "" },
                            style = AppType.caption.copy(fontSize = 10.sp, lineHeight = 11.sp),
                            color = if (today) p.inkSoft else p.inkMuted,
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
    running: Boolean,
    onStatusClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val total = permissions.size + 1
    val ready = permissions.count { it.ok } + if (running) 1 else 0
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
                    maxLines = 1,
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
