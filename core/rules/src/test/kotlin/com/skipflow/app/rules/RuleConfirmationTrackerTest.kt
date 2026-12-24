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
    fun briefMissWithinGraceDoesNotResetConfirmation() {
        var now = 0L
        val tracker = RuleConfirmationTracker(missGraceMs = 700L) { now }
        assertEquals(400L, tracker.check("dy-ecom-proof", 400L))
        now = 350L
        // 无障碍树一帧漏读，不应把确认计时清零。
        tracker.clearEvaluatedMisses(evaluated = setOf("dy-ecom-proof"), matched = emptySet())
        assertTrue(tracker.isPending("dy-ecom-proof"))
        now = 450L
        assertEquals(0L, tracker.check("dy-ecom-proof", 400L))
    }

    @Test
    fun missBeyondGraceResetsConfirmation() {
        var now = 0L
        val tracker = RuleConfirmationTracker(missGraceMs = 700L) { now }
        assertEquals(400L, tracker.check("dy-ecom-proof", 400L))
        now = 800L
        tracker.clearEvaluatedMisses(evaluated = setOf("dy-ecom-proof"), matched = emptySet())
        assertFalse(tracker.isPending("dy-ecom-proof"))
    }

    @Test
    fun missWithinGraceKeepsConfirmationAndReportsRetryWindow() {
        var now = 0L
        val tracker = RuleConfirmationTracker(missGraceMs = 2_000L) { now }
        assertEquals(800L, tracker.check("dy-ad-badge-legacy", 800L))
        now = 800L
        // 确认点正好漏读一帧：仍在 2s 宽限内，不能清计时。
        tracker.clearEvaluatedMisses(
            evaluated = setOf("dy-ad-badge-legacy"),
            matched = emptySet(),
        )
        assertTrue(tracker.isPending("dy-ad-badge-legacy"))
        assertEquals(1_200L, tracker.graceRemainMs("dy-ad-badge-legacy"))
        now = 1_050L
        // 250ms 后补扫重新命中，累计已超过 800ms，直接完成确认。
        assertEquals(0L, tracker.check("dy-ad-badge-legacy", 800L))
        assertFalse(tracker.isPending("dy-ad-badge-legacy"))
    }

    @Test
    fun expiredGraceReportsNoRemain() {
        var now = 0L
        val tracker = RuleConfirmationTracker(missGraceMs = 700L) { now }
        assertEquals(400L, tracker.check("dy-ecom-proof", 400L))
        now = 1_000L
        assertEquals(0L, tracker.graceRemainMs("dy-ecom-proof"))
    }

    @Test
    fun sameRuleIdAcrossSubscriptionsIsIsolated() {
        // 两个订阅都用 sparse-fallback 这个同名 id：确认状态必须互不影响（Kimi优化方案 阶段C）。
        var now = 0L
        val tracker = RuleConfirmationTracker { now }
        tracker.check("subA:sparse-fallback", 400L)
        now = 200L
        // subB 第一次命中，必须从头确认 400ms，不能复用 subA 的进度。
        assertEquals(400L, tracker.check("subB:sparse-fallback", 400L))
        // subA 继续走自己的进度。
        assertEquals(200L, tracker.check("subA:sparse-fallback", 400L))
        // 清除 subA 不影响 subB。
        tracker.clear("subA:sparse-fallback")
        assertTrue(tracker.isPending("subB:sparse-fallback"))
        assertFalse(tracker.isPending("subA:sparse-fallback"))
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
