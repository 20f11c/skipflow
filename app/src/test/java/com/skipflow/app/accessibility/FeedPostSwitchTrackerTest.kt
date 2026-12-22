package com.skipflow.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [FeedPostSwitchTracker] 的纯 JVM 单测：切换判定、窗口、过渡态过滤、包隔离。 */
class FeedPostSwitchTrackerTest {

    private class Clock(var now: Long) {
        val get: () -> Long = { now }
    }

    private val h = 2229
    private fun anchor(title: String, y: Int) = FeedPostSwitchTracker.Anchor(title, y)

    @Test
    fun firstFrame_isNotASwitch() {
        val tracker = FeedPostSwitchTracker(clock = { 0L })
        val o = tracker.observe(listOf(anchor("@a", 1918)), h, PKG)
        assertEquals("@a", o.key)
        assertFalse(o.bypassConfirm)
    }

    @Test
    fun samePost_noBypass() {
        val c = Clock(0L)
        val tracker = FeedPostSwitchTracker(clock = c.get)
        tracker.observe(listOf(anchor("@a", 1918)), h, PKG)
        c.now = 100L
        val o = tracker.observe(listOf(anchor("@a", 1918)), h, PKG)
        assertFalse(o.bypassConfirm)
    }

    @Test
    fun switchToNewPost_bypassesWithinWindow() {
        val c = Clock(0L)
        val tracker = FeedPostSwitchTracker(clock = c.get)
        tracker.observe(listOf(anchor("@a", 1918)), h, PKG)
        c.now = 100L
        val o = tracker.observe(listOf(anchor("@b", 1851)), h, PKG)
        assertEquals("@b", o.key)
        assertTrue(o.bypassConfirm)
    }

    @Test
    fun bypassExpires_afterWindow() {
        val c = Clock(0L)
        val tracker = FeedPostSwitchTracker(windowMs = 700L, clock = c.get)
        tracker.observe(listOf(anchor("@a", 1918)), h, PKG)
        c.now = 100L
        assertTrue(tracker.observe(listOf(anchor("@b", 1851)), h, PKG).bypassConfirm)
        c.now = 900L
        assertFalse(tracker.observe(listOf(anchor("@b", 1851)), h, PKG).bypassConfirm)
    }

    @Test
    fun offScreenAnchor_isIgnored() {
        val c = Clock(0L)
        val tracker = FeedPostSwitchTracker(clock = c.get)
        // y 远小于主视区（过渡态的半截上一条）→ 无可靠锚点
        val o = tracker.observe(listOf(anchor("@a", 100)), h, PKG)
        assertNull(o.key)
        assertFalse(o.bypassConfirm)
    }

    @Test
    fun picksLowestVisibleAnchor() {
        val tracker = FeedPostSwitchTracker(clock = { 0L })
        // 当前帖 y=1985，下一条预加载 y=4163（超出 endFrac）→ 只能选 1985
        val o = tracker.observe(
            listOf(anchor("@current", 1985), anchor("@next", 4163)),
            h,
            PKG,
        )
        assertEquals("@current", o.key)
    }

    @Test
    fun missingAnchor_doesNotPoisonLastKey() {
        val c = Clock(0L)
        val tracker = FeedPostSwitchTracker(clock = c.get)
        tracker.observe(listOf(anchor("@a", 1918)), h, PKG)
        c.now = 100L
        tracker.observe(emptyList(), h, PKG) // 过渡态，无锚点
        c.now = 200L
        val o = tracker.observe(listOf(anchor("@a", 1918)), h, PKG)
        // lastKey 没被空帧改掉 → 回到 @a 不算切换
        assertFalse(o.bypassConfirm)
    }

    @Test
    fun packageChange_resetsState() {
        val c = Clock(0L)
        val tracker = FeedPostSwitchTracker(clock = c.get)
        tracker.observe(listOf(anchor("@a", 1918)), h, PKG)
        c.now = 100L
        val o = tracker.observe(listOf(anchor("@b", 1851)), h, "other.pkg")
        // 换包后首帧不算切换
        assertFalse(o.bypassConfirm)
    }

    private companion object {
        const val PKG = "com.ss.android.ugc.aweme"
    }
}
