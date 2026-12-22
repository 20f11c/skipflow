package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleEvaluatorTest {

    private class FakeNode(
        override val nodeId: Int = 1,
        override val text: String = "",
        override val contentDescription: String = "",
        override val viewId: String? = null,
        override val className: String? = null,
        override val isClickable: Boolean = false,
        override val isEnabled: Boolean = true,
        override val isEditable: Boolean = false,
        override val isScrollable: Boolean = false,
        override val isCheckable: Boolean = false,
        override val isSelected: Boolean = false,
        override val isFocused: Boolean = false,
        override val parent: RuleNode? = null,
        private val rect: RuleBounds? = RuleBounds(0, 0, 100, 50),
    ) : RuleNode {
        override fun bounds(): RuleBounds? = rect
    }

    private fun spec(
        type: String,
        action: String = "swipeUp",
        any: List<String> = emptyList(),
        regex: List<String> = emptyList(),
        contains: List<String> = emptyList(),
        require: List<String> = emptyList(),
        exclude: List<String> = emptyList(),
        requireState: String = "",
        excludeState: String = "",
        state: String = "",
        minPageTextLen: Int = -1,
        maxPageTextLen: Int = -1,
        minNodes: Int = -1,
        maxNodes: Int = -1,
        maxWidthRatio: Float = -1f,
        maxHeightRatio: Float = -1f,
        region: String = "any",
    ) = RuleSpec(
        id = "t",
        type = type,
        action = action,
        any = any,
        regex = regex,
        contains = contains,
        exclude = exclude,
        require = require,
        excludeState = excludeState,
        requireState = requireState,
        maxPageTextLen = maxPageTextLen,
        minPageTextLen = minPageTextLen,
        maxNodes = maxNodes,
        minNodes = minNodes,
        maxWidthRatio = maxWidthRatio,
        maxHeightRatio = maxHeightRatio,
        state = state,
        region = region,
    )

    private fun eval(
        spec: RuleSpec,
        nodes: List<RuleNode> = emptyList(),
        text: String = "",
        w: Int = 1000,
        h: Int = 2000,
    ) = RuleEvaluator.evaluate(
        spec,
        spec.regex.map { Regex(it) },
        nodes,
        text,
        w,
        h,
    )

    @Test
    fun pageText_anyRegexContainsAndPreconditionsFollowOriginalOrder() {
        val spec = spec(
            type = "pageText",
            any = listOf("广告"),
            require = listOf("首页"),
            exclude = listOf("评论"),
        )
        assertEquals(RuleActionKind.SWIPE_UP, eval(spec, text = "首页 广告")?.action)
        assertNull(eval(spec, text = "广告"))
        assertNull(eval(spec, text = "首页 广告 评论"))

        val containsSpec = spec(type = "pageText", contains = listOf("A", "B"))
        assertEquals(RuleActionKind.SWIPE_UP, eval(containsSpec, text = "xA yB")?.action)
        assertNull(eval(containsSpec, text = "xA"))

        val regexSpec = spec(type = "pageText", regex = listOf("第.{1,3}集"))
        assertEquals(RuleActionKind.SWIPE_UP, eval(regexSpec, text = "第12集")?.action)
        assertNull(eval(regexSpec, text = "剧集"))

        val minLen = spec(type = "pageText", any = listOf("广告"), minPageTextLen = 5)
        assertNull(eval(minLen, text = "广告"))
        assertEquals(RuleActionKind.SWIPE_UP, eval(minLen, text = "广告12345")?.action)
    }

    @Test
    fun pageText_withNoConditionsNeverHits() {
        val spec = spec(type = "pageText")
        assertNull(eval(spec, text = "任意内容"))
    }

    @Test
    fun waitAndNoneActionsNeverProduceEvaluation() {
        val waitSpec = spec(type = "pageText", action = "wait", any = listOf("x"))
        val noneSpec = spec(type = "pageText", action = "none", any = listOf("x"))
        assertNull(eval(waitSpec, text = "x"))
        assertNull(eval(noneSpec, text = "x"))
    }

    @Test
    fun viewIdMatchesBySuffixOnlyWhenNodeHasResourceId() {
        val spec = spec(type = "viewId", any = listOf("/tv_skip"))
        val hit = eval(spec, nodes = listOf(FakeNode(viewId = "com.app:id/tv_skip")))
        assertEquals(RuleActionKind.SWIPE_UP, hit?.action)
        assertNull(eval(spec, nodes = listOf(FakeNode(viewId = null))))
        assertNull(eval(spec, nodes = listOf(FakeNode(viewId = "com.app:id/tv_skip_extra"))))
        assertNull(eval(spec(type = "viewId")))
    }

    @Test
    fun classNameRespectsMaxPageTextLen() {
        val spec = spec(type = "className", any = listOf("TextureView"), maxPageTextLen = 10)
        assertEquals(
            RuleActionKind.SWIPE_UP,
            eval(spec, nodes = listOf(FakeNode(className = "android.view.TextureView")), text = "1234567890")?.action,
        )
        assertNull(
            eval(spec, nodes = listOf(FakeNode(className = "android.view.TextureView")), text = "12345678901"),
        )
        assertNull(eval(spec, nodes = listOf(FakeNode(className = null))))
    }

    @Test
    fun sparseRequiresNodeAndTextBoundsAndNoPlaybackControls() {
        val nodes = List(10) { FakeNode(nodeId = it) }
        val spec = spec(type = "sparse", maxNodes = 10, maxPageTextLen = 30)
        assertEquals(RuleActionKind.SWIPE_UP, eval(spec, nodes = nodes, text = "一个稀疏页面")?.action)
        assertNull(eval(spec, nodes = nodes, text = "稀疏 播放"))
        assertNull(eval(spec, nodes = List(11) { FakeNode(nodeId = it) }, text = "稀疏"))
        assertNull(eval(spec, nodes = nodes, text = "稀疏 第12集"))
        assertNull(eval(spec(type = "sparse", maxNodes = 100, maxPageTextLen = 5), nodes = nodes, text = "123456"))
    }

    @Test
    fun adBadgeTopRightChecksRightAndTopThresholds() {
        val spec = spec(type = "adBadge", region = "topRight")
        val bad = FakeNode(text = "广告", rect = RuleBounds(300, 700, 320, 720))
        assertNull(eval(spec, nodes = listOf(bad), w = 1000, h = 2000))
        val good = FakeNode(text = "广告", rect = RuleBounds(800, 100, 950, 140))
        assertEquals(RuleActionKind.SWIPE_UP, eval(spec, nodes = listOf(good), w = 1000, h = 2000)?.action)
        val anyRegion = spec(type = "adBadge", region = "any")
        assertEquals(RuleActionKind.SWIPE_UP, eval(anyRegion, nodes = listOf(bad), w = 1000, h = 2000)?.action)
        val noBounds = FakeNode(text = "广告", rect = null)
        assertNull(eval(spec, nodes = listOf(noBounds), w = 1000, h = 2000))
    }

    @Test
    fun nodeStateMatchesRequestedFlag() {
        val editable = FakeNode(isEditable = true)
        val spec = spec(type = "nodeState", state = "editable")
        assertEquals(RuleActionKind.SWIPE_UP, eval(spec, nodes = listOf(editable))?.action)
        assertNull(eval(spec(type = "nodeState", state = "scrollable"), nodes = listOf(editable)))
        val pre = spec(type = "pageText", any = listOf("停"), requireState = "editable")
        assertNull(eval(pre, nodes = emptyList(), text = "停"))
        assertEquals(RuleActionKind.SWIPE_UP, eval(pre, nodes = listOf(editable), text = "停")?.action)
        val excluded = spec(type = "pageText", any = listOf("停"), excludeState = "editable")
        assertNull(eval(excluded, nodes = listOf(editable), text = "停"))
    }

    @Test
    fun clickTextFindsClickableAncestorAndReturnsStableId() {
        val clickable = FakeNode(nodeId = 500, isClickable = true, rect = RuleBounds(0, 0, 100, 40))
        val child = FakeNode(nodeId = 10, text = "跳过广告", parent = clickable)
        val spec = spec(type = "clickText", action = "click", any = listOf("跳过"))
        val result = eval(spec, nodes = listOf(child), w = 1000, h = 2000)
        assertEquals(RuleActionKind.CLICK, result?.action)
        assertEquals(500, result?.clickNodeId)

        // 可点击但不 enabled → 不上溯命中；更深一层父节点仍可命中
        val disabled = FakeNode(nodeId = 501, isClickable = true, isEnabled = false, parent = clickable)
        val child2 = FakeNode(nodeId = 11, text = "跳过广告", parent = disabled)
        assertEquals(500, eval(spec, nodes = listOf(child2))?.clickNodeId)

        // 四层以内（depth < 3，即自身上溯 3 层）；超过则找不到
        val root = FakeNode(nodeId = 1, isClickable = true)
        val l1 = FakeNode(nodeId = 2, parent = root)
        val l2 = FakeNode(nodeId = 3, parent = l1)
        val l3 = FakeNode(nodeId = 4, parent = l2)
        assertNull(eval(spec, nodes = listOf(FakeNode(nodeId = 9, text = "跳过", parent = l3))))
    }

    @Test
    fun clickTextSkipsOversizedNodesAndRespectsSizeRatios() {
        val spec = spec(type = "clickText", action = "click", any = listOf("跳过"))
        // 节点自身 ≥60% 屏幕 → 被当作整页创意容器跳过
        val huge = FakeNode(
            nodeId = 1,
            text = "跳过",
            isClickable = true,
            rect = RuleBounds(0, 0, 1000, 1200),
        )
        assertNull(eval(spec, nodes = listOf(huge), w = 1000, h = 2000))
        // 宽高比例限制
        val ratioSpec = spec(
            type = "clickText",
            action = "click",
            any = listOf("跳过"),
            maxWidthRatio = 0.1f,
            maxHeightRatio = 0.1f,
        )
        val wide = FakeNode(
            nodeId = 2,
            text = "跳过",
            isClickable = true,
            rect = RuleBounds(0, 0, 200, 50),
        )
        assertNull(eval(ratioSpec, nodes = listOf(wide)))
        val targetTooBig = FakeNode(
            nodeId = 3,
            text = "跳过",
            isClickable = true,
            rect = RuleBounds(0, 0, 1000, 1200),
        )
        val child = FakeNode(nodeId = 4, text = "跳过", parent = targetTooBig, rect = RuleBounds(0, 0, 50, 20))
        assertNull(eval(spec, nodes = listOf(child)))
    }

    @Test
    fun oversizedBoundaryIsSameSixtyPercentAreaRule() {
        assertTrue(RuleEvaluator.isOversizedClickTarget(RuleBounds(0, 0, 1000, 1200), 1000, 2000))
        assertFalse(RuleEvaluator.isOversizedClickTarget(RuleBounds(0, 0, 1000, 1199), 1000, 2000))
        assertFalse(RuleEvaluator.isOversizedClickTarget(RuleBounds(0, 0, 100, 100), 0, 2000))
    }

    @Test
    fun pageTextRegexIsSkippedWhenPageTextExceedsInputLimit() {
        val spec = spec(type = "pageText", regex = listOf("第.{1,3}集"))
        val atLimit = "x".repeat(4096 - "第12集".length) + "第12集"
        assertEquals(4096, atLimit.length)
        assertEquals(RuleActionKind.SWIPE_UP, eval(spec, text = atLimit)?.action)
        assertNull(eval(spec, text = atLimit + "x"))
    }

    @Test
    fun douyinLiveCardRegexIgnoresAuthorLiveBadgeOnNormalVideo() {
        // 修复：作者头像的 contentDescription 是「账号名+直播中」（如「杭州日报直播中」），
        // 普通视频不能因此误命中直播推荐卡；独立文案「直播中」仍应命中。
        val liveSpec = spec(
            type = "pageText",
            regex = listOf("(^|\\s)直播中"),
            require = listOf("首页", "朋友"),
            excludeState = "editable",
            minNodes = 130,
            minPageTextLen = 200,
        )
        val nodes = List(130) { FakeNode(nodeId = it) }
        val body = "内容 ".repeat(80)
        val normalVideo = "关注 杭州日报直播中 $body 首页 朋友"
        assertNull(eval(liveSpec, nodes, normalVideo))
        val liveCard = "$body 首页 朋友 直播中 1234 人看过"
        assertEquals(RuleActionKind.SWIPE_UP, eval(liveSpec, nodes, liveCard)?.action)
    }
}
