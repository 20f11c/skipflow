package com.skipflow.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SafetyGuard 的回归测试：护栏只是「时间 + 计数」，可以纯 JVM 测试。
 * 阈值与拆分前的 DramaDetector 一致，任何改动必须同步这里的用例。
 */
class SafetyGuardTest {

    @Test
    fun normalActionBlockedUntilCooldownPasses() {
        val g = SafetyGuard()
        g.onActionStarted(now = 1_000L, reason = "广告容器")
        // 冷却 800ms 内被拦
        assertFalse(g.canAct(now = 1_500L, isAdSwipe = false))
        // 800ms 到点放行
        assertTrue(g.canAct(now = 1_800L, isAdSwipe = false))
    }

    @Test
    fun pangleReasonUsesLongerCooldown() {
        val g = SafetyGuard()
        g.onActionStarted(now = 1_000L, reason = "穿山甲广告(角标)")
        assertFalse(g.canAct(now = 4_000L, isAdSwipe = false))
        assertTrue(g.canAct(now = 7_000L, isAdSwipe = false))
    }

    @Test
    fun adSwipeChainAllowsRetryInsideBudgetThenStops() {
        val g = SafetyGuard()
        g.onActionStarted(now = 1_000L, reason = "广告容器")
        var now = 1_000L
        var lastGap: Long? = null
        repeat(SafetyGuard.AD_SWIPE_MAX_ATTEMPTS - 1) {
            now += 800L
            // 链式重试：跳过冷却也能放行（间隔够 700ms）
            assertTrue(g.canAct(now, isAdSwipe = true))
            g.onActionStarted(now, reason = "广告容器")
            lastGap = g.onAdSwipePerformed(now)
        }
        // 达到次数上限后不再返回补扫间隔
        assertNull(lastGap)
        assertEquals(0, lastGap ?: 0)
    }

    @Test
    fun countdownWindowBlocksUntilDeadline() {
        val g = SafetyGuard()
        val page = "广告 5s 后可关闭"
        assertTrue(g.withinCountdownWindow(page, now = 1_000L))
        // deadline = 1000 + 5000 + 300 = 6300
        assertEquals(5_300L, g.countdownRemainMs(now = 1_000L))
        assertTrue(g.withinCountdownWindow(page, now = 6_000L))
        assertFalse(g.withinCountdownWindow(page, now = 6_400L))
    }

    @Test
    fun countdownIgnoresOutOfRangeValues() {
        val g = SafetyGuard()
        // 60 秒超出 1..30 的解析范围，不应进入倒计时窗口
        assertFalse(g.withinCountdownWindow("广告 60s 后可关闭", now = 1_000L))
    }

    @Test
    fun userScrollPauseBlocksThenResumes() {
        val g = SafetyGuard()
        assertFalse(g.isUserScrollPaused(1_000L))
        g.onUserScrollBack(now = 1_000L)
        assertTrue(g.isUserScrollPaused(1_500L))
        assertFalse(g.isUserScrollPaused(2_300L))
        assertEquals(1_280L, g.userScrollResumeDelayMs())
    }

    @Test
    fun selfGestureGraceIgnoresOwnScroll() {
        val g = SafetyGuard()
        g.markSelfGesture(now = 1_000L)
        assertTrue(g.isSelfGesture(now = 1_500L))
        assertFalse(g.isSelfGesture(now = 2_200L))
    }

    @Test
    fun sparseConfirmRequiresHeldDurationAndResetsOnReasonChange() {
        val g = SafetyGuard()
        // 第一次看到稀疏树：从 0 开始计时，至少等 800ms
        assertEquals(800L, g.sparseConfirmRemainMs(now = 1_000L, reason = DramaRules.REASON_SPARSE_AD))
        // 过了 500ms 还差 300ms
        assertEquals(300L, g.sparseConfirmRemainMs(now = 1_500L, reason = DramaRules.REASON_SPARSE_AD))
        // 超过 800ms：确认通过
        assertNull(g.sparseConfirmRemainMs(now = 1_900L, reason = DramaRules.REASON_SPARSE_AD))
        // 中间出现别的规则原因：计时复位
        assertNull(g.sparseConfirmRemainMs(now = 2_000L, reason = DramaRules.REASON_AD_BADGE))
        assertEquals(800L, g.sparseConfirmRemainMs(now = 3_000L, reason = DramaRules.REASON_SPARSE_AD))
    }

    @Test
    fun cooldownNoticeIsThrottledTo500ms() {
        val g = SafetyGuard()
        assertTrue(g.shouldLogCooldownNotice(1_000L))
        assertFalse(g.shouldLogCooldownNotice(1_200L))
        assertTrue(g.shouldLogCooldownNotice(1_500L))
    }
}
