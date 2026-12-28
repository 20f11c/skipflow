// 检测策略与阈值参考 ad-auto（https://github.com/clarithromycine/ad-auto），
// 本项目为独立重写实现；移植清单与许可说明见仓库根目录 NOTICE.md。
package com.skipflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.skipflow.app.rules.RuleEngine
import com.skipflow.app.rules.StatsStore
import com.skipflow.app.AppSettings
import com.skipflow.app.BuildConfig
import com.skipflow.app.DevLog

/**
 * 短剧自动续播 + 广告跳过检测器。
 * 
 * 基于 ad-auto 的 AdDetector 改造，增加了片尾待续播检测作为最高优先级。
 * 
 * 核心逻辑：
 * 1. 监听无障碍事件（窗口切换 / 内容变化）
 * 2. 遍历当前屏幕所有窗口的节点树
 * 3. 按 DramaRules 优先级匹配并执行动作
 * 4. 看门狗定时轮询（解决静止广告/片尾无事件问题）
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
         * 前台是「没有规则的其它 App」时，看门狗每隔几轮才扫一次（3s × 5 ≈ 15s）。
         *
         * 不能完全停：分屏、其它 App 的透明 Activity 叠在目标 App 上等场景，
         * 切回目标 App 时不一定有窗口切换事件，需要一个低频兜底保证最终能恢复。
         */
        private const val WATCHDOG_OFF_TARGET_EVERY = 5

        /**
         * 内容变化事件的最小扫描间隔。
         *
         * 红果首页有轮播/动画，TYPE_WINDOW_CONTENT_CHANGED 能密集到每 50ms 一条。
         * 每条都全树遍历（实测 80+ 节点）会明显耗电，这里限到约每秒 3 次。
         */
        private const val MIN_SCAN_INTERVAL_MS = 350L
        
        /** 两次动作之间的最小间隔 */
        /**
         * 两次动作之间的最小间隔。
         *
         * 原来是 1500ms，实测偏长：抖音刷到广告时，如果上一个动作刚过，
         * 就要再干等最多 1.5 秒。降到 800ms —— 仍远大于手势本身耗时 250ms，
         * 不会出现动作叠动作；配合规则侧 350ms 扫描间隔，节奏是够的。
         */
        private const val MIN_ACTION_INTERVAL_MS = 800L

        /** 诊断日志的最小间隔，避免高频扫描刷屏。 */
        private const val REPORT_LOG_GAP_MS = 400L

        /** 穿山甲广告冷却时间 */
        private const val PANGLE_AD_COOLDOWN_MS = 6_000L

        /** 稀疏树广告确认时长 */
        private const val SPARSE_AD_CONFIRM_MS = 800L

        /** 信息流当前帖锚点（id=title、@ 开头）的主视区 y 范围，相对屏高。 */
        private const val FEED_ANCHOR_START_FRAC = 0.6f
        private const val FEED_ANCHOR_END_FRAC = 1.05f

        /** 横屏橙色按钮检测相关 */
        private const val ORANGE_RECT_SPAN_FRAC = 0.80f
        private const val ORANGE_RECT_ROW_COVER_MIN = 0.90f
        private const val ORANGE_RECT_COL_COVER_MIN = 0.88f
        private const val ORANGE_RATIO_FRESH_MS = 2_500L
        private const val ORANGE_RETRY_MS = 1_300L
        private const val ORANGE_HITS_REQUIRED = 2
        private const val LANDSCAPE_POLL_MS = 1_500L
        private const val LANDSCAPE_POLL_MAX = 40

        /**
         * 我们自己发手势后，多久内的滚动事件算「自己造成的」。
         *
         * 用来区分「用户手动滑」和「我上滑导致的滚动」：
         * dispatchGesture 之后应用往往立刻抛 TYPE_VIEW_SCROLLED，
         * 这个窗口必须盖住它，否则会把自己的动作误判成用户操作。
         */
        private const val SELF_GESTURE_GRACE_MS = 1_200L

        /**
         * 检测到用户手动滑动后，暂停自动操作多久。
         *
         * 场景：用户往回滑去看广告后面的内容，结果广告还在屏幕上，
         * 引擎判定「这是广告」又把他滑走 —— 用户会觉得 App 在跟他抢。
         *
         * 时长要小：这个窗口对「正常刷到广告」也是生效的（用户刷到广告本身
         * 就是一次滑动），设太大会让自动跳广告明显变慢 —— 实测 3 秒会让
         * 抖音从 1 秒级拖到 3–5 秒。1.2 秒够用户看清自己滑到了哪里，
         * 又不会拖累自动化。
         */
        private const val USER_SCROLL_PAUSE_MS = 1_200L

        
        @Volatile
        var isDragging = false

        /**
         * 最早到期优先：返回新的重扫到期时刻。
         * [existingDue] = 现有待执行到期（0 表示无），[now] 当前时刻，[delay] 新请求延迟。
         * 若现有到期更早（或相等），返回 [existingDue]（保持不变）；否则返回 now+delay。
         * 纯函数，便于单测（Kimi优化方案 阶段C）。
         */
        fun nextRetryDue(existingDue: Long, now: Long, delay: Long): Long {
            val due = now + delay.coerceAtLeast(1L)
            // 仅在现有到期尚未过期且更早（或相等）时保留它；
            // 已过期（<= now）的到期视为无效，允许被新请求替换（Kimi优化方案 阶段C）。
            return if (existingDue > now && existingDue <= due) existingDue else due
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var pendingContentScanAt = 0L
    private val contentScanRunnable = Runnable {
        pendingContentScanAt = 0L
        if (isEnabled()) {
            // 与看门狗一致：任何异常都不能穿透到主线程把整个无障碍服务杀掉（Kimi优化方案 §3.3）。
            try {
                detectAndAct(isWindowStateChange = false)
            } catch (t: Throwable) {
                Log.w(TAG, "内容扫描异常: $t")
            }
        }
    }
    
    // 倒计时状态
    private var countdownDeadlineAt = 0L
    private var lastParsedSeconds = -1
    
    // 动作节流
    private var nextAllowedAt = 0L
    private var lastActionAt = 0L

    // 广告上滑链
    private val adSwipeChain = AdSwipeChain()

    /**
     * 信息流「当前帖刚切换」检测：新帖上屏瞬间跳过规则 confirmMs，
     * 只是加速手段，冷却/护栏/限流一律保留。无 @title 锚点的 App 天然不触发。
     */
    private val feedSwitchTracker = FeedPostSwitchTracker(
        clock = { SystemClock.uptimeMillis() },
    )
    private val anchorRect = Rect()
    private var lastCooldownNoticeAt = 0L
    private var lastReportLogAt = 0L
    private var lastConfirmLogAt = 0L
    private var lastSilentTextureDiagAt = 0L
    
    // 稀疏树确认
    private var sparseAdSinceAt = 0L

    /** 上次我们自己 dispatchGesture 的时间点，用来过滤「自己造成的滚动」。 */
    private var lastSelfGestureAt = 0L

    /** 用户手动滑动后，自动操作暂停到这个时间点。 */
    private var userScrollPausedUntil = 0L
    
    // 截图探测
    private val orangeProbe = LandscapeAdProbe(service, TAG)
    private var lastCountedOrangeSeq = 0L
    private var orangeHitCount = 0
    private var orangeRetryPending = false
    private var lastLoggedOrangeSeq = 0L
    private var landscapePollLeft = LANDSCAPE_POLL_MAX
    private var nextLandscapePollAt = 0L
    private var lastDetectAt = 0L

    /** 最近一次实际扫描的结果分类；看门狗据此决定是否降频。仅主线程读写。 */
    private var lastScanSkip = AccessibilityTreeReader.ScanSkip.NONE
    private var offTargetWatchdogTicks = 0

    /** 屏幕是否亮着；息屏时看门狗停表，由服务的亮/灭屏广播驱动。仅主线程读写。 */
    private var screenInteractive = true

    /** 上次打印过的页面文本，只在变化时打日志 */
    private var lastLoggedPageText = ""
    
    // 延迟重扫
    /** 下一次重扫的到期时刻（uptimeMillis）；0 = 无待执行。用于「最早到期优先」。 */
    private var pendingRetryDueAt = 0L
    private val retryRunnable = Runnable {
        pendingRetryDueAt = 0L
        if (isEnabled()) {
            try {
                detectAndAct(isWindowStateChange = false)
            } catch (t: Throwable) {
                Log.w(TAG, "重扫异常: $t")
            }
        }
    }
    
    /** 用户滑动暂停到期后立刻恢复扫描，不等看门狗。 */
    private val resumeRunnable = Runnable {
        if (isEnabled() && !isDragging && !isUserScrollPaused()) {
            try {
                detectAndAct(isWindowStateChange = false)
            } catch (t: Throwable) {
                Log.w(TAG, "恢复扫描异常: $t")
            }
        }
    }

    // 看门狗
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            // 息屏：停表且不续约，亮屏时由 onScreenStateChanged(true) 重新拉起。
            if (!screenInteractive) return
            try {
                if (isEnabled() && !isDragging) {
                    val now = SystemClock.uptimeMillis()
                    // 上次扫描确认前台是「没有规则的其它 App」（桌面、微信……）：
                    // 降频为低频兜底，不再每 3 秒做一次窗口枚举 + 取根节点。
                    val due = if (lastScanSkip == AccessibilityTreeReader.ScanSkip.UNSUPPORTED) {
                        ++offTargetWatchdogTicks >= WATCHDOG_OFF_TARGET_EVERY
                    } else {
                        offTargetWatchdogTicks = 0
                        true
                    }
                    if (due && now - lastDetectAt >= WATCHDOG_MIN_IDLE_MS) {
                        offTargetWatchdogTicks = 0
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

        // 非目标 App 的内容变化 / 滚动事件直接丢弃：只读事件自带的包名，不走任何 IPC。
        // 服务配置没有限定 packageNames（适配哪些 App 由规则包动态决定），所以所有 App
        // 的事件都会进来；不在这里拦，用户在微信、浏览器里时也会每 350ms 做一次
        // 窗口枚举 + 取根节点，取到包名才发现不支持。自己的悬浮日志刷新也会触发扫描。
        // 窗口切换事件不拦：它负责重置状态、刷新前台包名，且频率很低。
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val evPkg = event.packageName?.toString()
            if (evPkg != null && !isPackageSupported(evPkg)) return
        }

        // 用户手动滑动：暂停自动操作，把主动权交还给他。
        // 场景：用户往回滑去看广告后面那点内容，广告还在屏幕上，
        // 引擎如果继续按规则上滑，就是在跟用户抢操作。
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
            countdownDeadlineAt = 0L
            lastParsedSeconds = -1
            resetAdSwipeChain()
            sparseAdSinceAt = 0L
            orangeProbe.clearFreshness()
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
            // 不丢最后一次内容变化：在节流窗口结束时补扫一次。
            val targetAt = lastDetectAt + MIN_SCAN_INTERVAL_MS
            if (pendingContentScanAt == 0L || targetAt < pendingContentScanAt) {
                pendingContentScanAt = targetAt
                handler.removeCallbacks(contentScanRunnable)
                handler.postDelayed(contentScanRunnable, (targetAt - now).coerceAtLeast(1L))
            }
            return
        }

        // 事件入口的异常也必须被兜住：这是无障碍服务最常见的调用路径，
        // 任何一次未捕获异常都会杀掉同进程的 UI（Kimi优化方案 §3.3）。
        try {
            detectAndAct(isWindowStateChange = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        } catch (t: Throwable) {
            Log.w(TAG, "事件扫描异常: $t")
        }
    }

    fun startWatchdog() {
        handler.removeCallbacks(watchdogRunnable)
        if (!screenInteractive) return
        handler.postDelayed(watchdogRunnable, WATCHDOG_MS)
    }

    /**
     * 亮/灭屏切换（主线程调用）。息屏时停掉看门狗，亮屏时恢复。
     *
     * 亮屏后按全速恢复：解锁后前台可能直接就是目标 App，而解锁不一定
     * 发出目标 App 的窗口切换事件，不能沿用息屏前「在其它 App」的降频状态。
     */
    fun onScreenStateChanged(interactive: Boolean) {
        screenInteractive = interactive
        if (interactive) {
            lastScanSkip = AccessibilityTreeReader.ScanSkip.NONE
            offTargetWatchdogTicks = 0
            startWatchdog()
        } else {
            handler.removeCallbacks(watchdogRunnable)
        }
    }

    /** 服务销毁时调用：清理所有回调并关闭探测执行器。 */
    fun release() {
        handler.removeCallbacks(retryRunnable)
        handler.removeCallbacks(resumeRunnable)
        handler.removeCallbacks(watchdogRunnable)
        handler.removeCallbacks(contentScanRunnable)
        pendingContentScanAt = 0L
        pendingRetryDueAt = 0L
        orangeProbe.close()
    }

    fun scanOnce(onResult: (String) -> Unit = {}) {
        detectAndAct(onResult)
    }

    /**
     * 滚动事件处理：区分「谁滑的」和「往哪个方向滑」。
     *
     * 两层判断：
     * 1. **谁滑的**：dispatchGesture 之后 1.2 秒内的滚动算自己造成的，忽略。
     *    不用手势回调精确标记是因为那个回调时机不可靠（有时不回调）。
     * 2. **哪个方向**：只有「往回滑」才暂停。
     *    - 往回滑（scrollDeltaY < 0，内容往后翻）= 用户在找已经看过的内容，
     *      这时引擎再上滑就是在跟他抢。
     *    - 往前滑（正常往下刷）= 用户就是在往下看，引擎该正常接管，
     *      不能暂停 —— 否则「刷到广告」这个动作本身就会把自动跳广告拖慢。
     *
     * 这个区分是实测出来的：一开始对所有滑动都暂停，抖音的广告响应
     * 从 1 秒级被拖到 3–5 秒，因为刷到广告那一下也是滑动。
     */
    private fun onScrollEvent(event: AccessibilityEvent) {
        if (!isEnabled()) return
        val now = SystemClock.uptimeMillis()
        if (now - lastSelfGestureAt < SELF_GESTURE_GRACE_MS) {
            // 自己刚滑过，这个滚动是我造成的，忽略
            return
        }

        // 方向：负值 = 内容往回滚（用户在看前面已看过的内容）
        // 有些 App 不填这个字段（返回 0），此时按「不暂停」处理更安全：
        // 宁可偶尔跟用户抢一下，也不要让自动化整体变慢。
        val deltaY = runCatching { event.scrollDeltaY }.getOrDefault(0)
        if (deltaY >= 0) {
            // 往前滑或拿不到方向：不暂停，让引擎正常工作
            return
        }

        userScrollPausedUntil = now + USER_SCROLL_PAUSE_MS
        resetAdSwipeChain()
        sparseAdSinceAt = 0L
        RuleEngine.clearFirstHitAt()
        Log.d(TAG, "用户往回滑(Δ=$deltaY)，暂停自动操作 ${USER_SCROLL_PAUSE_MS}ms")

        // 暂停到期后主动扫一次，不干等看门狗（否则最长再等 3 秒）
        handler.removeCallbacks(resumeRunnable)
        handler.postDelayed(resumeRunnable, USER_SCROLL_PAUSE_MS + 80L)
    }

    /** 当前是否处在「用户刚滑过」的暂停窗口里。 */
    private fun isUserScrollPaused(): Boolean =
        SystemClock.uptimeMillis() < userScrollPausedUntil

    private fun resetAdSwipeChain() {
        adSwipeChain.reset()
    }

    /** 复用的扫描缓冲（仅在主线程 detectAndAct 内使用，finally 中回收并清空）。 */
    private val scanNodes = ArrayList<AccessibilityNodeInfo>(128)
    private val pageTextBuilder = StringBuilder(1024)

    private fun detectAndAct(onResult: (String) -> Unit = {}, isWindowStateChange: Boolean = false) {
        if (isDragging) return
        // 用户刚手动滑过：这期间既不判定也不动作。
        // 只跳过动作是不够的 —— 判定还会累计 confirmMs、改 adSwipeStreak，
        // 等暂停结束可能立刻触发一次"补动作"，仍然是在跟用户抢。
        if (isUserScrollPaused()) {
            report("用户正在手动操作，暂不介入", onResult)
            return
        }
        pendingContentScanAt = 0L
        handler.removeCallbacks(contentScanRunnable)
        lastDetectAt = SystemClock.uptimeMillis()

        val nodes = scanNodes
        nodes.clear()
        pageTextBuilder.setLength(0)
        try {
            val scan = AccessibilityTreeReader.collectScan(
                service = service,
                out = nodes,
                shouldStop = { isDragging },
                pageText = pageTextBuilder,
                supported = { isPackageSupported(it) },
            )
            lastScanSkip = scan.skip
            val fgPkg = scan.packageName ?: run {
                RuleEngine.clearFirstHitAt()
                report("无障碍服务尚未就绪", onResult, log = true)
                return
            }
            A11yState.foregroundPackage = fgPkg

            when (scan.skip) {
                AccessibilityTreeReader.ScanSkip.NON_TARGET -> {
                    RuleEngine.clearFirstHitAt()
                    report("当前界面无需检测", onResult)
                    return
                }
                AccessibilityTreeReader.ScanSkip.UNSUPPORTED -> {
                    // 适配哪些应用由已加载的规则包决定，不再硬编码红果。
                    RuleEngine.clearFirstHitAt()
                    report("当前 App ($fgPkg) 不在检测范围内", onResult)
                    return
                }
                AccessibilityTreeReader.ScanSkip.NO_WINDOW -> {
                    RuleEngine.clearFirstHitAt()
                    report("无障碍服务尚未就绪", onResult, log = true)
                    return
                }
                AccessibilityTreeReader.ScanSkip.NONE -> Unit
            }
            A11yState.lastNodeCount = nodes.size
            if (nodes.isEmpty()) {
                // 这里已经在目标应用内，拿不到节点是真问题，值得记
                RuleEngine.clearFirstHitAt()
                report("未获取到窗口节点", onResult, log = true)
                return
            }

            val pageText = pageTextBuilder.toString()
            A11yState.lastText = pageText.take(400)
            val frameW = scan.frame.width()
            val frameH = scan.frame.height()

            // 当前帖切换检测：只读已经收集到的可见节点，不额外遍历无障碍树。
            // 锚点缺失（过渡态/非信息流）时 observe 返回 false，行为与原来完全一致。
            val switchObs = feedSwitchTracker.observe(
                anchors = currentPostAnchors(nodes, frameH),
                frameH = frameH,
                pkg = fgPkg,
            )

            // 日志只在 debug 构建里打。
            // 原来这两行无条件每帧执行：字符串拼接 + logcat 写入在事件密集时
            // （红果首页轮播可到 50ms 一次）本身就是可观的开销，Release 版不需要。
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "scan: fg=$fgPkg nodes=${nodes.size} textLen=${pageText.length}")
                // 页面文本变化时才打印，避免刷屏；排查误判时这是最关键的一行
                if (pageText != lastLoggedPageText) {
                    lastLoggedPageText = pageText
                    Log.d(TAG, "pageText[${fgPkg}]: ${pageText.take(160)}")
                }
            }
            
            // 订阅规则优先；只有规则包“没有命中/未加载”时才回退内置规则。
            // 如果某条订阅规则已经命中判据，但被确认计时、规则冷却或限流抑制，
            // 本轮必须等待，不能回退到内置规则绕过这些状态检查。
            var action = RuleEngine.match(
                ctx = service,
                nodes = nodes,
                pageText = pageText,
                frameW = frameW,
                frameH = frameH,
                fgPkg = fgPkg,
                bypassConfirm = switchObs.bypassConfirm,
            )
            val ruleSuppressed = action == null && RuleEngine.isLastMatchSuppressed()
            if (action == null && !ruleSuppressed) {
                action = DramaRules.match(nodes, pageText, frameW, frameH, fgPkg)
            }
            if (action == null) {
                logSilentTextureCandidate(nodes, pageText, ruleSuppressed)
            }

            // 规则没命中，但可能是「确认时间还没等够」而不是「不是广告」。
            // 这时主动安排一次短延迟重扫，而不是干等下一个界面事件 ——
            // 内容事件被 350ms 节流挡掉、或页面静止不产生事件时，
            // 光靠事件碰运气会把响应拖到 1 秒以上。
            // 引擎会回报「还有规则在等确认」以及还要等多久。
            if (action == null && ruleSuppressed) {
                val delay = RuleEngine.suppressedRetryDelayMs()
                if (delay > 0L) scheduleRetry(delay, "规则抑制(${RuleEngine.lastMatchSuppressedReason ?: "unknown"})")
            }
            if (action == null) {
                val wait = RuleEngine.pendingConfirmWaitMs(fgPkg)
                if (wait > 0L) {
                    // 这条是诊断关键：判据已命中、只是确认没等够，还要等多久。
                    val nowMs = SystemClock.uptimeMillis()
                    // 判据命中但还在等确认 —— 这是「为什么慢了」的关键证据，
                    // 但同一条等待会被反复触发，所以放宽到 2 秒一条，
                    // 400ms 那档对「等确认」这种持续状态太密了。
                    if (nowMs - lastConfirmLogAt >= 2_000L) {
                        lastConfirmLogAt = nowMs
                        val ruleId = RuleEngine.lastPendingRuleId ?: "?"
                        DevLog.event("scan", "判据命中(${ruleId})，持续确认中（剩余 ${wait}ms）")
                    }
                    scheduleRetry(wait.coerceAtLeast(60L), "等待规则确认(${wait}ms)")
                }
            }
            
            // 横屏橙色按钮检测（仅广告跳过）
            val nowOrange = SystemClock.uptimeMillis()
            val landscapeAmbiguous = action == null &&
                isLandscapeAmbiguous(frameW, frameH, pageText, fgPkg)
                
            if (landscapeAmbiguous && nowOrange >= nextAllowedAt) {
                val fresh = orangeProbe.at != 0L && nowOrange - orangeProbe.at <= ORANGE_RATIO_FRESH_MS
                if (!fresh) {
                    orangeProbe.request()
                    if (!orangeRetryPending) {
                        orangeRetryPending = true
                        scheduleRetry(ORANGE_RETRY_MS, "橙色按钮探测")
                    }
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
                    orangeProbe.clearFreshness()
                    // 橙色按钮是截图探测得到的合成动作，不属于任何规则命中；
                    // 清掉 RuleEngine 可能残留的 confirm 起点，避免把旧规则耗时算到它头上。
                    RuleEngine.clearFirstHitAt()
                    action = DramaAction(DramaActionType.SWIPE_UP, null, DramaRules.REASON_ORANGE_AD, immediate = true)
                } else if (orangeProbe.isButton) {
                    orangeProbe.request()
                    orangeRetryPending = true
                    scheduleRetry(ORANGE_RETRY_MS, "橙色按钮确认")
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
                val wait = if (nowOrange < nextAllowedAt) {
                    (nextAllowedAt - nowOrange).coerceAtLeast(200L)
                } else {
                    LANDSCAPE_POLL_MS
                }
                nextLandscapePollAt = nowOrange + wait
                orangeProbe.request()
                scheduleRetry(wait, "横屏轮询(剩 $landscapePollLeft)")
            }
            
            // 稀疏树确认
            if (action?.reason != DramaRules.REASON_SPARSE_AD) {
                sparseAdSinceAt = 0L
            } else {
                val nowSparse = SystemClock.uptimeMillis()
                if (sparseAdSinceAt == 0L) sparseAdSinceAt = nowSparse
                val held = nowSparse - sparseAdSinceAt
                if (held < SPARSE_AD_CONFIRM_MS) {
                    scheduleRetry((SPARSE_AD_CONFIRM_MS - held).coerceAtLeast(50L), "稀疏树确认")
                    // 保留同候选的首次命中起点：800ms 稀疏确认属于「识别到动作」
                    // 的耗时，和 confirmMs 一样应计入。若此间换候选/丢候选/离开目标页，
                    // RuleEngine.markHit(新 key)/clear 或检测器其它清理路径会清掉它。
                    return
                }
            }
            
            if (action != null) {
                // 倒计时等待（仅广告）
                val isEndCard = action.reason == DramaRules.REASON_END_CARD
                if (!isEndCard && action.type == DramaActionType.SWIPE_UP && withinCountdownWindow(pageText)) {
                    resetAdSwipeChain()
                    nextAllowedAt = 0
                    val remain = countdownDeadlineAt - SystemClock.uptimeMillis()
                    Log.i(TAG, "检测到倒计时，滑动推迟 ${remain}ms")
                    scheduleRetry(remain.coerceAtLeast(50L), "倒计时结束")
                    RuleEngine.clearFirstHitAt()
                    return
                }
                
                // 冷却检查
                val isAdSwipe = action.type == DramaActionType.SWIPE_UP && !isEndCard
                val now = SystemClock.uptimeMillis()
                if (isAdSwipe) adSwipeChain.resetIfStale(now)
                val adSwipeRetry = isAdSwipe && adSwipeChain.canRetry(now)

                if (now < nextAllowedAt && !adSwipeRetry) {
                    if (now - lastCooldownNoticeAt >= 500L) {
                        lastCooldownNoticeAt = now
                        val remain = (nextAllowedAt - now).coerceAtLeast(50L)
                        scheduleRetry(remain, "冷却结束补扫")
                    }
                    RuleEngine.clearFirstHitAt()
                    return
                }
                
                // 设置冷却
                val cooldown = if (action.reason.contains("穿山甲")) {
                    PANGLE_AD_COOLDOWN_MS
                } else {
                    MIN_ACTION_INTERVAL_MS
                }
                nextAllowedAt = now + cooldown
                lastActionAt = now
                landscapePollLeft = LANDSCAPE_POLL_MAX
                nextLandscapePollAt = 0L
                
                Log.i(TAG, "执行动作: ${action.type} (${action.reason})")
                if (switchObs.bypassConfirm) {
                    DevLog.event("a11y", "切换免确认: ${switchObs.key ?: "?"} → ${action.reason}")
                }
                DevLog.event("a11y", "${action.reason}")
                A11yState.lastAction = action.reason
                A11yState.lastActionAt = now

                val ok = runCatching { perform(action, nodes) }.getOrDefault(false)
                if (action.reason == DramaRules.REASON_SPARSE_AD) sparseAdSinceAt = 0L
                if (ok) {
                    runCatching { StatsStore.bump(service, fgPkg, statLabelOf(fgPkg)) }
                    // 响应耗时：从规则首次判据命中到现在。只记成功的动作，
                    // 失败的不该拉低平均值。注意这个数**不是**「节省的时间」——
                    // 广告原本多长我们读不到，但「自动化多快」是能如实测量的。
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
                
                // 广告上滑链补扫
                if (isAdSwipe) {
                    adSwipeChain.recordAction(now)?.let { gap ->
                        scheduleRetry(gap, "广告上滑补扫")
                    }
                }
            } else {
                report("未检测到片尾或广告", onResult)
                maybeScheduleRetry(fgPkg, isWindowStateChange, pageText)
            }
        } finally {
            AccessibilityTreeReader.recycleAll(nodes)
            nodes.clear()
            pageTextBuilder.setLength(0)
        }
    }

    /** 统一上报：同时写状态对象和回调，避免 UI 与日志不一致。 */
    /**
     * 更新运行状态，并按需落一条诊断日志。
     *
     * @param log 是否写日志。**默认不写** —— 只有真正在处理目标应用时才值得记。
     *
     * 为什么要有这个开关：这个方法被所有提前返回分支共用，包括
     * 「桌面/系统界面/别的 App 在前台」这类情况。那些分支在用户日常使用中
     * 每秒都会触发，全部落盘会把日志刷成「当前界面无需检测」的复读机，
     * 真正有用的记录（为什么该跳没跳、卡在哪个护栏）全被淹掉。
     */
    /**
     * 从可见节点里取当前帖的账号锚点（id=title、文本 @ 开头、落在主视区下缘）。
     * 只复用本轮 collectNodes 已经拿到的节点，不额外做无障碍 IPC。
     */
    private fun currentPostAnchors(
        nodes: List<AccessibilityNodeInfo>,
        frameH: Int,
    ): List<FeedPostSwitchTracker.Anchor> {
        if (frameH <= 0) return emptyList()
        val lo = frameH * FEED_ANCHOR_START_FRAC
        val hi = frameH * FEED_ANCHOR_END_FRAC
        val out = ArrayList<FeedPostSwitchTracker.Anchor>(2)
        for (node in nodes) {
            val id = node.viewIdResourceName ?: continue
            if (!id.endsWith("/title")) continue
            val title = node.text?.toString() ?: continue
            if (!title.startsWith("@")) continue
            try {
                node.getBoundsInScreen(anchorRect)
            } catch (_: Throwable) {
                continue
            }
            if (anchorRect.top < lo || anchorRect.top >= hi) continue
            out.add(FeedPostSwitchTracker.Anchor(title, anchorRect.top))
        }
        return out
    }

    /**
     * 零/极少文案的 TextureView 页若规则与内置兜底都没出动作，把护栏/抑制状态写进运行日志。
     * 否则 `选集`/`收藏` 等短漏读词触发正剧护栏时会全程静默，日志里完全看不出拦截原因。
     */
    private fun logSilentTextureCandidate(
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        ruleSuppressed: Boolean,
    ) {
        val now = SystemClock.uptimeMillis()
        if (now - lastSilentTextureDiagAt < 5_000L) return
        val hasTexture = nodes.any {
            it.className?.toString()?.contains(DramaRules.AD_RENDER_VIEW_CLASS) == true
        }
        if (!hasTexture) return
        val listing = DramaRules.isListingPage(pageText)
        val controls = DramaRules.hasPlaybackControls(pageText)
        // 正剧播放器本身也是 TextureView，有播放控件或在列表页时不动作是正常行为，不打警告。
        if (listing || controls) return
        val suppressed = if (ruleSuppressed) RuleEngine.lastMatchSuppressedReason else null
        // 规则自身的短冷却属正常节奏（冷却结束会自动补滑），不作为警告刷进「警告+」。
        if (suppressed == "cooldown") return
        lastSilentTextureDiagAt = now
        val throttleInfo = if (suppressed == "throttle") {
            " throttle=${RuleEngine.lastMatchThrottleKind}:${RuleEngine.lastThrottleRemainMs}ms"
        } else ""
        DevLog.w(
            "SDLog",
            "[scan] TextureView页未出动作: nodes=${nodes.size} textLen=${pageText.length} " +
                "listing=$listing playback=$controls suppressed=$suppressed$throttleInfo " +
                "text=${pageText.take(40)}",
        )
    }

    private fun report(msg: String, onResult: (String) -> Unit, log: Boolean = false) {
        if (log) {
            val now = SystemClock.uptimeMillis()
            if (now - lastReportLogAt >= REPORT_LOG_GAP_MS) {
                lastReportLogAt = now
                if (msg.startsWith("动作执行失败") || msg.startsWith("未获取到")) {
                    DevLog.w("SDLog", "[scan] $msg")
                } else {
                    DevLog.event("scan", msg)
                }
            }
        }
        A11yState.status = msg
        onResult(msg)
    }

    private fun withinCountdownWindow(pageText: String): Boolean {
        val now = SystemClock.uptimeMillis()
        val remaining = DramaRules.remainingCountdownSeconds(pageText)
        if (remaining != null && remaining in 1..30) {
            val deadline = now + remaining * 1000L + 300L
            val isRestart = remaining > lastParsedSeconds
            val isEarlier = countdownDeadlineAt != 0L && deadline < countdownDeadlineAt
            if (countdownDeadlineAt == 0L || isRestart || isEarlier) {
                countdownDeadlineAt = deadline
            }
            lastParsedSeconds = remaining
        }
        if (countdownDeadlineAt != 0L && now < countdownDeadlineAt) return true
        countdownDeadlineAt = 0L
        lastParsedSeconds = -1
        return false
    }

    private fun maybeScheduleRetry(fgPkg: String, isWindowStateChange: Boolean, pageText: String) {
        if (withinCountdownWindow(pageText)) {
            nextAllowedAt = 0
            resetAdSwipeChain()
            val remain = countdownDeadlineAt - SystemClock.uptimeMillis()
            scheduleRetry(remain.coerceAtLeast(50L), "倒计时结束")
            return
        }
        if (!isWindowStateChange) return
        if (!isPackageSupported(fgPkg)) return
        scheduleRetry(RETRY_DELAY_MS, "窗口切换")
    }

    /**
     * 安排一次重扫，采用「最早到期优先」：
     * 已有一个更早的重扫在等待时，后到的（更晚的）请求不能覆盖它，
     * 否则短延迟确认会被长延迟冷却/轮询吞掉，响应变慢（Kimi优化方案 §3.3 / 阶段C）。
     */
    private fun scheduleRetry(delay: Long, reason: String) {
        val now = SystemClock.uptimeMillis()
        val due = nextRetryDue(pendingRetryDueAt, now, delay)
        // 已有更早或同一时刻的待执行：保留它，不重排。
        if (due == pendingRetryDueAt) return
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "scheduleRetry +${delay}ms ($reason), due=$due")
        }
        handler.removeCallbacks(retryRunnable)
        pendingRetryDueAt = due
        handler.postDelayed(retryRunnable, delay.coerceAtLeast(1L))
    }

    /**
     * 这个前台包名是否有规则覆盖。
     *
     * 来源是已加载的规则包（含内置红果规则），而不是写死的白名单 ——
     * 加一个订阅源就能支持新 App，不用改代码。
     */
    private fun isPackageSupported(fgPkg: String): Boolean {
        if (fgPkg == DramaRules.HONGUO_PACKAGE) return true
        return runCatching {
            RuleEngine.compiledPackageNames(service).contains(fgPkg)
        }.getOrDefault(false)
    }

    private fun isLandscapeAmbiguous(frameW: Int, frameH: Int, pageText: String, fgPkg: String): Boolean {
        if (frameW <= 0 || frameH <= 0 || frameW <= frameH) return false
        if (fgPkg != DramaRules.HONGUO_PACKAGE) return false
        return !DramaRules.hasPlaybackControls(pageText)
    }

    /** 统计卡片上显示的短名，不认识就退回包名末段。 */
    private fun statLabelOf(pkg: String): String = when (pkg) {
        DramaRules.HONGUO_PACKAGE -> "红果"
        else -> pkg.substringAfterLast('.').take(6)
    }

    private fun perform(action: DramaAction, nodes: List<AccessibilityNodeInfo>): Boolean {
        return when (action.type) {
            DramaActionType.CLICK -> {
                val node = action.node ?: return false
                try {
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (_: Throwable) { false }
            }
            DramaActionType.SWIPE_UP -> {
                // 游戏/试玩广告用 TextureView 渲染，常拦截触摸（requestDisallowInterceptTouchEvent），
                // 导致 dispatchGesture 返回成功但列表不翻页；此时优先滚动承载它的列表容器。
                val isTextureAd = action.reason == DramaRules.REASON_TEXTURE_AD ||
                    nodes.any {
                        it.className?.toString()?.contains(DramaRules.AD_RENDER_VIEW_CLASS) == true
                    }
                val isAdSwipe = action.reason != DramaRules.REASON_END_CARD
                if (isAdSwipe && isTextureAd && scrollTextureAdContainer(nodes)) {
                    DevLog.event("a11y", "容器滚动: ${action.reason}")
                    true
                } else if (isAdSwipe && isTextureAd) {
                    swipe(up = true, startYRatio = 0.62f, endYRatio = 0.20f)
                } else {
                    swipe(up = true)
                }
            }
            DramaActionType.SWIPE_DOWN -> swipe(up = false)
            DramaActionType.SWIPE_LEFT -> swipe(horizontal = true, toRight = false)
            DramaActionType.SWIPE_RIGHT -> swipe(horizontal = true, toRight = true)
            DramaActionType.BACK -> {
                lastSelfGestureAt = SystemClock.uptimeMillis()
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
        }
    }

    /**
     * 从可见 TextureView 向上找最近的纵向全宽可滚动容器（信息流 RecyclerView/内层 ViewPager），
     * 执行 ACTION_SCROLL_FORWARD 翻页。只选宽度 ≥80% 屏宽、高度 ≥50% 屏高且高不小于宽的容器，
     * 避免误滚横向卡片流或外层横向切 Tab 的 ViewPager。
     * 注意：红果直播带货广告的 ttlive_player_render_view 嵌套很深，实测可滚动 RecyclerView
     * 在其上方第 14 层父节点（原上限 8 层找不到，会退回手势滑动且直播画面吃手势导致不翻页）。
     */
    private fun scrollTextureAdContainer(nodes: List<AccessibilityNodeInfo>): Boolean {
        val dm = service.resources.displayMetrics
        val screenW = dm.widthPixels.toFloat()
        val screenH = dm.heightPixels.toFloat()
        if (screenW <= 0f || screenH <= 0f) return false
        val rect = Rect()
        val anchors = nodes.filter {
            it.className?.toString()?.contains(DramaRules.AD_RENDER_VIEW_CLASS) == true
        }
        for (anchor in anchors) {
            var cur = try { anchor.parent } catch (_: Throwable) { null }
            var depth = 0
            while (cur != null && depth < 24) {
                depth++
                val next = try { cur.parent } catch (_: Throwable) { null }
                val node = cur
                var scrolled = false
                try {
                    if (node.isScrollable) {
                        node.getBoundsInScreen(rect)
                        val w = rect.width()
                        val h = rect.height()
                        if (w >= screenW * 0.8f && h >= screenH * 0.5f && h >= w &&
                            !hasHorizontalOffscreenChild(node, rect)
                        ) {
                            scrolled = node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        }
                    }
                } catch (_: Throwable) {
                    scrolled = false
                } finally {
                    try { node.recycle() } catch (_: Throwable) {}
                }
                if (scrolled) {
                    next?.let { try { it.recycle() } catch (_: Throwable) {} }
                    lastSelfGestureAt = SystemClock.uptimeMillis()
                    return true
                }
                cur = next
            }
            cur?.let { try { it.recycle() } catch (_: Throwable) {} }
        }
        return false
    }

    /** 子节点横向超出容器可视范围（如左右分页 ViewPager），说明 ACTION_SCROLL_FORWARD 会切 Tab 而不是翻页。 */
    private fun hasHorizontalOffscreenChild(node: AccessibilityNodeInfo, rect: Rect): Boolean {
        val count = try { node.childCount } catch (_: Throwable) { 0 }
        val childRect = Rect()
        for (i in 0 until minOf(count, 8)) {
            val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
            try {
                child.getBoundsInScreen(childRect)
                if (childRect.width() > 0 &&
                    (childRect.left >= rect.right - 8 || childRect.right <= rect.left + 8)
                ) return true
            } catch (_: Throwable) {
            } finally {
                try { child.recycle() } catch (_: Throwable) {}
            }
        }
        return false
    }

    private fun swipe(
        up: Boolean = true,
        horizontal: Boolean = false,
        toRight: Boolean = true,
        startYRatio: Float? = null,
        endYRatio: Float? = null,
    ): Boolean {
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
            val fromY = startYRatio?.let { h * it } ?: if (up) h * 0.75f else h * 0.25f
            val toY = endYRatio?.let { h * it } ?: if (up) h * 0.25f else h * 0.75f
            path.moveTo(w * 0.5f, fromY)
            path.lineTo(w * 0.5f, toY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 250)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        // 记下时间，之后 1.2 秒内的滚动事件会被认作「自己造成的」而忽略
        lastSelfGestureAt = SystemClock.uptimeMillis()
        return service.dispatchGesture(gesture, null, null)
    }
}
