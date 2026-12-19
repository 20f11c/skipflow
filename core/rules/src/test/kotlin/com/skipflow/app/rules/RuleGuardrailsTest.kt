package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RuleGuardrails 表驱动单测（Kimi优化方案 阶段C / D4）。
 *
 * 护栏是「规则改不动」的安全底线，且已被主应用与采集器共用，必须有回归保护。
 */
class RuleGuardrailsTest {

    private fun spec(
        action: String = "swipeUp",
        skipGuardrails: Boolean = false,
        immediate: Boolean = false,
    ) = RuleSpec(
        id = "r",
        type = "pageText",
        action = action,
        skipGuardrails = skipGuardrails,
        immediate = immediate,
    )

    // ---------------- isListingPage / hasPlaybackControls / countdown ----------------

    @Test
    fun listingKeywordsDetected() {
        assertTrue(RuleGuardrails.isListingPage("首页 推荐 搜索"))
        assertTrue(RuleGuardrails.isListingPage("我的追剧榜单"))
        assertFalse(RuleGuardrails.isListingPage("上滑继续观看"))
    }

    @Test
    fun playbackControlsAndEpisodePatternDetected() {
        assertTrue(RuleGuardrails.hasPlaybackControls("倍速 选集 暂停"))
        assertTrue(RuleGuardrails.hasPlaybackControls("第42集"))
        assertTrue(RuleGuardrails.hasPlaybackControls("弹幕 评论 点赞"))
        assertFalse(RuleGuardrails.hasPlaybackControls("广告 跳过"))
    }

    @Test
    fun countdownSecondsParsed() {
        assertEquals(3, RuleGuardrails.remainingCountdownSeconds("3秒后可继续"))
        assertEquals(5, RuleGuardrails.remainingCountdownSeconds("5s"))
        assertEquals(10, RuleGuardrails.remainingCountdownSeconds("10 S"))
        assertNull(RuleGuardrails.remainingCountdownSeconds("继续观看"))
    }

    // ---------------- skipReason（与 RuleEngine 0-4 号护栏一致） ----------------

    @Test
    fun switchOffIsRejected() {
        assertEquals("switch_off", RuleGuardrails.skipReason(spec(), "普通页面", 1080, 1920, false))
    }

    @Test
    fun listingPageIsRejectedUnlessSkipGuardrails() {
        assertEquals("listing_page", RuleGuardrails.skipReason(spec(), "首页 推荐", 1080, 1920))
        assertNull(RuleGuardrails.skipReason(spec(skipGuardrails = true), "首页 推荐", 1080, 1920))
    }

    @Test
    fun playbackControlsRejectedUnlessImmediateOrSkip() {
        assertEquals("playback_controls", RuleGuardrails.skipReason(spec(), "倍速 选集", 1080, 1920))
        assertNull(RuleGuardrails.skipReason(spec(immediate = true), "倍速 选集", 1080, 1920))
        assertNull(RuleGuardrails.skipReason(spec(skipGuardrails = true), "倍速 选集", 1080, 1920))
    }

    @Test
    fun countdownRejectsOnlySwipe() {
        assertEquals("countdown", RuleGuardrails.skipReason(spec(action = "swipeUp"), "3秒后", 1080, 1920))
        // 点击类不受倒计时护栏影响
        assertNull(RuleGuardrails.skipReason(spec(action = "click"), "3秒后", 1080, 1920))
    }

    @Test
    fun landscapeRejectsOnlySwipe() {
        assertEquals("landscape", RuleGuardrails.skipReason(spec(action = "swipeUp"), "普通", 1920, 1080))
        assertNull(RuleGuardrails.skipReason(spec(action = "click"), "普通", 1920, 1080))
        assertNull(RuleGuardrails.skipReason(spec(action = "swipeUp"), "普通", 1080, 1920))
    }

    @Test
    fun cleanPageAllowsAction() {
        assertNull(RuleGuardrails.skipReason(spec(), "广告 立即领取", 1080, 1920))
    }
}
