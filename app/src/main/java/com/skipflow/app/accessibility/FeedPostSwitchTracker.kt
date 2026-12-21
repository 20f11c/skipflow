package com.skipflow.app.accessibility

/**
 * 信息流「当前帖切换」检测（纯状态，时钟/阈值可注入，便于单测与离线回放）。
 *
 * 背景：抖音信息流会把相邻帖子预加载进无障碍树，但运行时只保留 v=True 的可见节点；
 * 当前帖的账号锚点（id=title、文本以 @ 开头）随上滑从「主位」移出，下一条移入。
 * 当锚点从 A 变成 B，说明新帖已完成上屏，它的广告特征也在这一刻完整可见。
 *
 * 用途：给 RuleEngine 一个「跳过 confirmMs」的信号 —— 广告特征是在上屏瞬间才出现的，
 * 此时再等 400ms 纯属浪费。但冷却 / 护栏 / 限流一律保留，只有确认等待被跳过。
 *
 * 安全约束：
 * - 只有上一帧有可靠锚点、且本帧锚点不同，才算一次切换（首帧不算）；
 * - 取 y 落在主视区（[startFrac, endFrac) × H）内、y 最大的 @title 作为锚点，
 *   过滤掉上下过渡态的半截卡片；
 * - 本帧没有可靠锚点时返回 key=null，不更新 lastKey，避免过渡态污染；
 * - 切换后 [windowMs] 内都算 bypass 窗口，防止切换帧恰好被节流/空节点吞掉。
 */
class FeedPostSwitchTracker(
    private val startFrac: Float = 0.6f,
    private val endFrac: Float = 1.05f,
    private val windowMs: Long = 700L,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Anchor(val title: String, val y: Int)
    data class Observation(val key: String?, val bypassConfirm: Boolean)

    private var lastKey: String? = null
    private var lastPkg: String? = null
    private var switchAt = 0L

    fun observe(anchors: List<Anchor>, frameH: Int, pkg: String): Observation {
        if (pkg != lastPkg) {
            lastPkg = pkg
            lastKey = null
            switchAt = 0L
        }
        if (frameH <= 0) return Observation(null, false)

        val lo = frameH * startFrac
        val hi = frameH * endFrac
        val anchor = anchors
            .filter { it.title.startsWith("@") && it.y >= lo && it.y < hi }
            .maxByOrNull { it.y }
            ?: return Observation(null, false)

        val key = anchor.title
        val now = clock()
        if (lastKey != null && lastKey != key) switchAt = now
        lastKey = key
        val inWindow = switchAt > 0L && now - switchAt <= windowMs
        return Observation(key, inWindow)
    }

    fun reset() {
        lastKey = null
        lastPkg = null
        switchAt = 0L
    }
}
