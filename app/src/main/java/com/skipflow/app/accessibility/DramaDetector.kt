// 检测策略与阈值参考 ad-auto（https://github.com/clarithromycine/ad-auto），
// 本项目为独立重写实现；移植清单与许可说明见仓库根目录 NOTICE.md。
package com.skipflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import com.skipflow.app.AppSettings
import com.skipflow.app.BuildConfig
import com.skipflow.app.DevLog
import com.skipflow.app.rules.RuleEngine
import com.skipflow.app.rules.StatsStore

/**
 * 短剧自动续播 + 广告跳过检测器（协调层）。
 *
 * 第二阶段把原来的 1000 行「检测 + 采集 + 动作 + 护栏」拆成了独立职责：
 * - [NodeTreeCollector]：采集节点树、读前台包名与屏幕矩形
 * - [DramaRules] / [EndCardRules] / [AdRules] / [PageSignals]：只做检测
 * - [SafetyGuard]：冷却、限流、倒计时、稀疏树确认、用户手势暂停等全部护栏
 * - [ActionExecutor]：真正发点击 / 滑动手势
 * - [OrangeProbe]：横屏橙色按钮探测（原样搬出，算法未改）
 *
 * 本类只保留协调逻辑：事件节流、看门狗、重扫调度、把检测结果交给护栏与执行器。
 * 所有阈值与状态机语义与拆分前一致。
 */
class DramaDetector(private val service: AccessibilityService) {

    companion object {
        const val TAG = "DramaDetector"

        /** 窗口切换后延迟重扫间隔 */
        private const val RETRY_DELAY_MS = 350L
        /** 看门狗轮询间隔 */
        private const val WATCHDOG_MS = 3_000L
        /** 距上次检测不足该时长时看门狗不重复扫 */
        private const val WATCHDOG_MIN_IDLE_MS = 2_500L

        /**
         * 内容变化事件的最小扫描间隔。
         *
         * 红果首页有轮播/动画，TYPE_WINDOW_CONTENT_CHANGED 能密集到每 50ms 一条。
         * 每条都全树遍历（实测 80+ 节点）会明显耗电，这里限到约每秒 3 次。
         */
        private const val MIN_SCAN_INTERVAL_MS = 350L

        /** 诊断日志的最小间隔，避免高频扫描刷屏。 */
        private const val REPORT_LOG_GAP_MS = 400L

        /** 横屏橙色按钮探测的轮询参数。 */
        private const val ORANGE_RATIO_FRESH_MS = 2_500L
        private const val ORANGE_RETRY_MS = 1_300L
        private const val ORANGE_HITS_REQUIRED = 2
        private const val LANDSCAPE_POLL_MS = 1_500L
        private const val LANDSCAPE_POLL_MAX = 40

        @Volatile
        var isDragging = false
    }

    private val handler = Handler(Looper.getMainLooper())

    /** 采集与平台查询。 */
    private val collector = NodeTreeCollector(service)
    /** 安全护栏与节流状态。 */
    private val guard = SafetyGuard()
    /** 动作执行器：自己发手势时通知护栏。 */
    private val executor = ActionExecutor(service) {
        guard.markSelfGesture(SystemClock.uptimeMillis())
    }
    /** 横屏橙色按钮探测（截图路径，原样保留）。 */
    private val orangeProbe = OrangeProbe(service)

    // ---- 检测循环自己的状态 ----
    private var lastReportLogAt = 0L
    private var lastConfirmLogAt = 0L
    private var lastOrangeProbeAt = 0L
    private var lastCountedOrangeSeq = 0L
    private var orangeHitCount = 0
    private var orangeRetryPending = false
    private var lastLoggedOrangeSeq = 0L
    private var landscapePollLeft = LANDSCAPE_POLL_MAX
    private var nextLandscapePollAt = 0L
    private var lastDetectAt = 0L
    /** 上次打印过的页面文本，只在变化时打日志 */
    private var lastLoggedPageText = ""

    // 延迟重扫
    private var retryPending = false
    private val retryRunnable = Runnable {
        retryPending = false
        if (isEnabled()) {
            detectAndAct(isWindowStateChange = false)
        }
    }

    /** 用户滑动暂停到期后立刻恢复扫描，不等看门狗。 */
    private val resumeRunnable = Runnable {
        if (isEnabled() && !isDragging && !guard.isUserScrollPaused(SystemClock.uptimeMillis())) {
            detectAndAct(isWindowStateChange = false)
        }
    }

    // 看门狗
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            try {
                if (isEnabled() && !isDragging) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastDetectAt >= WATCHDOG_MIN_IDLE_MS) {
                        detectAndAct(isWindowStateChange = false)
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "看门狗检测异常: $t")
            } finally {
                handler.postDelayed(this, WATCHDOG_MS)
            }
        }
    }

    /**
     * 引擎是否运行。
     *
     * 只看无障碍模式本身：动作类型与具体场景的开关全部交给规则包
     * （规则里用 switch 声明，用户按规则粒度切换）。
     * 想临时停某个 App，关它的订阅即可 —— 引擎本来就按前台包名判定。
     */
    private fun isEnabled(): Boolean = AppSettings.isA11yMode(service)

    fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!isEnabled()) return

        val type = event.eventType

        // 用户手动滑动：暂停自动操作，把主动权交还给他。
        if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            onScrollEvent(event)
            return
        }

        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return

        if (isDragging) return

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // 新窗口 = 重置状态
            guard.onWindowChanged()
            orangeProbe.reset()
            orangeHitCount = 0
            orangeRetryPending = false
            landscapePollLeft = LANDSCAPE_POLL_MAX
            nextLandscapePollAt = 0L
        }

        // 内容变化事件节流：红果首页有轮播/动画，CONTENT_CHANGED 能到每 50ms 一次，
        // 不节流就是持续全树遍历（耗电、发热）。窗口切换事件不节流。
        val now = SystemClock.uptimeMillis()
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            now - lastDetectAt < MIN_SCAN_INTERVAL_MS
        ) {
            return
        }

        detectAndAct(isWindowStateChange = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    }

    fun startWatchdog() {
        handler.removeCallbacks(watchdogRunnable)
        handler.postDelayed(watchdogRunnable, WATCHDOG_MS)
    }

    fun stopWatchdog() {
        handler.removeCallbacks(watchdogRunnable)
    }

    fun scanOnce(onResult: (String) -> Unit = {}) {
        detectAndAct(onResult)
    }

    /**
     * 滚动事件处理：区分「谁滑的」和「往哪个方向滑」。
     *
     * 1. 自己 dispatchGesture 后 1.2 秒内的滚动算自己造成的，忽略。
     * 2. 只有「往回滑」才暂停：往前滑（正常往下刷）不暂停，否则会拖慢广告响应。
     */
    private fun onScrollEvent(event: AccessibilityEvent) {
        if (!isEnabled()) return
        val now = SystemClock.uptimeMillis()
        if (guard.isSelfGesture(now)) return

        val deltaY = runCatching { event.scrollDeltaY }.getOrDefault(0)
        if (deltaY >= 0) return

        guard.onUserScrollBack(now)
        Log.d(TAG, "用户往回滑(Δ=$deltaY)，暂停自动操作 ${SafetyGuard.USER_SCROLL_PAUSE_MS}ms")

        // 暂停到期后主动扫一次，不干等看门狗（否则最长再等 3 秒）
        handler.removeCallbacks(resumeRunnable)
        handler.postDelayed(resumeRunnable, guard.userScrollResumeDelayMs())
    }

    private fun detectAndAct(onResult: (String) -> Unit = {}, isWindowStateChange: Boolean = false) {
        if (isDragging) return
        val startNow = SystemClock.uptimeMillis()
        // 用户刚手动滑过：这期间既不判定也不动作。
        if (guard.isUserScrollPaused(startNow)) {
            report("用户正在手动操作，暂不介入", onResult)
            return
        }
        lastDetectAt = startNow

        val fgPkg = collector.foregroundPackage() ?: run {
            report("无障碍服务尚未就绪", onResult, log = true)
            return
        }
        A11yState.foregroundPackage = fgPkg

        if (fgPkg in NodeTreeCollector.NON_TARGET_PACKAGES) {
            report("当前界面无需检测", onResult)
            return
        }

        // 适配哪些应用由已加载的规则包决定，不再硬编码红果。
        if (!isPackageSupported(fgPkg)) {
            report("当前 App ($fgPkg) 不在检测范围内", onResult)
            return
        }

        // ---- 采集（采集职责已独立到 NodeTreeCollector）----
        val nodes = collector.collect(fgPkg) { isDragging }
        A11yState.lastNodeCount = nodes.size
        if (nodes.isEmpty()) {
            report("未获取到窗口节点", onResult, log = true)
            return
        }

        val pageText = PageSignals.pageTextOf(nodes)
        A11yState.lastText = pageText.take(400)
        val frame = collector.screenFrame()
        val frameW = frame?.width() ?: 0
        val frameH = frame?.height() ?: 0

        // 日志只在 debug 构建里打。
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "scan: fg=$fgPkg nodes=${nodes.size} textLen=${pageText.length}")
            // 页面文本变化时才打印，避免刷屏；排查误判时这是最关键的一行
            if (pageText != lastLoggedPageText) {
                lastLoggedPageText = pageText
                Log.d(TAG, "pageText[${fgPkg}]: ${pageText.take(160)}")
            }
        }

        // 订阅规则优先；规则包未命中或被护栏拦下时回退到内置规则
        var action = RuleEngine.match(service, nodes, pageText, frameW, frameH, fgPkg)
            ?: DramaRules.match(nodes, pageText, frameW, frameH, fgPkg)

        // 规则没命中，但可能是「确认时间还没等够」而不是「不是广告」。
        if (action == null) {
            val wait = RuleEngine.pendingConfirmWaitMs(fgPkg)
            if (wait > 0L) {
                val nowMs = SystemClock.uptimeMillis()
                // 判据命中但还在等确认 —— 诊断关键，同一状态放宽到 2 秒一条。
                if (nowMs - lastConfirmLogAt >= 2_000L) {
                    lastConfirmLogAt = nowMs
                    DevLog.event("scan", "判据命中，等确认 ${wait}ms")
                }
                scheduleRetry(wait.coerceAtLeast(60L), "等待规则确认(${wait}ms)")
            }
        }

        // ---- 横屏橙色按钮检测（仅广告跳过）----
        val nowOrange = SystemClock.uptimeMillis()
        val landscapeAmbiguous = action == null &&
            isLandscapeAmbiguous(frameW, frameH, pageText, fgPkg)

        if (landscapeAmbiguous && nowOrange >= guard.nextAllowedAt) {
            val fresh = orangeProbe.at != 0L && nowOrange - orangeProbe.at <= ORANGE_RATIO_FRESH_MS
            if (!fresh) {
                orangeProbe.request()
                if (!orangeRetryPending) {
                    orangeRetryPending = true
                    scheduleRetry(ORANGE_RETRY_MS, "橙色按钮探测")
                }
                collector.recycleAll(nodes)
                return
            }
            orangeRetryPending = false
            if (orangeProbe.isButton && orangeProbe.seq != lastCountedOrangeSeq) {
                lastCountedOrangeSeq = orangeProbe.seq
                orangeHitCount++
            } else if (!orangeProbe.isButton) {
                orangeHitCount = 0
            }
            if (orangeProbe.seq != lastLoggedOrangeSeq) {
                lastLoggedOrangeSeq = orangeProbe.seq
                Log.d(TAG, "横屏橙色检测: ${orangeProbe.info} 命中 $orangeHitCount/$ORANGE_HITS_REQUIRED")
            }
            if (orangeHitCount >= ORANGE_HITS_REQUIRED) {
                orangeHitCount = 0
                orangeProbe.reset()
                action = DramaAction(
                    DramaActionType.SWIPE_UP,
                    null,
                    DramaRules.REASON_ORANGE_AD,
                    immediate = true,
                )
            } else if (orangeProbe.isButton) {
                orangeProbe.request()
                orangeRetryPending = true
                scheduleRetry(ORANGE_RETRY_MS, "橙色按钮确认")
                collector.recycleAll(nodes)
                return
            }
        } else if (!landscapeAmbiguous) {
            orangeHitCount = 0
        }

        // 横屏模糊态轮询
        if (landscapeAmbiguous && action == null && landscapePollLeft > 0 &&
            nowOrange >= nextLandscapePollAt
        ) {
            landscapePollLeft--
            val wait = if (nowOrange < guard.nextAllowedAt) {
                (guard.nextAllowedAt - nowOrange).coerceAtLeast(200L)
            } else {
                LANDSCAPE_POLL_MS
            }
            nextLandscapePollAt = nowOrange + wait
            orangeProbe.request()
            scheduleRetry(wait, "横屏轮询(剩 $landscapePollLeft)")
        }

        // 稀疏树确认（护栏负责）
        guard.sparseConfirmRemainMs(SystemClock.uptimeMillis(), action?.reason)?.let { remain ->
            scheduleRetry(remain, "稀疏树确认")
            collector.recycleAll(nodes)
            return
        }

        if (action != null) {
            // 倒计时等待（仅广告）
            val isEndCard = action.reason == DramaRules.REASON_END_CARD
            val now = SystemClock.uptimeMillis()
            if (!isEndCard && action.type == DramaActionType.SWIPE_UP &&
                guard.withinCountdownWindow(pageText, now)
            ) {
                guard.resetAdSwipeChain()
                guard.clearCooldown()
                val remain = guard.countdownRemainMs(now)
                Log.i(TAG, "检测到倒计时，滑动推迟 ${remain}ms")
                scheduleRetry(remain.coerceAtLeast(50L), "倒计时结束")
                collector.recycleAll(nodes)
                return
            }

            // 冷却检查（护栏负责）
            val isAdSwipe = action.type == DramaActionType.SWIPE_UP && !isEndCard
            if (!guard.canAct(now, isAdSwipe)) {
                if (guard.shouldLogCooldownNotice(now)) {
                    scheduleRetry(guard.cooldownRemainMs(now), "冷却结束补扫")
                }
                collector.recycleAll(nodes)
                return
            }

            // 设置冷却
            guard.onActionStarted(now, action.reason)
            landscapePollLeft = LANDSCAPE_POLL_MAX
            nextLandscapePollAt = 0L

            Log.i(TAG, "执行动作: ${action.type} (${action.reason})")
            DevLog.event("a11y", "${action.reason}")
            A11yState.lastAction = action.reason
            A11yState.lastActionAt = now

            // ---- 所有动作都经过统一执行器（动作与检测分离）----
            val ok = executor.execute(action)
            if (action.reason == DramaRules.REASON_SPARSE_AD) guard.onSparsePerformed()
            if (ok) {
                runCatching { StatsStore.bump(service, fgPkg, statLabelOf(fgPkg)) }
                // 响应耗时：从规则首次判据命中到现在。只记成功的动作。
                val hitAt = RuleEngine.consumeFirstHitAt()
                if (hitAt > 0L && now >= hitAt) {
                    runCatching { StatsStore.recordLatency(service, now - hitAt) }
                }
            } else {
                // 没执行成功就别留下陈旧的起点，否则下次会算出一个巨大的假耗时
                RuleEngine.consumeFirstHitAt()
            }

            Log.i(TAG, "执行${if (ok) "成功" else "失败"}: ${action.type} (${action.reason})")
            report(if (ok) "已执行: ${action.reason}" else "动作执行失败", onResult, log = true)

            // 广告上滑链补扫（护栏计算间隔）
            if (isAdSwipe) {
                guard.onAdSwipePerformed(now)?.let { gap ->
                    scheduleRetry(gap, "广告上滑补扫")
                }
            }
        } else {
            report("未检测到片尾或广告", onResult)
            maybeScheduleRetry(fgPkg, isWindowStateChange, pageText)
        }
        collector.recycleAll(nodes)
    }

    /**
     * 更新运行状态，并按需落一条诊断日志。
     *
     * @param log 是否写日志。**默认不写** —— 只有真正在处理目标应用时才值得记。
     */
    private fun report(msg: String, onResult: (String) -> Unit, log: Boolean = false) {
        if (log) {
            val now = SystemClock.uptimeMillis()
            if (now - lastReportLogAt >= REPORT_LOG_GAP_MS) {
                lastReportLogAt = now
                DevLog.event("scan", msg)
            }
        }
        A11yState.status = msg
        onResult(msg)
    }

    private fun maybeScheduleRetry(fgPkg: String, isWindowStateChange: Boolean, pageText: String) {
        if (guard.withinCountdownWindow(pageText, SystemClock.uptimeMillis())) {
            guard.clearCooldown()
            guard.resetAdSwipeChain()
            val remain = guard.countdownRemainMs(SystemClock.uptimeMillis())
            scheduleRetry(remain.coerceAtLeast(50L), "倒计时结束")
            return
        }
        if (!isWindowStateChange) return
        if (!isPackageSupported(fgPkg)) return
        scheduleRetry(RETRY_DELAY_MS, "窗口切换")
    }

    private fun scheduleRetry(delay: Long, reason: String) {
        handler.removeCallbacks(retryRunnable)
        retryPending = true
        handler.postDelayed(retryRunnable, delay)
    }

    /**
     * 这个前台包名是否有规则覆盖。
     *
     * 来源是已加载的规则包（含内置红果规则），而不是写死的白名单 ——
     * 加一个订阅源就能支持新 App，不用改代码。
     */
    private fun isPackageSupported(fgPkg: String): Boolean {
        if (fgPkg in DramaRules.supportedPackagesList()) return true
        return runCatching {
            RuleEngine.compiledPackageNames(service).contains(fgPkg)
        }.getOrDefault(false)
    }

    private fun isLandscapeAmbiguous(frameW: Int, frameH: Int, pageText: String, fgPkg: String): Boolean {
        if (frameW <= 0 || frameH <= 0 || frameW <= frameH) return false
        if (fgPkg != DramaRules.HONGUO_PACKAGE) return false
        return !PageSignals.hasPlaybackControls(pageText)
    }

    /** 统计卡片上显示的短名，不认识就退回包名末段。 */
    private fun statLabelOf(pkg: String): String = when (pkg) {
        DramaRules.HONGUO_PACKAGE -> "红果"
        else -> pkg.substringAfterLast('.').take(6)
    }
}
