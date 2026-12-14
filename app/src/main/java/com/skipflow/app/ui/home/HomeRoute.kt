package com.skipflow.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.skipflow.app.accessibility.AutoPlayAccessibilityService
import com.skipflow.app.ui.components.AppIcons
import com.skipflow.app.ui.vm.HomeViewModel
import com.skipflow.app.util.openNotificationSettings
import com.skipflow.app.util.requestIgnoreBattery
import com.skipflow.app.util.relativeTime
import java.util.Locale

private val STAT_COLORS = listOf(
    Color(0xFFE8513C),
    Color(0xFF7A5AF8),
    Color(0xFF2F7DF6),
    Color(0xFF1B7F3B),
)

/**
 * 首页路由：把 ViewModel 状态映射为 HomeScreen 的参数。
 *
 * 页面组件只认参数，不认 ViewModel、也不认存储；
 * 轮询与查询都在 [HomeViewModel] 里，离开首页自动停止。
 */
@Composable
fun HomeRoute(
    bottomInset: androidx.compose.ui.unit.Dp,
    onOpenSources: () -> Unit,
    onOpenLog: () -> Unit,
    vm: HomeViewModel = viewModel(),
) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { vm.poll() }

    val s = vm.uiState
    val stats = s.statsRows.take(4).mapIndexed { index, row ->
        val label = AppIcons.label(ctx, row.packageName, row.label)
        StatItem(
            label = label,
            packageName = row.packageName,
            short = label.take(1),
            count = row.count,
            fallbackColor = STAT_COLORS[index % STAT_COLORS.size],
        )
    }

    val avgLatencyText = when {
        s.averageLatencyMs < 0 -> "暂无数据"
        s.averageLatencyMs < 1000 -> "${s.averageLatencyMs}ms"
        else -> String.format(Locale.US, "%.1fs", s.averageLatencyMs / 1000.0)
    }

    HomeScreen(
        running = s.a11yConnected,
        headline = s.headline,
        subtitle = s.subtitle,
        permissions = listOf(
            PermissionRow(
                title = "后台运行",
                subtitle = null,
                value = if (s.batteryOk) "已允许" else "未允许",
                ok = s.batteryOk,
                onClick = { requestIgnoreBattery(ctx) },
            ),
            PermissionRow(
                title = "通知",
                subtitle = null,
                value = if (s.notificationsOk) "已开启" else "未开启",
                ok = s.notificationsOk,
                onClick = { openNotificationSettings(ctx) },
            ),
        ),
        stats = stats,
        totalToday = s.totalToday,
        avgLatencyText = avgLatencyText,
        weeklyBars = s.weeklyBars,
        statsFootnote = buildString {
            append("今日 ${s.totalToday} 次")
            if (s.lastActionAt > 0) {
                append(" · 上次动作 ${relativeTime(s.lastActionAt)}")
            }
        },
        ruleSummary = if (s.enabledCount > 0) "${s.enabledCount} 个规则源生效" else "没有启用的规则源",
        ruleStatus = if (s.lastCheckedAt >= 0) "最近检查 ${relativeTime(s.lastCheckedAt)}"
        else "去订阅页添加规则",
        recentActivity = s.recentActivity,
        onOpenSources = onOpenSources,
        onOpenLog = onOpenLog,
        actionLabel = s.actionLabel,
        onAction = { AutoPlayAccessibilityService.openSettings(ctx) },
        onStatusClick = { AutoPlayAccessibilityService.openSettings(ctx) },
        bottomInset = bottomInset,
    )
}
