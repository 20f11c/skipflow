package com.skipflow.app.ui.vm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.skipflow.app.accessibility.A11yState
import com.skipflow.app.accessibility.AutoPlayAccessibilityService
import com.skipflow.app.data.RuleRepository
import com.skipflow.app.rules.StatsStore
import com.skipflow.app.data.StatsRepository
import com.skipflow.app.data.LogRepository
import com.skipflow.app.util.areNotificationsEnabled
import com.skipflow.app.util.isIgnoringBattery
import com.skipflow.app.util.isPackageInstalled
import com.skipflow.app.util.relativeTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 首页一次刷新所需的全部业务状态（纯数据，不持有 Android 视图）。 */
data class HomeUiState(
    val a11yConnected: Boolean = false,
    val a11yEnabledInSettings: Boolean = false,
    val batteryOk: Boolean = false,
    val notificationsOk: Boolean = false,
    /** 初始视为「已安装」，等第一次系统查询给出真实结果，避免首页启动时闪「无法运行」。 */
    val targetInstalled: Boolean = true,
    /** 是否已经拿到过安装状态（与旧逻辑 targetInstalled 默认 true 等价）。 */
    val systemChecked: Boolean = false,
    val enabledCount: Int = 0,
    val statsRows: List<StatsStore.Row> = emptyList(),
    val totalToday: Int = 0,
    val averageLatencyMs: Long = -1L,
    val weeklyBars: List<Float> = emptyList(),
    val lastActionAt: Long = 0L,
    val recentActivity: List<String> = emptyList(),
    /** 第一个订阅的最近检查时间；没有订阅时为 -1（与旧逻辑「去订阅页添加规则」对应）。 */
    val lastCheckedAt: Long = -1L,
    val headline: String = "已暂停",
    val subtitle: String = "没有找到目标应用，装上后回来",
    val actionLabel: String? = null,
)

/**
 * 首页业务状态。
 *
 * 原先把这些状态、系统查询和统计查询全写在 MainActivity 的组合函数里：
 * 每次重组都可能重新查 Binder、读 SharedPreferences、查 SQLite。
 * 现在状态归 ViewModel、查询统一放到 [poll] 的节拍里，页面只负责画。
 *
 * 查询节奏保持原样：无障碍连接状态 1 秒，系统权限 5 秒，统计/最近活动 2 秒。
 * 读 SQLite 与统计都切到 IO 线程 —— 原来的 `DevLog.query` 是在主线程上跑的。
 */
class HomeViewModel(app: Application) : AndroidViewModel(app) {

    var uiState by mutableStateOf(HomeUiState())
        private set

    private var lastSystemCheckAt = -1L
    private var lastStatsAt = -1L

    init {
        // 第一帧就给出与旧实现相同的同步初值（无障碍连接 + 系统权限 + 安装状态），
        // 之后的刷新交给 poll 的节拍。
        val app = getApplication<Application>()
        uiState = uiState.copy(
            a11yConnected = A11yState.connected,
            a11yEnabledInSettings = AutoPlayAccessibilityService.isEnabledInSettings(app),
            batteryOk = isIgnoringBattery(app),
            notificationsOk = areNotificationsEnabled(app),
            targetInstalled = adaptedPackages().any { isPackageInstalled(app, it) },
        )
        val subs = RuleRepository.subscriptions.value
        uiState = uiState.copy(
            enabledCount = subs.count { it.enabled },
            lastCheckedAt = subs.firstOrNull()?.lastCheckedAt ?: -1L,
        )
        applyDerived()
    }

    /**
     * 轮询直到协程被取消。由首页 Composable 在进入时启动，
     * 离开首页自动取消，不在后台空转。
     */
    suspend fun poll() {
        val app = getApplication<Application>()
        while (currentCoroutineContext().isActive) {
            val now = android.os.SystemClock.elapsedRealtime()
            refreshConnected()
            refreshRuleSummary()
            if (lastSystemCheckAt < 0 || now - lastSystemCheckAt >= SYSTEM_CHECK_MS) {
                lastSystemCheckAt = now
                refreshSystem(app)
            }
            if (lastStatsAt < 0 || now - lastStatsAt >= STATS_INTERVAL_MS) {
                lastStatsAt = now
                refreshStats(app)
            }
            delay(1_000)
        }
    }

    /** 订阅增删改后首页的规则概览要立刻跟着变，所以每秒都从共享状态读一次（纯内存）。 */
    private fun refreshRuleSummary() {
        val subs = RuleRepository.subscriptions.value
        val count = subs.count { it.enabled }
        val checked = subs.firstOrNull()?.lastCheckedAt ?: -1L
        if (count != uiState.enabledCount || checked != uiState.lastCheckedAt) {
            uiState = uiState.copy(enabledCount = count, lastCheckedAt = checked)
            applyDerived()
        }
    }

    private fun refreshConnected() {
        uiState = uiState.copy(a11yConnected = A11yState.connected)
        // 标题/副标题依赖规则数量与安装状态，这些都在 uiState 里更新。
        applyDerived()
    }

    private suspend fun refreshSystem(ctx: Application) {
        val enabled = AutoPlayAccessibilityService.isEnabledInSettings(ctx)
        val battery = isIgnoringBattery(ctx)
        val notifications = areNotificationsEnabled(ctx)
        val packages = adaptedPackages()
        val installed = withContext(Dispatchers.IO) {
            packages.any { isPackageInstalled(ctx, it) }
        }
        uiState = uiState.copy(
            a11yEnabledInSettings = enabled,
            batteryOk = battery,
            notificationsOk = notifications,
            targetInstalled = installed,
            systemChecked = true,
        )
        applyDerived()
    }

    private suspend fun refreshStats(ctx: Application) {
        val snapshot = withContext(Dispatchers.IO) {
            val stats = StatsRepository.snapshot(ctx).getOrNull() ?: StatsRepository.Snapshot(
                rows = emptyList(), totalToday = 0, averageLatencyMs = -1L, lastActionAt = 0L,
            )
            val rows = stats.rows
            val max = (rows.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1)
            StatsSnapshot(
                rows = rows,
                totalToday = stats.totalToday,
                averageLatencyMs = stats.averageLatencyMs,
                bars = rows.take(7).map { it.count.toFloat() / max },
                lastAt = stats.lastActionAt,
                recent = LogRepository.recent(ctx, limit = 3, minLevel = 'I')
                    .map { "${relativeTime(it.at)} · ${it.message.take(28)}" },
            )
        }
        uiState = uiState.copy(
            statsRows = snapshot.rows,
            totalToday = snapshot.totalToday,
            averageLatencyMs = snapshot.averageLatencyMs,
            weeklyBars = snapshot.bars,
            lastActionAt = snapshot.lastAt,
            recentActivity = snapshot.recent,
        )
        applyDerived()
    }

    private fun adaptedPackages(): List<String> =
        RuleRepository.packages.value.values.filterNotNull()
            .filter { it.packageName.isNotBlank() }
            .distinctBy { it.packageName }
            .map { it.packageName }
            .ifEmpty { listOf(FALLBACK_TARGET_PKG) }

    /** 由底层状态推导标题、副标题和主按钮 —— 文案与旧 MainActivity 逐字一致。 */
    private fun applyDerived() {
        val s = uiState
        val running = s.a11yConnected
        val headline = when {
            !s.targetInstalled -> "无法运行"
            running -> "正在运行"
            else -> "已暂停"
        }
        val subtitle = when {
            !s.targetInstalled -> "没有找到目标应用，装上后回来"
            running -> {
                val tail = if (s.a11yConnected) "无障碍已连接" else "等待系统连接"
                "${s.enabledCount} 个规则源生效 · $tail"
            }
            !s.a11yEnabledInSettings -> "无障碍服务未开启，规则一条都不会执行"
            else -> "无障碍已连接，等待目标应用出现"
        }
        val actionLabel = when {
            !s.targetInstalled -> null
            !s.a11yEnabledInSettings -> "开启无障碍服务"
            else -> null
        }
        if (headline != s.headline || subtitle != s.subtitle || actionLabel != s.actionLabel) {
            uiState = s.copy(headline = headline, subtitle = subtitle, actionLabel = actionLabel)
        }
    }

    internal data class StatsSnapshot(
        val rows: List<StatsStore.Row>,
        val totalToday: Int,
        val averageLatencyMs: Long,
        val bars: List<Float>,
        val lastAt: Long,
        val recent: List<String>,
    )

    private companion object {
        const val SYSTEM_CHECK_MS = 5_000L
        const val STATS_INTERVAL_MS = 2_000L
        /** 规则尚未加载时的兜底检查包名，与旧实现一致。 */
        const val FALLBACK_TARGET_PKG = "com.phoenix.read"
    }
}
