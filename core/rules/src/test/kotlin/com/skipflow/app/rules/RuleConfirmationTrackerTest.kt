package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleConfirmationTrackerTest {
    @Test
    fun confirmsAfterContinuousDurationAndConsumesTimer() {
        var now = 1_000L
        val tracker = RuleConfirmationTracker { now }
        assertEquals(400L, tracker.check("ad-coupon-overlay", 400L))
        assertTrue(tracker.isPending("ad-coupon-overlay"))
        now += 150L
        assertEquals(250L, tracker.check("ad-coupon-overlay", 400L))
        now += 250L
        assertEquals(0L, tracker.check("ad-coupon-overlay", 400L))
        assertFalse(tracker.isPending("ad-coupon-overlay"))
        // 动作后再次命中必须重新确认。
        assertEquals(400L, tracker.check("ad-coupon-overlay", 400L))
    }

    @Test
    fun notEvaluatedHigherPriorityRuleDoesNotResetPendingConfirmation() {
        var now = 0L
        val tracker = RuleConfirmationTracker { now }
        tracker.check("coupon", 400L)
        now = 200L
        // 本轮高优先级规则先命中并 return，coupon 没有被求值。
        tracker.clearEvaluatedMisses(evaluated = setOf("higher"), matched = setOf("higher"))
        assertTrue(tracker.isPending("coupon"))
        now = 400L
        assertEquals(0L, tracker.check("coupon", 400L))
    }

    @Test
    fun evaluatedMissAndExplicitClearResetTimer() {
        var now = 0L
        val tracker = RuleConfirmationTracker { now }
        tracker.check("coupon", 400L)
        now = 200L
        tracker.clearEvaluatedMisses(evaluated = setOf("coupon"), matched = emptySet())
        assertFalse(tracker.isPending("coupon"))
        tracker.check("coupon", 400L)
        tracker.clear("coupon")
        assertFalse(tracker.isPending("coupon"))
    }

    @Test
    fun ruleCooldownSuppressesRepeatedActionAndThenRecovers() {
        var now = 1_000L
        val cooldown = RuleCooldownTracker { now }
        assertTrue(cooldown.isReady("sub:coupon", 2_000L))
        cooldown.markAction("sub:coupon")
        assertFalse(cooldown.isReady("sub:coupon", 2_000L))
        now += 1_999L
        assertFalse(cooldown.isReady("sub:coupon", 2_000L))
        now += 1L
        assertTrue(cooldown.isReady("sub:coupon", 2_000L))
        // 不同规则互不影响
        assertTrue(cooldown.isReady("sub:other", 2_000L))
    }
}
