package com.skipflow.app.accessibility

/**
 * 广告连续上滑链的纯状态机：记录连续次数与时间预算，决定下一次补扫间隔。
 *
 * 与 Handler/无障碍服务解耦，时间由调用方传入（毫秒），便于单测。
 */
class AdSwipeChain {
    var streak: Int = 0
        private set

    private var lastActionAt: Long = 0L
    private var chainStartedAt: Long = 0L

    /** 新窗口 / 用户回滑 / 倒计时时只重置链条，不重置上次动作时间。 */
    fun reset() {
        streak = 0
        chainStartedAt = 0L
    }

    fun sinceLast(now: Long): Long = now - lastActionAt

    fun elapsed(now: Long): Long =
        if (chainStartedAt == 0L) 0L else now - chainStartedAt

    /** 距上次广告上滑超过 10s 时重新起链。 */
    fun resetIfStale(now: Long) {
        if (sinceLast(now) > STREAK_RESET_MS) reset()
    }

    fun gap(): Long = gapFor(streak)

    /** 已有链条内的补扫条件：1 <= streak < 30，且总时长与间隔都满足。 */
    fun canRetry(now: Long): Boolean =
        streak in 1 until MAX_ATTEMPTS &&
            elapsed(now) <= TOTAL_BUDGET_MS &&
            sinceLast(now) >= gap()

    /**
     * 记录一次成功节奏上的广告上滑。
     *
     * @return 仍在预算内时下一次补扫的延迟；达到次数上限或总预算后用尽，返回 null。
     */
    fun recordAction(now: Long): Long? {
        if (chainStartedAt == 0L) chainStartedAt = now
        streak += 1
        lastActionAt = now
        val inBudget = streak < MAX_ATTEMPTS && now - chainStartedAt <= TOTAL_BUDGET_MS
        return if (inBudget) gapFor(streak) else null
    }

    private fun gapFor(value: Int): Long =
        if (value < FAST_ATTEMPTS) MIN_RETRY_GAP_MS else WATCHDOG_GAP_MS

    companion object {
        const val MIN_RETRY_GAP_MS = 700L
        const val FAST_ATTEMPTS = 7
        const val WATCHDOG_GAP_MS = 1_500L
        const val TOTAL_BUDGET_MS = 40_000L
        const val MAX_ATTEMPTS = 30
        const val STREAK_RESET_MS = 10_000L
    }
}
