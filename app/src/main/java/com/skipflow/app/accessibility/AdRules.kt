package com.skipflow.app.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 广告检测（从 [DramaRules] 分离）。
 *
 * 只回答「这一屏是不是广告、该怎么处理」，不负责片尾续播，
 * 也不执行动作与持久确认。匹配顺序与原 DramaRules 逐条一致：
 * 正剧保护 → 横屏只点跳过 → 渲染视图 → TextureView → 容器 → 角标 → 跳过按钮 → 稀疏树。
 */
object AdRules {

    private const val LIVE_AD_RENDER_VIEW_ID = "ttlive_player_render_view"

    /** 穿山甲广告容器的 viewId 尾巴（两个都出现才算） */
    private val AD_CONTAINER_IDS = setOf("ay0", "i0t")

    /** 跳过 / 关闭类按钮文案 */
    private val SKIP_KEYWORDS = listOf("跳过", "关闭", "知道了", "我知道了")

    /**
     * 只检测广告。
     *
     * @param fgPkg 前台包名；仅红果包名参与内置广告检测
     */
    fun match(
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        frameW: Int,
        frameH: Int,
        fgPkg: String,
    ): DramaAction? {
        if (fgPkg != DramaRules.HONGUO_PACKAGE) return null

        // 横屏时播放器控件自动隐藏、读不到文字，正剧保护会失效，
        // 渲染视图类判据（SDK 残留视图）也会误命中 —— 所以横屏一律不启用。
        val landscape = frameW > frameH

        // === 2. 正剧保护：有播放控件就当作用户在看剧 ===
        if (PageSignals.hasPlaybackControls(pageText)) return null

        // === 2.5 横屏：只允许点「跳过/关闭」，不做任何滑动 ===
        // 横屏播放器控件自动隐藏、读不到文字，正剧保护与各种广告判据都会失真，
        // 而横屏里"上滑"不是退出广告的手势。未知情况不动。
        if (landscape) {
            findSkipButton(nodes, frameW, frameH)?.let {
                return DramaAction(DramaActionType.CLICK, it, DramaRules.REASON_CLICK_RULE)
            }
            return null
        }

        // === 3. 广告渲染视图 ===
        if (hasAdRenderView(nodes)) {
            return DramaAction(DramaActionType.SWIPE_UP, null, DramaRules.REASON_LIVE_AD, immediate = true)
        }

        // === 4. TextureView 广告 ===
        if (hasAdRenderSurface(nodes, pageText)) {
            return DramaAction(DramaActionType.SWIPE_UP, null, DramaRules.REASON_TEXTURE_AD, immediate = true)
        }

        // === 5. 广告容器 ===
        if (hasAdItemContainer(nodes)) {
            return DramaAction(DramaActionType.SWIPE_UP, null, DramaRules.REASON_AD_CONTAINER, immediate = true)
        }

        // === 6. 广告角标 ===
        findAdBadge(nodes, frameW, frameH)?.let {
            return DramaAction(DramaActionType.SWIPE_UP, null, DramaRules.REASON_AD_BADGE)
        }

        // === 7. 跳过 / 关闭 ===
        findSkipButton(nodes, frameW, frameH)?.let {
            return DramaAction(DramaActionType.CLICK, it, DramaRules.REASON_CLICK_RULE)
        }

        // === 8. 稀疏树兜底 ===
        if (looksLikeSparseAdItem(nodes, pageText, frameW, frameH)) {
            return DramaAction(DramaActionType.SWIPE_UP, null, DramaRules.REASON_SPARSE_AD)
        }

        return null
    }

    /** 直播类广告的渲染视图 */
    fun hasAdRenderView(nodes: List<AccessibilityNodeInfo>): Boolean =
        nodes.any { it.viewIdResourceName?.contains(LIVE_AD_RENDER_VIEW_ID) == true }

    /**
     * TextureView 广告。
     *
     * 单纯"存在无文字的 TextureView"不够：正剧播放器本身也可能是 TextureView。
     * 因此额外要求整页几乎没有可读文案（真播放页至少有剧名），
     * 减少把正剧播放误判成试玩广告的概率。
     */
    fun hasAdRenderSurface(nodes: List<AccessibilityNodeInfo>, pageText: String): Boolean {
        if (pageText.length >= 24) return false
        return nodes.any {
            it.className?.toString()?.contains(PageSignals.AD_RENDER_VIEW_CLASS) == true &&
                it.text.isNullOrEmpty() &&
                it.contentDescription.isNullOrEmpty()
        }
    }

    /** 广告容器 ID 组合（穿山甲是两个 id 同时出现） */
    fun hasAdItemContainer(nodes: List<AccessibilityNodeInfo>): Boolean {
        val ids = nodes.mapNotNull { it.viewIdResourceName }.toSet()
        return AD_CONTAINER_IDS.all { id -> ids.any { it.endsWith(id) } }
    }

    /** 右上角的"广告"角标 */
    private fun findAdBadge(
        nodes: List<AccessibilityNodeInfo>,
        frameW: Int,
        frameH: Int,
    ): AccessibilityNodeInfo? {
        if (frameW <= 0 || frameH <= 0) return null
        for (node in nodes) {
            val desc = node.contentDescription?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            if (!desc.contains("广告") && !text.contains("广告")) continue
            val rect = Rect()
            try {
                node.getBoundsInScreen(rect)
            } catch (_: Throwable) {
                continue
            }
            if (rect.right > frameW * 0.6 && rect.top < frameH * 0.3) return node
        }
        return null
    }

    /** 跳过 / 关闭按钮：只接受小面积可点击区域 */
    private fun findSkipButton(
        nodes: List<AccessibilityNodeInfo>,
        frameW: Int,
        frameH: Int,
    ): AccessibilityNodeInfo? {
        if (frameW <= 0 || frameH <= 0) return null
        // 用屏幕比例而不是写死像素，避免不同分辨率下判据失效
        val maxW = frameW * 0.28f
        val maxH = frameH * 0.10f
        for (node in nodes) {
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (!SKIP_KEYWORDS.any { text.contains(it) || desc.contains(it) }) continue
            val target = PageSignals.clickableAncestor(node, frameW, frameH) ?: continue
            val rect = Rect()
            try {
                target.getBoundsInScreen(rect)
            } catch (_: Throwable) {
                continue
            }
            if (rect.width() <= maxW && rect.height() <= maxH) return target
        }
        return null
    }

    /**
     * 稀疏树广告判定：节点少 + 文案少 + 无播放控件。
     *
     * 这条规则天然容易误判，所以它的调用方必须再做持久性确认
     * （见 [SafetyGuard.sparseConfirmRemainMs] 的 800ms）。
     */
    fun looksLikeSparseAdItem(
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        frameW: Int,
        frameH: Int,
    ): Boolean {
        if (nodes.size > 50) return false
        if (pageText.length > 20) return false
        if (PageSignals.hasPlaybackControls(pageText)) return false
        if (PageSignals.isListingPage(pageText)) return false
        if (frameW < 500 || frameH < 500) return false
        return true
    }
}
