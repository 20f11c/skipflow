// 判定优先级与关键字表参考 ad-auto（https://github.com/clarithromycine/ad-auto），
// 本项目为独立重写实现；移植清单与许可说明见仓库根目录 NOTICE.md。
package com.skipflow.app.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 页面信号：从无障碍节点树读出的「这一页长什么样」。
 *
 * 短剧检测（片尾）、广告检测（[AdRules]）、规则引擎护栏都依赖这组信号，
 * 所以单独放在这里，避免两份关键词表漂移。本对象只读节点属性，不做动作。
 */
object PageSignals {

    /** 广告渲染视图类名（TextureView）。 */
    const val AD_RENDER_VIEW_CLASS = "TextureView"

    /**
     * 列表/首页特征词。
     *
     * 首页有"继续观看"栏目名、详情页有"下一集"按钮，这些都不是片尾。
     * 真正的片尾是全屏播放器上的浮层，不会同时出现这些列表词汇。
     */
    private val LISTING_KEYWORDS = listOf(
        "搜索", "首页", "推荐", "我的", "历史", "追剧", "频道", "榜单",
    )

    /** 正剧播放控件（出现即视为用户在正常看剧，禁止任何广告动作） */
    private val PLAYBACK_KEYWORDS = listOf(
        "倍速", "选集", "暂停", "播放", "进度条",
        "弹幕", "评论", "点赞", "收藏", "分享",
    )
    private val EPISODE_PATTERN = Regex("第.{1,3}集")

    /** 上滑锁 */
    private val SWIPE_LOCK_KEYWORDS = listOf("后可继续上滑", "秒后继续", "滑动解锁")

    /** 倒计时 */
    private val COUNTDOWN_PATTERN = Regex("""(\d+)\s*[sS秒]""")

    /** 是否是首页/列表/详情之类的非播放页 */
    fun isListingPage(text: String): Boolean = LISTING_KEYWORDS.any { text.contains(it) }

    /** 正剧播放控件 */
    fun hasPlaybackControls(text: String): Boolean {
        if (PLAYBACK_KEYWORDS.any { text.contains(it) }) return true
        if (EPISODE_PATTERN.containsMatchIn(text)) return true
        return false
    }

    /** 倒计时 */
    fun hasCountdown(text: String): Boolean = remainingCountdownSeconds(text) != null

    /** 解析剩余倒计时秒数 */
    fun remainingCountdownSeconds(text: String): Int? =
        COUNTDOWN_PATTERN.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

    /** 上滑锁（"3秒后可继续上滑"之类） */
    fun hasSwipeLock(text: String): Boolean = SWIPE_LOCK_KEYWORDS.any { text.contains(it) }

    /** "即将进入广告"前置提示 */
    fun hasUpcomingAd(text: String): Boolean =
        text.contains("即将播放广告") || text.contains("秒后进入广告")

    /**
     * 面积过大的可点击节点一律不点。
     *
     * 这类节点通常是整页广告创意容器，点下去会进落地页或直播间，
     * 比"什么都不做"糟糕得多。
     */
    fun isOversizedClickTarget(
        node: AccessibilityNodeInfo,
        frameW: Int,
        frameH: Int,
    ): Boolean {
        if (frameW <= 0 || frameH <= 0) return false
        val r = Rect()
        try {
            node.getBoundsInScreen(r)
        } catch (_: Throwable) {
            return true
        }
        val area = r.width().toLong() * r.height().toLong()
        val screen = frameW.toLong() * frameH.toLong()
        return area * 10 >= screen * 6
    }

    /**
     * 找到可点击节点：先看自己，再向上找最多 3 层父节点。
     *
     * 文案往往挂在 TextView 上，而 clickable 在外层容器上，只判断自身会漏掉。
     */
    internal fun clickableAncestor(
        node: AccessibilityNodeInfo?,
        frameW: Int,
        frameH: Int,
    ): AccessibilityNodeInfo? {
        var cur = node
        var depth = 0
        while (cur != null && depth <= 3) {
            if (cur.isClickable && cur.isEnabled && !isOversizedClickTarget(cur, frameW, frameH)) {
                return cur
            }
            cur = try {
                cur.parent
            } catch (_: Throwable) {
                null
            }
            depth++
        }
        return null
    }

    /** 拼接整页文本 */
    fun pageTextOf(nodes: List<AccessibilityNodeInfo>): String {
        val sb = StringBuilder()
        for (node in nodes) {
            node.text?.let { sb.append(it).append(' ') }
            node.contentDescription?.let { sb.append(it).append(' ') }
        }
        return sb.toString()
    }
}
