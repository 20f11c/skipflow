package com.skipflow.app.data

import android.content.Context
import com.skipflow.app.rules.StatsStore

/**
 * 统计数据的读取边界（首页只从这里拿「今日次数 / 平均耗时 / 最近动作」）。
 *
 * 底层仍是 [StatsStore] 的 `sd_stats` 键结构，保证与旧数据兼容；
 * 读取结果统一包装成 [DataResult]，失败时返回 Err 由 UI 展示空态。
 */
object StatsRepository {

    data class Snapshot(
        val rows: List<StatsStore.Row>,
        val totalToday: Int,
        val averageLatencyMs: Long,
        val lastActionAt: Long,
    )

    fun snapshot(ctx: Context): DataResult<Snapshot> = dataCall {
        Snapshot(
            rows = StatsStore.rows(ctx),
            totalToday = StatsStore.totalToday(ctx),
            averageLatencyMs = StatsStore.averageLatencyMs(ctx),
            lastActionAt = StatsStore.lastAt(ctx),
        )
    }
}
