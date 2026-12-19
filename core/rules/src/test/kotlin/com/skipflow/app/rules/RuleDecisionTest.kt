package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RuleDecision 语义单测（Kimi优化方案 §4.3）。
 *
 * 锁定「是否允许内置兜底 / 是否主动重扫」这两条关键策略，供 RuleEngine 后续接入时对照。
 */
class RuleDecisionTest {

    @Test
    fun noMatchAllowsFallbackButNoRescan() {
        val d = RuleDecision.noMatch(frameId = 7L, sessionKey = "com.target")
        assertEquals(DecisionKind.NO_MATCH, d.kind)
        assertTrue(d.allowFallback)
        assertFalse(d.shouldRescan)
        assertEquals(7L, d.frameId)
        assertEquals("com.target", d.sessionKey)
    }

    @Test
    fun actionDoesNotAllowFallback() {
        val d = RuleDecision.action(
            RuleActionKind.SWIPE_UP,
            frameId = 1L,
            sessionKey = "s",
            ruleKey = "sub:r",
        )
        assertEquals(DecisionKind.ACTION, d.kind)
        assertEquals(RuleActionKind.SWIPE_UP, d.action)
        assertFalse(d.allowFallback)
        assertFalse(d.shouldRescan)
        assertEquals("sub:r", d.ruleKey)
    }

    @Test
    fun clickActionCarriesNodeId() {
        val d = RuleDecision.action(RuleActionKind.CLICK, clickNodeId = 42)
        assertEquals(RuleActionKind.CLICK, d.action)
        assertEquals(42, d.clickNodeId)
    }

    @Test
    fun rejectedDoesNotFallbackNorRescan() {
        val d = RuleDecision.rejected(DecisionReason.LISTING_PAGE, ruleKey = "sub:r")
        assertEquals(DecisionKind.REJECTED, d.kind)
        assertEquals(DecisionReason.LISTING_PAGE, d.reasonCode)
        assertFalse(d.allowFallback)
        assertFalse(d.shouldRescan)
    }

    @Test
    fun suppressedWithWaitRescans() {
        val d = RuleDecision.suppressed(DecisionReason.CONFIRMING, nextScanAfterMs = 250L)
        assertEquals(DecisionKind.SUPPRESSED, d.kind)
        assertEquals(DecisionReason.CONFIRMING, d.reasonCode)
        assertFalse(d.allowFallback)
        assertTrue(d.shouldRescan)
        assertEquals(250L, d.nextScanAfterMs)
    }

    @Test
    fun suppressedWithoutWaitStillGetsMinRescan() {
        // 抑制态必须保证最小重扫间隔，否则"等待中"无人驱动重扫。
        val d = RuleDecision.suppressed(DecisionReason.COOLDOWN, nextScanAfterMs = 0L)
        assertTrue(d.shouldRescan)
        assertEquals(60L, d.nextScanAfterMs)
    }

    @Test
    fun negativeWaitIsClampedToMinRescan() {
        val d = RuleDecision.suppressed(DecisionReason.THROTTLED, nextScanAfterMs = -100L)
        assertEquals(60L, d.nextScanAfterMs)
        assertTrue(d.shouldRescan)
    }

    @Test
    fun errorIsConservative() {
        val d = RuleDecision.error(frameId = 9L)
        assertEquals(DecisionKind.ERROR, d.kind)
        assertEquals(DecisionReason.EVALUATION_ERROR, d.reasonCode)
        assertFalse(d.allowFallback)
        assertFalse(d.shouldRescan)
        assertNull(d.action)
    }
}
