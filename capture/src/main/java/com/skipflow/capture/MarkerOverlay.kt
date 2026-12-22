package com.skipflow.capture

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * 极简悬浮窗：只保留一个「复制全部节点」按钮。
 *
 * 点击后抓取当前前台应用的完整无障碍节点树，复制到剪贴板；
 * 不落盘、不写标签、不显示统计。拖动可挪位置，长按收起。
 */
object MarkerOverlay {

    private const val PREFS = "marker_overlay"
    private const val KEY_X = "x"
    private const val KEY_Y = "y"

    private var root: FrameLayout? = null
    private var copyButton: TextView? = null
    private var wm: WindowManager? = null
    private var appCtx: Context? = null
    private var busy = false
    private var resetTask: Runnable? = null

    fun isShowing(): Boolean = root != null

    fun show(ctx: Context): Boolean {
        if (root != null) return true
        val manager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        wm = manager
        appCtx = ctx.applicationContext
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpI(v: Int) = dp(v.toFloat())

        val button = TextView(ctx).apply {
            text = "复制全部节点"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dpI(12), dpI(7), dpI(12), dpI(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(Color.parseColor("#334DA3FF"))
            }
            // 不要让子 TextView 消费触摸：点击/拖动/长按统一由外层 pill 的 OnTouchListener 处理。
            isClickable = false
            isFocusable = false
        }

        val pill = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(Color.parseColor("#F00F1216"))
                setStroke(dp(1f), Color.parseColor("#2EFFFFFF"))
            }
            addView(button)
            isClickable = true
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val layout = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt(KEY_X, dpI(12))
            y = prefs.getInt(KEY_Y, dpI(180))
        }

        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        var downAt = 0L

        val longPress = Runnable {
            longPressed = true
            hide()
            Toast.makeText(ctx, "悬浮条已收起，可在 App 里重新打开", Toast.LENGTH_SHORT).show()
        }

        pill.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = layout.x
                    startY = layout.y
                    dragging = false
                    longPressed = false
                    downAt = android.os.SystemClock.uptimeMillis()
                    v.postDelayed(longPress, 700)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        v.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        layout.x = startX + dx.toInt()
                        layout.y = startY + dy.toInt()
                        runCatching { wm?.updateViewLayout(v, layout) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress)
                    val isTap = !dragging && !longPressed &&
                        android.os.SystemClock.uptimeMillis() - downAt < 500
                    if (dragging) {
                        prefs.edit().putInt(KEY_X, layout.x).putInt(KEY_Y, layout.y).apply()
                    }
                    if (isTap) copyNodes()
                    true
                }
                else -> true
            }
        }

        root = pill
        copyButton = button
        return runCatching {
            manager.addView(pill, layout)
            true
        }.getOrElse {
            root = null
            copyButton = null
            false
        }
    }

    fun hide() {
        val v = root ?: return
        busy = false
        resetTask?.let { v.removeCallbacks(it) }
        resetTask = null
        runCatching { wm?.removeView(v) }
        root = null
        copyButton = null
        wm = null
    }

    private fun copyNodes() {
        val v = root ?: return
        if (busy) return
        val svc = CaptureService.instance
        if (svc == null) {
            Toast.makeText(v.context, "无障碍服务没开", Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        setEnabled(false)
        copyButton?.text = "读取中…"
        svc.captureAndCopyNodes { result ->
            v.post {
                busy = false
                copyButton?.text = if (result.ok) "已复制 ${result.nodes} 节点" else "失败"
                Toast.makeText(v.context, result.detail, Toast.LENGTH_SHORT).show()
                setEnabled(true)
                resetTask?.let { v.removeCallbacks(it) }
                resetTask = Runnable { copyButton?.text = "复制全部节点" }
                v.postDelayed(resetTask, 1500L)
            }
        }
    }

    private fun setEnabled(enabled: Boolean) {
        copyButton?.isEnabled = enabled
        copyButton?.alpha = if (enabled) 1f else 0.45f
    }
}
