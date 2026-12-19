package com.skipflow.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * DramaDetector 调度的时间语义单测（Kimi优化方案 阶段C）。
 *
 * 关注「最早到期优先」：短延迟重扫不能被后到的长延迟覆盖。
 */
class DramaDetectorSchedulingTest {

    @Test
    fun noExisting_usesNowPlusDelay() {
        assertEquals(1_000L, DramaDetector.nextRetryDue(0L, now = 100L, delay = 900L))
    }

    @Test
    fun earlierExisting_isKept() {
        // 已有 500ms 到期的重扫，新请求想 2000ms 后执行 —— 必须保留更早的 500。
        assertEquals(500L, DramaDetector.nextRetryDue(500L, now = 100L, delay = 400L))
    }

    @Test
    fun laterExisting_isReplacedByEarlierRequest() {
        // 已有 2000ms 到期，新请求只要 150ms —— 用更早的 250。
        assertEquals(250L, DramaDetector.nextRetryDue(2_000L, now = 100L, delay = 150L))
    }

    @Test
    fun equalDue_isKept() {
        assertEquals(400L, DramaDetector.nextRetryDue(400L, now = 100L, delay = 300L))
    }

    @Test
    fun zeroOrNegativeDelay_isClampedToOneMs() {
        assertEquals(101L, DramaDetector.nextRetryDue(0L, now = 100L, delay = 0L))
        assertEquals(101L, DramaDetector.nextRetryDue(0L, now = 100L, delay = -50L))
    }

    @Test
    fun expiredExisting_canBeRescheduled() {
        // 旧到期已过（50 < now=100），新请求应重排到 now+delay。
        assertEquals(300L, DramaDetector.nextRetryDue(50L, now = 100L, delay = 200L))
    }
}
