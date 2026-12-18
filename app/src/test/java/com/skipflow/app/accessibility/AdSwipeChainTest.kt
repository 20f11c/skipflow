package com.skipflow.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdSwipeChainTest {
    @Test
    fun firstActionsKeepFastGapUntilSeventh() {
        val chain = AdSwipeChain()
        var now = 1_000L
        for (i in 1 until AdSwipeChain.FAST_ATTEMPTS) {
            assertEquals(AdSwipeChain.MIN_RETRY_GAP_MS, chain.recordAction(now))
            assertEquals(i, chain.streak)
            now += AdSwipeChain.MIN_RETRY_GAP_MS
        }
        // 第 7 次动作返回的已经是慢速补扫间隔（gapFor 用动作后的 streak 判定）
        assertEquals(AdSwipeChain.WATCHDOG_GAP_MS, chain.recordAction(now))
    }

    @Test
    fun canRetryNeedsStreakAndGapAndBudget() {
        val chain = AdSwipeChain()
        assertFalse(chain.canRetry(1_000L))

        chain.recordAction(1_000L)
        assertFalse(chain.canRetry(1_000L))
        assertFalse(chain.canRetry(1_000L + AdSwipeChain.MIN_RETRY_GAP_MS - 1))
        assertTrue(chain.canRetry(1_000L + AdSwipeChain.MIN_RETRY_GAP_MS))

        // 总时长超出预算后不可补扫
        assertFalse(chain.canRetry(1_000L + AdSwipeChain.TOTAL_BUDGET_MS + 1))
    }

    @Test
    fun recordActionReturnsNullWhenAttemptLimitReached() {
        val chain = AdSwipeChain()
        var now = 1_000L
        for (i in 1 until AdSwipeChain.MAX_ATTEMPTS) {
            val expected =
                if (i < AdSwipeChain.FAST_ATTEMPTS) AdSwipeChain.MIN_RETRY_GAP_MS
                else AdSwipeChain.WATCHDOG_GAP_MS
            assertEquals(expected, chain.recordAction(now))
            now += expected
        }
        // 第 MAX_ATTEMPTS 次本身超出次数预算
        assertNull(chain.recordAction(now))
        assertEquals(AdSwipeChain.MAX_ATTEMPTS, chain.streak)
        assertFalse(chain.canRetry(now + AdSwipeChain.WATCHDOG_GAP_MS))
    }

    @Test
    fun recordActionReturnsNullWhenTimeBudgetSpent() {
        val chain = AdSwipeChain()
        chain.recordAction(1_000L)
        // 仍在次数内，但开始时间 + 40s 之外
        assertNull(chain.recordAction(1_000L + AdSwipeChain.TOTAL_BUDGET_MS + 1))
    }

    @Test
    fun resetIfStaleKeepsLastActionTimeButClearsStreak() {
        val chain = AdSwipeChain()
        chain.recordAction(1_000L)
        chain.resetIfStale(1_000L + AdSwipeChain.STREAK_RESET_MS)
        assertEquals(1, chain.streak)
        assertEquals(AdSwipeChain.STREAK_RESET_MS, chain.sinceLast(1_000L + AdSwipeChain.STREAK_RESET_MS))

        chain.resetIfStale(1_000L + AdSwipeChain.STREAK_RESET_MS + 1)
        assertEquals(0, chain.streak)
        assertEquals(0L, chain.elapsed(1_000L))
        assertEquals(AdSwipeChain.STREAK_RESET_MS + 1, chain.sinceLast(1_000L + AdSwipeChain.STREAK_RESET_MS + 1))
    }
}
