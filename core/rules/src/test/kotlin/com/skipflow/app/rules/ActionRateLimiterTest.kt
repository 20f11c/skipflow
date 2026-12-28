package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionRateLimiterTest {
    @Test
    fun minGapReportsExactRemainingMs() {
        val limiter = ActionRateLimiter(minGapMs = 600L, maxPerWindow = 60)
        assertTrue(limiter.tryAcquire("s1", 10_000L).allowed)
        val blocked = limiter.tryAcquire("s1", 10_250L)
        assertFalse(blocked.allowed)
        assertEquals("min_gap", blocked.reason)
        assertEquals(350L, blocked.remainMs)
        assertTrue(limiter.tryAcquire("s1", 10_600L).allowed)
    }

    @Test
    fun minGapAndWindowCapAreDistinguishedAcrossSubscriptions() {
        val limiter = ActionRateLimiter(minGapMs = 600L, maxPerWindow = 3, windowMs = 60_000L)
        assertTrue(limiter.tryAcquire("s1", 1_000L).allowed)
        assertTrue(limiter.tryAcquire("s2", 1_100L).allowed)
        assertTrue(limiter.tryAcquire("s1", 2_000L).allowed)
        assertTrue(limiter.tryAcquire("s1", 3_000L).allowed)

        val capped = limiter.tryAcquire("s1", 4_000L)
        assertFalse(capped.allowed)
        assertEquals("window_cap", capped.reason)
        assertEquals(57_000L, capped.remainMs)
        // 其它订阅不受影响
        assertTrue(limiter.tryAcquire("s2", 4_000L).allowed)
        // 窗口到期后重置
        assertTrue(limiter.tryAcquire("s1", 61_000L).allowed)
    }
}
