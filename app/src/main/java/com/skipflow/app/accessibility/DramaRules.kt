// 判定优先级与关键字表参考 ad-auto（https://github.com/clarithromycine/ad-auto），
// 本项目为独立重写实现；移植清单与许可说明见仓库根目录 NOTICE.md。
package com.skipflow.app.accessibility

import android.view.accessibility.AccessibilityNodeInfo

/**
 * 内置检测规则的兼容入口。
 *
 * 第二阶段把职责拆了出去：
 * - 页面信号（关键词表、播放控件、倒计时、面积阈值）→ [PageSignals]
 * - 片尾续播检测 → [EndCardRules]
 * - 广告检测 → [AdRules]
 *
 * 这个对象只保留原有公开函数签名，内部委托给上面三个独立对象，
 * 保证规则引擎和调用方不需要一次性改接口，匹配语义与优先级不变。
 *
 * 优先级（从高到低）：
 * 1. 片尾待续播 → 上滑续播（列表页不做，避免首页"继续观看"栏目误触发）
 * 2. 正剧保护：有播放控件/集数文案时，一律不做广告动作
 * 3. 直播广告渲染视图 → 上滑
 * 4. TextureView 广告 → 上滑
 * 5. 广告容器 ID → 上滑
 * 6. 广告角标 → 上滑
 * 7. 跳过/关闭按钮 → 点击
 * 8. 稀疏树兜底 → 上滑（由检测器再做 800ms 持久性确认）
 */
object DramaRules {

    const val HONGUO_PACKAGE = "com.phoenix.read"

    // ---- 动作原因（同时用于日志与 UI 展示）----
    const val REASON_END_CARD = "片尾待续播"
    const val REASON_LIVE_AD = "直播广告(渲染视图)"
    const val REASON_TEXTURE_AD = "试玩广告(TextureView)"
    const val REASON_AD_CONTAINER = "广告容器"
    const val REASON_AD_BADGE = "穿山甲广告(角标)"
    const val REASON_CLICK_RULE = "点击规则"
    const val REASON_SPARSE_AD = "疑似广告(稀疏树)"
    const val REASON_ORANGE_AD = "横屏广告(橙色按钮)"

    /** 广告渲染视图类名（兼容旧引用）。 */
    const val AD_RENDER_VIEW_CLASS = PageSignals.AD_RENDER_VIEW_CLASS

    /** 支持的包名 */
    fun supportedPackagesList(): List<String> = listOf(HONGUO_PACKAGE)

    // ---------------------------------------------------------------- match

    /**
     * 内置检测入口：先片尾、再广告（广告内部先做正剧保护）。
     * 语义与原实现一致。
     */
    fun match(
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        frameW: Int,
        frameH: Int,
        fgPkg: String,
    ): DramaAction? {
        if (fgPkg != HONGUO_PACKAGE) return null
        EndCardRules.match(pageText)?.let { return it }
        return AdRules.match(nodes, pageText, frameW, frameH, fgPkg)
    }

    // ------------------------------------------------------------- helpers

    /** 片尾提示 */
    fun hasEndCard(text: String): Boolean = EndCardRules.hasEndCard(text)

    /** 是否是首页/列表/详情之类的非播放页 */
    fun isListingPage(text: String): Boolean = PageSignals.isListingPage(text)

    /** 正剧播放控件 */
    fun hasPlaybackControls(text: String): Boolean = PageSignals.hasPlaybackControls(text)

    /** 倒计时 */
    fun hasCountdown(text: String): Boolean = PageSignals.hasCountdown(text)

    /** 解析剩余倒计时秒数 */
    fun remainingCountdownSeconds(text: String): Int? =
        PageSignals.remainingCountdownSeconds(text)

    /** 上滑锁（"3秒后可继续上滑"之类） */
    fun hasSwipeLock(text: String): Boolean = PageSignals.hasSwipeLock(text)

    /** "即将进入广告"前置提示 */
    fun hasUpcomingAd(text: String): Boolean = PageSignals.hasUpcomingAd(text)

    /** 直播类广告的渲染视图 */
    fun hasAdRenderView(nodes: List<AccessibilityNodeInfo>): Boolean =
        AdRules.hasAdRenderView(nodes)

    /** TextureView 广告 */
    fun hasAdRenderSurface(nodes: List<AccessibilityNodeInfo>, pageText: String): Boolean =
        AdRules.hasAdRenderSurface(nodes, pageText)

    /** 广告容器 ID 组合 */
    fun hasAdItemContainer(nodes: List<AccessibilityNodeInfo>): Boolean =
        AdRules.hasAdItemContainer(nodes)

    /** 面积过大的可点击节点一律不点。 */
    fun isOversizedClickTarget(
        node: AccessibilityNodeInfo,
        frameW: Int,
        frameH: Int,
    ): Boolean = PageSignals.isOversizedClickTarget(node, frameW, frameH)

    /** 稀疏树广告判定。 */
    fun looksLikeSparseAdItem(
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        frameW: Int,
        frameH: Int,
    ): Boolean = AdRules.looksLikeSparseAdItem(nodes, pageText, frameW, frameH)

    /** 拼接整页文本 */
    fun pageTextOf(nodes: List<AccessibilityNodeInfo>): String = PageSignals.pageTextOf(nodes)
}

/** 动作类型 */
enum class DramaActionType {
    CLICK,
    SWIPE_UP,
    SWIPE_DOWN,
    SWIPE_LEFT,
    SWIPE_RIGHT,
    BACK,
}

/** 匹配到的动作 */
data class DramaAction(
    val type: DramaActionType,
    val node: AccessibilityNodeInfo?,
    val reason: String,
    val immediate: Boolean = false,
)
