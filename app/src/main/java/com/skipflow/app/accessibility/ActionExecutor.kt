package com.skipflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 动作执行器：只负责把 [DramaAction] 变成实际的无障碍操作。
 *
 * 与检测器分离之后，检测器只决定「做什么」（并且先经过安全护栏），
 * 执行器只负责「怎么点 / 怎么滑」。看门狗、冷却、限流与确认留在检测层
 * 和 [SafetyGuard]，执行器不做任何判定。
 *
 * 每次自己发手势（滑动 / 返回）都会回调 [onSelfGesture]，供安全护栏
 * 过滤「自己造成的滚动事件」，行为与旧实现一致。
 */
class ActionExecutor(
    private val service: AccessibilityService,
    private val onSelfGesture: () -> Unit,
) {
    fun execute(action: DramaAction): Boolean = when (action.type) {
        DramaActionType.CLICK -> click(action)
        DramaActionType.SWIPE_UP -> swipe(up = true)
        DramaActionType.SWIPE_DOWN -> swipe(up = false)
        DramaActionType.SWIPE_LEFT -> swipe(horizontal = true, toRight = false)
        DramaActionType.SWIPE_RIGHT -> swipe(horizontal = true, toRight = true)
        DramaActionType.BACK -> {
            onSelfGesture()
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }

    private fun click(action: DramaAction): Boolean {
        val node = action.node ?: return false
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Throwable) { false }
    }

    private fun swipe(up: Boolean = true, horizontal: Boolean = false, toRight: Boolean = true): Boolean {
        val dm = service.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val path = Path()
        if (horizontal) {
            val fromX = if (toRight) w * 0.2f else w * 0.8f
            val toX = if (toRight) w * 0.8f else w * 0.2f
            path.moveTo(fromX, h * 0.5f)
            path.lineTo(toX, h * 0.5f)
        } else {
            val fromY = if (up) h * 0.75f else h * 0.25f
            val toY = if (up) h * 0.25f else h * 0.75f
            path.moveTo(w * 0.5f, fromY)
            path.lineTo(w * 0.5f, toY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 250)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        // 记下时间，之后 1.2 秒内的滚动事件会被认作「自己造成的」而忽略
        onSelfGesture()
        return service.dispatchGesture(gesture, null, null)
    }
}
