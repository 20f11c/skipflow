package com.skipflow.app.rules

/**
 * 规则引擎与采集器共用的人工护栏语义（纯 JVM）。
 *
 * 采集器必须复用这些定义，否则同一个规则在主应用里被护栏跳过、在采集器里却
 * 命中并写成广告标签，训练数据会带上系统性偏差。
 */
object RuleGuardrails {
    private val LISTING_KEYWORDS = listOf(
        "搜索", "首页", "推荐", "我的", "历史", "追剧", "频道", "榜单",
    )
    private val PLAYBACK_KEYWORDS = listOf(
        "倍速", "选集", "暂停", "播放", "进度条",
        "弹幕", "评论", "点赞", "收藏", "分享",
    )
    private val EPISODE_PATTERN = Regex("第.{1,3}集")
    private val COUNTDOWN_PATTERN = Regex("""(\d+)\s*[sS秒]""")

    fun isListingPage(text: String): Boolean = LISTING_KEYWORDS.any { text.contains(it) }

    fun hasPlaybackControls(text: String): Boolean {
        if (PLAYBACK_KEYWORDS.any { text.contains(it) }) return true
        return EPISODE_PATTERN.containsMatchIn(text)
    }

    /** 剩余倒计时秒数；无倒计时返回 null。 */
    fun remainingCountdownSeconds(text: String): Int? =
        COUNTDOWN_PATTERN.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

    /**
     * 规则当前的通用护栏判定，与主应用 RuleEngine 的 0–4 号护栏一致：
     * 返回空串表示允许求值；返回原因串表示本轮命中应被跳过。
     */
    fun skipReason(
        spec: RuleSpec,
        pageText: String,
        frameW: Int,
        frameH: Int,
        switchOn: Boolean = true,
    ): String? {
        if (!switchOn) return "switch_off"
        if (isListingPage(pageText) && !spec.skipGuardrails) return "listing_page"
        if (hasPlaybackControls(pageText) && !spec.immediate && !spec.skipGuardrails) {
            return "playback_controls"
        }
        if (remainingCountdownSeconds(pageText) != null && spec.action.startsWith("swipe")) {
            return "countdown"
        }
        if (frameW > frameH && spec.action.startsWith("swipe")) return "landscape"
        return null
    }
}
