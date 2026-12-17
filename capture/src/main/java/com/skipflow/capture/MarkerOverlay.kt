package com.skipflow.capture

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.min

// 不是 const：十六进制字面量超过 Int 范围会推成 Long，.toInt() 不是常量表达式
private val TINT = 0xFF4DA3FF.toInt()
private val OK = 0xFF3DD68C.toInt()
private val BAD = 0xFFFF6B6B.toInt()

/**
 * 标记悬浮窗。
 *
 * 用法：刷到广告时点一下 —— 立刻抓当前前台应用的节点树，和标注一起落盘。
 *
 * 为什么用悬浮窗而不是回 App 里标：
 * 回 App 会切走前台，目标应用的界面已经不在了，抓不到当时的节点树。
 * 悬浮窗常驻，点的时候目标应用还在前台，数据最准确。
 *
 * 交互（1.3.1 加的，1.3.2 修了尺寸，都是「不用盯着看」也能感知的反馈）：
 * - 按下：缩一下 + 轻震
 * - 抓取中：边框有一圈光绕圈跑 + 提示文字变化。抓取在直播间里可能要几百毫秒，
 *   没有这个圈用户会以为没点上，于是连点
 * - 成功：边框闪绿 + 两下快连击震动
 * - 失败：边框闪红 + 横向抖一下 + 一下长震
 * 三种震动节奏不同，盲着按也能分辨成功失败。
 */
object MarkerOverlay {

    private const val PREFS = "marker_overlay"
    private const val KEY_X = "x"
    private const val KEY_Y = "y"

    private var root: FrameLayout? = null
    private var label: TextView? = null
    private var meta: TextView? = null
    private var statsView: TextView? = null
    private var adButton: TextView? = null
    private var notAdButton: TextView? = null
    private var statsRefresh: Runnable? = null
    private var ring: BorderRing? = null
    private var spinner: Spinner? = null
    private var wm: WindowManager? = null
    private var lp: WindowManager.LayoutParams? = null
    private var appCtx: Context? = null

    private var busy = false
    private var lastNodes = 0
    private var resetTask: Runnable? = null
    private var watchdog: Runnable? = null
    private var slowHint: Runnable? = null

    fun isShowing(): Boolean = root != null

    fun show(ctx: Context): Boolean {
        if (root != null) return true
        val manager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        wm = manager
        appCtx = ctx.applicationContext
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpI(v: Int) = dp(v.toFloat())

        val ringView = BorderRing(ctx)
        val spin = Spinner(ctx).apply { visibility = View.GONE }

        val lab = TextView(ctx).apply {
            text = "页面标记"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
        }
        val metaView = TextView(ctx).apply {
            text = "点按钮 → 标记"
            setTextColor(Color.parseColor("#8AFFFFFF"))
            textSize = 9.5f
            maxLines = 1
            maxWidth = dpI(150)
        }

        val statsTextView = TextView(ctx).apply {
            text = "规则 0 · 手动 0 · 回填 0 · 合计 0"
            setTextColor(Color.parseColor("#B8FFFFFF"))
            textSize = 9f
            maxLines = 1
            maxWidth = dpI(190)
        }

        fun actionButton(text: String): TextView = TextView(ctx).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dpI(8), dpI(4), dpI(8), dpI(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(Color.parseColor("#334DA3FF"))
            }
            isClickable = true
        }
        val adView = actionButton("广告").apply {
            setOnClickListener { mark(Labels.AD) }
        }
        val notAdView = actionButton("非广告").apply {
            setOnClickListener { mark(Labels.NOT_AD) }
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(spin, LinearLayout.LayoutParams(dpI(12), dpI(12)).apply { rightMargin = dpI(7) })
            addView(lab)
            addView(metaView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dpI(8) })
        }
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(adView)
            addView(notAdView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dpI(6) })
        }
        val content = LinearLayout(ctx).apply {
            // 两行布局：宽度受控，避免在窄屏上超出看门狗阈值而被自动关闭。
            orientation = LinearLayout.VERTICAL
            setPadding(dpI(14), dpI(9), dpI(14), dpI(9))
            addView(header, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
            addView(statsTextView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dpI(4) })
            addView(actions, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dpI(6) })
        }

        val pill = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(21f).toFloat()
                setColor(Color.parseColor("#F00F1216"))
                setStroke(dp(1f), Color.parseColor("#2EFFFFFF"))
            }
            addView(content)
            addView(ringView, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ))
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

        // ---------------------------------------------------------- 手势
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
            Haptics.tap(ctx, pill)
            hide()
            Toast.makeText(ctx, "标记悬浮条已收起，可在 App 里重新打开", Toast.LENGTH_SHORT).show()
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
                    downAt = SystemClock.uptimeMillis()
                    press(v, down = true)
                    Haptics.tap(ctx, v)
                    v.postDelayed(longPress, 700)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        v.removeCallbacks(longPress)
                        press(v, down = false)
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
                    press(v, down = false)
                    val isTap = !dragging && !longPressed &&
                        SystemClock.uptimeMillis() - downAt < 500
                    if (dragging) {
                        prefs.edit().putInt(KEY_X, layout.x).putInt(KEY_Y, layout.y).apply()
                    }
                    if (isTap) {
                        // 规则漏判或误判时，由用户手动补标「广告」或「非广告」。
                        meta?.text = "点按钮标记当前页"
                    }
                    true
                }

                else -> true
            }
        }

        root = pill
        label = lab
        meta = metaView
        statsView = statsTextView
        adButton = adView
        notAdButton = notAdView
        ring = ringView
        spinner = spin
        lp = layout
        idle()

        return runCatching {
            manager.addView(pill, layout)
            // 看门狗：万一哪天又量出个铺满屏幕的窗口（会挡死一切点击），
            // 立刻自己收掉，别把用户困在屏幕上。
            pill.post {
                val dm = pill.resources.displayMetrics
                if (pill.width > dm.widthPixels * 0.7f || pill.height > dm.heightPixels * 0.5f) {
                    hide()
                    Toast.makeText(
                        pill.context, "悬浮条尺寸异常，已自动关闭", Toast.LENGTH_LONG,
                    ).show()
                }
            }
            startStatsRefresh()
            true
        }.getOrElse {
            root = null
            label = null
            meta = null
            statsView = null
            adButton = null
            notAdButton = null
            ring = null
            spinner = null
            false
        }
    }

    fun hide() {
        val v = root ?: return
        busy = false
        resetTask?.let { v.removeCallbacks(it) }
        watchdog?.let { v.removeCallbacks(it) }
        slowHint?.let { v.removeCallbacks(it) }
        watchdog = null
        slowHint = null
        runCatching { wm?.removeView(v) }
        root = null
        label = null
        meta = null
        statsView = null
        adButton = null
        notAdButton = null
        ring = null
        spinner = null
        statsRefresh?.let { v.removeCallbacks(it) }
        statsRefresh = null
    }

    // ---------------------------------------------------------------- 状态

    /**
     * 悬浮窗也显示今日广告统计：规则 / 手动 / 时间线回填 / 合计。
     * 每 3 秒在后台线程读一次 labels-v3，只更新 TextView，不占用采集 worker。
     */
    private fun startStatsRefresh() {
        val v = root ?: return
        statsRefresh?.let { v.removeCallbacks(it) }
        val task = object : Runnable {
            override fun run() {
                if (root == null) return
                val ctx = appCtx ?: return
                Thread {
                    val s = runCatching { Labels.summary(ctx) }.getOrNull() ?: Labels.Summary()
                    v.post {
                        if (root == null) return@post
                        statsView?.text = "规则 ${s.ruleAd} · 手动 ${s.manualAd} · 回填 ${s.timelineAd} · 合计 ${s.adSnapshots}"
                    }
                }.start()
                v.postDelayed(this, 3_000L)
            }
        }
        statsRefresh = task
        v.post(task)
    }

    private fun press(v: View, down: Boolean) {
        val anim = v.animate().setDuration(if (down) 70 else 190)
        if (down) {
            anim.scaleX(0.93f).scaleY(0.93f).start()
        } else {
            anim.scaleX(1f).scaleY(1f)
                .setInterpolator(OvershootInterpolator(1.8f))
                .start()
        }
    }

    private fun idle() {
        busy = false
        label?.text = "页面标记"
        label?.setTextColor(Color.WHITE)
        meta?.text = if (lastNodes > 0) "上次 $lastNodes 节点 · 拖我" else "点按钮标记 · 长按收起"
        meta?.setTextColor(Color.parseColor("#8AFFFFFF"))
        setActionEnabled(true)
        spinner?.stop()
        spinner?.visibility = View.GONE
        ring?.stop()
        tintPill(null)
    }

    /** 点击「广告」或「非广告」按钮：即时采集当前 Snapshot，再写页面标签。 */
    private fun mark(labelValue: String = Labels.AD) {
        val v = root ?: return
        appCtx ?: return
        if (busy) return
        val svc = CaptureService.instance
        if (svc == null) {
            settle(false, "无障碍服务没开", 0)
            return
        }
        resetTask?.let { v.removeCallbacks(it) }
        busy = true
        setActionEnabled(false)
        label?.text = "抓取中…"
        label?.setTextColor(Color.WHITE)
        meta?.text = "正在读节点树"
        meta?.setTextColor(Color.parseColor("#8AFFFFFF"))
        spinner?.visibility = View.VISIBLE
        spinner?.start()
        ring?.sweep(TINT)

        // 节点树遍历一次可能超过 3 秒；服务端手动任务截止时间 25 秒，
        // 悬浮窗看门狗必须比它稍长，不能在服务仍在正常读取时误报“超时”。
        watchdog?.let { v.removeCallbacks(it) }
        val wd = Runnable {
            if (busy) settle(false, "读取超时，请重试", 0)
        }
        watchdog = wd
        v.postDelayed(wd, 28_000)
        // 读取较慢时给用户一个进度提示（不是失败），超过 2.5 秒切换文案。
        val slowHint = Runnable {
            if (busy) {
                meta?.text = "读取较慢，继续等待…"
                meta?.setTextColor(Color.parseColor("#8AFFFFFF"))
            }
        }
        this.slowHint?.let { v.removeCallbacks(it) }
        this.slowHint = slowHint
        v.postDelayed(slowHint, 2_500)

        svc.captureAndMark(labelValue) { result ->
            v.post {
                if (!busy) return@post
                if (result.ok) lastNodes = result.nodes
                settle(result.ok, result.detail, result.nodes)
            }
        }
    }

    private fun settle(ok: Boolean, detail: String, nodes: Int) {
        val v = root ?: return
        busy = false
        slowHint?.let { v.removeCallbacks(it) }
        slowHint = null
        watchdog?.let { v.removeCallbacks(it) }
        watchdog = null
        spinner?.stop()
        spinner?.visibility = View.GONE
        val c = if (ok) OK else BAD
        ring?.flash(c)
        tintPill(c)
        label?.text = if (ok) "已标记" else "失败"
        label?.setTextColor(c)
        meta?.text = detail.take(26)
        meta?.setTextColor(Color.argb(0xE6, Color.red(c), Color.green(c), Color.blue(c)))
        setActionEnabled(false)

        val hctx = appCtx
        if (hctx != null) {
            if (ok) Haptics.success(hctx) else Haptics.fail(hctx)
        }
        if (!ok) shake(v)

        resetTask?.let { v.removeCallbacks(it) }
        val r = Runnable { if (!busy) idle() }
        resetTask = r
        v.postDelayed(r, if (ok) 1800 else 2600)
    }

    private fun shake(v: View) {
        val seq = floatArrayOf(0f, -7f, 6f, -4f, 3f, 0f)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val p = (it.animatedValue as Number).toFloat() * (seq.size - 1)
                val i = p.toInt().coerceAtMost(seq.size - 2)
                v.translationX = seq[i] + (seq[i + 1] - seq[i]) * (p - i)
            }
            start()
        }
    }

    private fun setActionEnabled(enabled: Boolean) {
        listOf(adButton, notAdButton).forEach { b ->
            b?.isEnabled = enabled
            b?.alpha = if (enabled) 1f else 0.45f
        }
    }

    private fun tintPill(c: Int?) {
        val v = root ?: return
        val bg = v.background as? GradientDrawable ?: return
        if (c == null) {
            bg.setColor(Color.parseColor("#F00F1216"))
            bg.setStroke((1f * v.resources.displayMetrics.density).toInt(), Color.parseColor("#2EFFFFFF"))
        } else {
            bg.setColor(Color.argb(0xF0, Color.red(c) / 7, Color.green(c) / 7, Color.blue(c) / 7))
            bg.setStroke(
                (1.2f * v.resources.displayMetrics.density).toInt(),
                Color.argb(0x99, Color.red(c), Color.green(c), Color.blue(c)),
            )
        }
        v.invalidate()
    }

    // ------------------------------------------------------------ 自绘控件

    /**
     * 边框跑圈 / 闪一下。
     *
     * 用 PathMeasure 沿圆角矩形取一段弧画，就是「边框一圈加载动画」：
     * 圆角矩形没有现成的「画一部分边框」API，只能把边框做成一条路径再取子段。
     */
    private class BorderRing(ctx: Context) : View(ctx) {

        private val path = Path()
        private val measure = PathMeasure()
        private val segPath = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private var phase = 0f
        private var mode = 0 // 0 无、1 跑圈、2 闪烁
        private var color = TINT
        private var flashAlpha = 0f
        private var sweep: ValueAnimator? = null
        private var flash: ValueAnimator? = null

        init {
            isClickable = false
            isFocusable = false
        }

        /**
         * **必须自报 0×0**。
         *
         * 它是 MATCH_PARENT 塞进 WRAP_CONTENT 的 FrameLayout 里的自绘层。
         * 不重写 onMeasure 时，View 的默认实现 getDefaultSize() 在 AT_MOST 下
         * 直接返回「可用最大值」—— 于是这一层被测成整块屏幕，父容器跟着变成
         * 铺满屏幕的深色面板，把所有点击都吃掉。1.3.1 实测踩过。
         */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(0, 0)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val inset = dp(1.4f)
            val r = RectF(inset, inset, w - inset, h - inset)
            val radius = min(h / 2f - inset, w / 2f)
            path.reset()
            path.addRoundRect(r, radius, radius, Path.Direction.CW)
            measure.setPath(path, false)
        }

        fun sweep(c: Int) {
            color = c
            mode = 1
            flash?.cancel()
            if (sweep?.isRunning == true) {
                invalidate()
                return
            }
            sweep = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = (it.animatedValue as Number).toFloat()
                    invalidate()
                }
                start()
            }
        }

        fun flash(c: Int) {
            color = c
            mode = 2
            sweep?.cancel()
            sweep = null
            flashAlpha = 1f
            flash?.cancel()
            flash = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 900
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    flashAlpha = (it.animatedValue as Number).toFloat()
                    invalidate()
                }
                start()
            }
        }

        fun stop() {
            sweep?.cancel()
            sweep = null
            flash?.cancel()
            flash = null
            mode = 0
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (mode == 0 || measure.length <= 0f) return
            paint.strokeWidth = dp(2.2f)
            if (mode == 1) {
                paint.color = color
                paint.alpha = 255
                drawSegment(canvas, phase, 0.32f)
            } else {
                paint.color = color
                paint.alpha = (flashAlpha * 255).toInt()
                canvas.drawPath(path, paint)
            }
        }

        /** 从 [startF]（0..1）开始画 [lenF] 长度的边框，越过起点会自动绕回去。 */
        private fun drawSegment(canvas: Canvas, startF: Float, lenF: Float) {
            val total = measure.length
            if (total <= 0f) return
            var cur = startF * total
            var remain = lenF * total
            var guard = 0
            while (remain > 1f && guard++ < 4) {
                val take = min(remain, total - cur)
                segPath.reset()
                if (measure.getSegment(cur, cur + take, segPath, true)) {
                    canvas.drawPath(segPath, paint)
                }
                remain -= take
                cur = 0f
            }
        }

        private fun dp(v: Float) = v * resources.displayMetrics.density
    }

    /** 左侧小转圈：抓取中才出现。 */
    private class Spinner(ctx: Context) : View(ctx) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = dp(1.7f)
            color = TINT
        }
        private var angle = 0f
        private var running = false

        private val anim: ValueAnimator by lazy {
            ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 750
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    angle = (it.animatedValue as Number).toFloat()
                    invalidate()
                }
            }
        }

        fun start() {
            if (running) return
            running = true
            anim.start()
        }

        fun stop() {
            if (!running) return
            running = false
            anim.cancel()
        }

        override fun onDraw(canvas: Canvas) {
            if (!running) return
            val inset = paint.strokeWidth / 2f
            canvas.drawArc(
                inset, inset, width - inset, height - inset,
                -90f + angle, 250f, false, paint,
            )
        }

        private fun dp(v: Float) = v * resources.displayMetrics.density
    }
}
