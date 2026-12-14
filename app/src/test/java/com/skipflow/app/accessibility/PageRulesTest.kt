package com.skipflow.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 内置检测拆分为 PageSignals / EndCardRules / AdRules 后的语义回归。 */
class PageRulesTest {

    @Test
    fun endCardDetectedOnFullScreenButNotListingPage() {
        val endCard = EndCardRules.match("本集完 下一集即将播放")
        assertNotNull(endCard)
        assertEquals(DramaActionType.SWIPE_UP, endCard!!.type)
        assertEquals(DramaRules.REASON_END_CARD, endCard.reason)
        assertTrue(endCard.immediate)

        // 首页有「继续观看」栏目名 + 列表关键词，不应判为片尾
        assertNull(EndCardRules.match("首页 推荐 继续观看 更多好剧"))
    }

    @Test
    fun playbackControlsProtected() {
        assertTrue(PageSignals.hasPlaybackControls("倍速 选集 暂停"))
        assertTrue(PageSignals.hasPlaybackControls("第12集"))
        assertFalse(PageSignals.hasPlaybackControls("广告 3s 后可关闭"))
    }

    @Test
    fun countdownParsing() {
        assertEquals(5, PageSignals.remainingCountdownSeconds("5s 后可关闭"))
        assertEquals(3, PageSignals.remainingCountdownSeconds("还有 3 秒"))
        assertNull(PageSignals.remainingCountdownSeconds("没有倒计时"))
        assertTrue(PageSignals.hasCountdown("5秒后可跳过"))
        assertFalse(PageSignals.hasCountdown("广告"))
    }

    @Test
    fun listingPageAndSwipeLock() {
        assertTrue(PageSignals.isListingPage("首页 推荐 搜索"))
        assertFalse(PageSignals.isListingPage("正在播放 广告"))
        assertTrue(PageSignals.hasSwipeLock("3秒后可继续上滑"))
        assertTrue(PageSignals.hasUpcomingAd("即将播放广告"))
    }

    @Test
    fun emptyPageIsNotSparseAdWithoutNodes() {
        // 无节点、极小屏幕尺寸：稀疏树判据要求 500x500 以上
        assertFalse(AdRules.looksLikeSparseAdItem(emptyList(), "", 100, 100))
        // 页面文案正常、节点为空：稀疏树条件（节点<=50、文案<=20、无播放控件、非列表）
        assertTrue(AdRules.looksLikeSparseAdItem(emptyList(), "广告", 1080, 2400))
    }
}
