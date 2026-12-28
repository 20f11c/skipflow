package com.skipflow.app.rules

data class RateLimitDecision(
    val allowed: Boolean,
    /** "" | "min_gap" | "window_cap" */
    val reason: String = "",
    val remainMs: Long = 0L,
)

/**
 * 订阅级动作限流器（纯 JVM，便于单测）。
 *
 * 区分「两次动作最小间隔 min_gap」与「滑动窗口次数上限 window_cap」：
 * 旧实现把两者混成固定返回固定 600ms，分钟配额用完后仍每 600ms 空扫，
 * 且调用方无法区分是短暂间隔还是长窗口冻结。
 */
class ActionRateLimiter(
    private val minGapMs: Long = 600L,
    private val maxPerWindow: Int = 60,
    private val windowMs: Long = 60_000L,
) {
    private val lastActionAt = HashMap<String, Long>()
    private val windowStart = HashMap<String, Long>()
    private val windowCount = HashMap<String, Int>()

    fun tryAcquire(subId: String, now: Long): RateLimitDecision {
        val last = lastActionAt[subId]
        if (last != null && now >= last && now - last < minGapMs) {
            return RateLimitDecision(false, "min_gap", (minGapMs - (now - last)).coerceAtLeast(1L))
        }
        val start = windowStart[subId]
        if (start == null || now - start >= windowMs || now < start) {
            windowStart[subId] = now
            windowCount[subId] = 0
        }
        val count = windowCount[subId] ?: 0
        if (count >= maxPerWindow) {
            val remain = ((windowStart[subId] ?: now) + windowMs - now).coerceAtLeast(1L)
            return RateLimitDecision(false, "window_cap", remain)
        }
        windowCount[subId] = count + 1
        lastActionAt[subId] = now
        return RateLimitDecision(true)
    }
}
