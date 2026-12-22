package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 响应耗时起点跟踪回归：
 * - 同一候选在确认等待期间保留最早起点（把确认耗时算进去）；
 * - 候选被拦截/放弃后 clear，不能污染下一次成功动作；
 * - 换成另一候选时重新起算，不沿用旧候选的时间。
 */
class FirstHitTrackerTest {
    private class FakeClock(var now: Long = 0L) : () -> Long {
        override fun invoke(): Long = now
    }

    @Test
    fun sameCandidateKeepsEarliestHitAcrossConfirmRetries() {
        val clock = FakeClock(1_000L)
        val tracker = FirstHitTracker(clock)

        tracker.markHit("sub:rule-a")
        clock.now = 1_350L
        tracker.markHit("sub:rule-a")
        clock.now = 1_450L

        // Tracker returns the first-hit timestamp; caller measures now - timestamp.
        assertEquals(1_000L, tracker.consume())
        // consume 后已清空
        assertEquals(0L, tracker.consume())
    }

    @Test
    fun clearedCandidateDoesNotPolluteNextActionLatency() {
        val clock = FakeClock(10_000L)
        val tracker = FirstHitTracker(clock)

        // 候选 A 命中但被动作冷却/限流/倒计时拦截（clear），之后才轮到候选 B。
        tracker.markHit("sub:rule-a")
        clock.now = 10_200L
        tracker.clear()

        clock.now = 20_000L
        tracker.markHit("sub:rule-b")
        clock.now = 20_040L

        // 只应统计 B 的 40ms，而不是从 A 的 10_000 起算的 10_040ms。
        assertEquals(20_000L, tracker.consume())
    }

    @Test
    fun switchingToDifferentCandidateRestartsTimer() {
        val clock = FakeClock(30_000L)
        val tracker = FirstHitTracker(clock)

        tracker.markHit("sub:rule-a")
        clock.now = 30_400L
        tracker.markHit("sub:rule-b")
        clock.now = 30_450L

        assertEquals(30_400L, tracker.consume())
    }

    @Test
    fun clearDropsPendingHitCompletely() {
        val clock = FakeClock(40_000L)
        val tracker = FirstHitTracker(clock)

        tracker.markHit("sub:rule-a")
        clock.now = 42_000L
        tracker.clear()

        assertEquals(0L, tracker.consume())
        clock.now = 43_000L
        tracker.markHit("sub:rule-a")
        clock.now = 43_120L
        assertEquals(43_000L, tracker.consume())
    }
}
