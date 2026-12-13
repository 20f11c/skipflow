// 检测策略与阈值参考 ad-auto（https://github.com/clarithromycine/ad-auto），
// 本项目为独立重写实现；移植清单与许可说明见仓库根目录 NOTICE.md。
package com.xukan.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.xukan.app.rules.RuleEngine
import com.xukan.app.rules.StatsStore
import com.xukan.app.AppSettings
import com.xukan.app.BuildConfig
import com.xukan.app.DevLog
import java.util.concurrent.Executors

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
        
        private val NON_TARGET_PACKAGES = setOf(
            "com.xukan.app",
            "com.xukan.app.debug",   // 调试版自己
            "com.android.systemui",
            "miui.systemui.plugin",
        )
        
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
        
        /** 广告连续上滑相关常量 */
        private const val AD_SWIPE_MIN_RETRY_GAP_MS = 700L
        private const val AD_SWIPE_FAST_ATTEMPTS = 7
        private const val AD_SWIPE_WATCHDOG_GAP_MS = 1_500L
        private const val AD_SWIPE_TOTAL_BUDGET_MS = 40_000L
        private const val AD_SWIPE_MAX_ATTEMPTS = 30
        private const val AD_SWIPE_STREAK_RESET_MS = 10_000L
        
        /** 稀疏树广告确认时长 */
        private const val SPARSE_AD_CONFIRM_MS = 800L
        
        /** 横屏橙色按钮检测相关 */
        private const val ORANGE_SAMPLE_STEP = 4
        private const val ORANGE_FILL_MIN = 0.80f
        private const val ORANGE_MIN_WIDTH_FRAC = 0.25f
        private const val ORANGE_MIN_HEIGHT_PX = 20
        private const val ORANGE_MAX_HEIGHT_FRAC = 0.30f
        private const val ORANGE_MIN_ASPECT = 2.5f
        private const val ORANGE_MIN_CENTER_Y_FRAC = 0.30f
        private const val ORANGE_CTA_FILL_MIN = 0.75f
        private const val ORANGE_CTA_MIN_WIDTH_FRAC = 0.05f
        private const val ORANGE_CTA_MAX_WIDTH_FRAC = 0.20f
        private const val ORANGE_CTA_MIN_HEIGHT_FRAC = 0.03f
        private const val ORANGE_CTA_MAX_HEIGHT_FRAC = 0.15f
        private const val ORANGE_CTA_MIN_CENTER_X_FRAC = 0.75f
        private const val ORANGE_CTA_MIN_CENTER_Y_FRAC = 0.80f
        private const val ORANGE_MIN_CELLS = 4
        private const val ORANGE_RECT_SPAN_FRAC = 0.80f
        private const val ORANGE_RECT_ROW_COVER_MIN = 0.90f
        private const val ORANGE_RECT_COL_COVER_MIN = 0.88f
        private const val ORANGE_PROBE_INTERVAL_MS = 1_200L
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

        /**
         * 评论面板的配套互动词（辅助判据）。
         *
         * 主判据是「树里有可编辑输入框」，这里只用于日志与二次确认：
         * 提示文案会随 App 版本变，不该当作硬条件。
         */
        private val COMMENT_SIDE_MARKERS = listOf(
            "全部评论",
            "条评论",
            "展开更多",
            "大家都在搜",
            "回复",
            "作者赞过",
        )
        
        @Volatile
        var isDragging = false
    }

    private val handler = Handler(Looper.getMainLooper())
    
    // 倒计时状态
    private var countdownDeadlineAt = 0L
    private var lastParsedSeconds = -1
    
    // 动作节流
    private var nextAllowedAt = 0L
    private var lastActionAt = 0L
    
    // 广告上滑链
    private var adSwipeStreak = 0
    private var lastAdSwipeAt = 0L
    private var adSwipeChainStartedAt = 0L
    private var lastCooldownNoticeAt = 0L
    private var lastReportLogAt = 0L
    private var lastConfirmLogAt = 0L
    
    // 稀疏树确认
    private var sparseAdSinceAt = 0L

    /** 上次我们自己 dispatchGesture 的时间点，用来过滤「自己造成的滚动」。 */
    private var lastSelfGestureAt = 0L

    /** 用户手动滑动后，自动操作暂停到这个时间点。 */
    private var userScrollPausedUntil = 0L
    
    // 截图探测
    private val probeExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var orangeSeq = 0L
    @Volatile private var orangeIsButton = false
    @Volatile private var orangeInfo = ""
    @Volatile private var orangeAt = 0L
    @Volatile private var orangeProbeInFlight = false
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
        if (isEnabled() && !isDragging && !isUserScrollPaused()) {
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
            orangeAt = 0L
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
        Log.d(TAG, "用户往回滑(Δ=$deltaY)，暂停自动操作 ${USER_SCROLL_PAUSE_MS}ms")

        // 暂停到期后主动扫一次，不干等看门狗（否则最长再等 3 秒）
        handler.removeCallbacks(resumeRunnable)
        handler.postDelayed(resumeRunnable, USER_SCROLL_PAUSE_MS + 80L)
    }

    /**
     * 是不是抖音的商品详情页 / 店铺页。
     *
     * 为什么需要：这两类页面上「直播中」（直播间入口）和「已售5万+」（销量）
     * 都是正常 UI，但规则把它们当作信息流带货卡的特征，导致用户逛商品时被划走。
     *
     * 判据取自实测：5 个商品/店铺页 **100% 同时含「回到首页」与「购物车」**，
     * 而信息流页面里这两个词从不出现（信息流底部是首页/朋友/拍摄/消息/我）。
     * 用两个词联合判断，避免单个词在别处误伤。
     */
    private fun isProductOrStorePage(pageText: String, fgPkg: String): Boolean {
        if (fgPkg != "com.ss.android.ugc.aweme") return false

        // 商品详情页 / 直播间的商品卡：底部有「回到首页」和「购物车」两个常驻按钮。
        // 实测 5 个商品页 100% 命中，信息流里从不出现。
        if (pageText.contains("回到首页") && pageText.contains("购物车")) return true

        // 店铺主页：结构完全不同（没有回到首页/购物车），靠店铺骨架识别。
        // 实测 5 个店铺页里「件热卖商品」和「粉丝」都是 5/5 出现，
        // 信息流里都不出现；再叠加「入会」进一步确认是店铺而不是别的页面。
        val storeSkeleton = pageText.contains("件热卖商品") &&
            pageText.contains("粉丝") &&
            (pageText.contains("入会") || pageText.contains("尊享会员"))
        if (storeSkeleton) return true

        return false
    }

    /**
     * 评论区 / 半屏弹层是否打开。
     *
     * 为什么需要它：评论区是覆盖在视频上的浮层，底下视频的节点仍然留在树里。
     * 我们把所有窗口的文案拼成一个 pageText 做规则匹配，于是「广告」「购买同款」
     * 「直播中」这些判据在评论区打开时照样命中 —— 用户在看评论，
     * 引擎却把视频滑走了。之前淘汰「点击进入直播间」那条规则时也撞见过同一现象：
     * 开评论面板的普通视频会让它误命中。
     *
     * **主判据用结构而不是文案**：评论面板必然带一个可编辑的输入框
     * （isEditable == true），正常视频页没有。这比猜「说点什么」这类提示文案可靠，
     * 因为提示语会随版本改，而输入框节点是控件的本质属性。
     * 文案只作为辅助的第二重确认，两者都不命中才认为面板没开。
     */
    private fun isOverlayPanelOpen(
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        fgPkg: String,
    ): Boolean {
        // 只对信息流类 App 生效；红果有自己的一套护栏（正剧保护已覆盖）
        if (fgPkg != "com.ss.android.ugc.aweme") return false

        // 硬判据：树里存在可编辑输入框 = 评论/搜索类面板已经展开
        val hasEditBox = nodes.any {
            runCatching { it.isEditable }.getOrDefault(false)
        }
        if (!hasEditBox) return false

        // 记一行日志便于排查（只有真的开了面板才会走到这里）
        if (BuildConfig.DEBUG) {
            val sideHit = COMMENT_SIDE_MARKERS.any { pageText.contains(it) }
            Log.d(TAG, "评论区/弹层已展开（输入框=是，互动词=$sideHit），不介入")
        }
        return true
    }

    /** 当前是否处在「用户刚滑过」的暂停窗口里。 */
    private fun isUserScrollPaused(): Boolean =
        SystemClock.uptimeMillis() < userScrollPausedUntil

    private fun resetAdSwipeChain() {
        adSwipeStreak = 0
        adSwipeChainStartedAt = 0L
    }

    private fun detectAndAct(onResult: (String) -> Unit = {}, isWindowStateChange: Boolean = false) {
        if (isDragging) return
        // 用户刚手动滑过：这期间既不判定也不动作。
        // 只跳过动作是不够的 —— 判定还会累计 confirmMs、改 adSwipeStreak，
        // 等暂停结束可能立刻触发一次"补动作"，仍然是在跟用户抢。
        if (isUserScrollPaused()) {
            report("用户正在手动操作，暂不介入", onResult)
            return
        }
        lastDetectAt = SystemClock.uptimeMillis()
        
        val fgPkg = foregroundPackage() ?: run {
            report("无障碍服务尚未就绪", onResult)
            return
        }
        A11yState.foregroundPackage = fgPkg

        if (fgPkg in NON_TARGET_PACKAGES) {
            report("当前界面无需检测", onResult)
            return
        }

        // 适配哪些应用由已加载的规则包决定，不再硬编码红果。
        // 以前这里写死 DramaRules.supportedPackagesList()（只有 com.phoenix.read），
        // 抖音等新包在扫描开始前就被拦下，规则引擎根本没机会执行。
        if (!isPackageSupported(fgPkg)) {
            report("当前 App ($fgPkg) 不在检测范围内", onResult)
            return
        }

        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectFromAllWindows(nodes, fgPkg)
        A11yState.lastNodeCount = nodes.size
        if (nodes.isEmpty()) {
            report("未获取到窗口节点", onResult)
            return
        }

        val pageText = DramaRules.pageTextOf(nodes)
        A11yState.lastText = pageText.take(400)
        val frame = screenFrame()
        val frameW = frame?.width() ?: 0
        val frameH = frame?.height() ?: 0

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
        
        // 护栏 0：评论区 / 弹层打开时不介入。
        // 评论区是浮层，底下视频的节点仍然在树里 —— 我们把所有窗口的文案拼成
        // 一个 pageText，于是「广告 / 购买同款 / 直播中」这些判据照样命中，
        // 结果用户正在看评论，引擎却在替他把视频滑走。
        // 必须放在规则匹配之前：放后面的话 confirmMs 还在累计、补滑链还在推进。
        if (isOverlayPanelOpen(nodes, pageText, fgPkg)) {
            report("评论区/弹层已打开，暂不介入", onResult)
            recycleAll(nodes)
            return
        }

        // 护栏 0.5：抖音的商品详情页 / 店铺页不介入。
        // 这两类页面里「直播中」「已售5万+」是正常 UI（直播间入口、销量），
        // 但规则把它们当成信息流带货卡的特征，于是用户在逛商品/店铺时被划走。
        // 实测 5 个商品页 100% 含「回到首页」+「购物车」，而信息流里从不出现这两个词。
        if (isProductOrStorePage(pageText, fgPkg)) {
            report("商品/店铺页，不介入", onResult)
            recycleAll(nodes)
            return
        }

        // 订阅规则优先；规则包未命中或被护栏拦下时回退到内置规则
        var action = RuleEngine.match(service, nodes, pageText, frameW, frameH, fgPkg)
            ?: DramaRules.match(nodes, pageText, frameW, frameH, fgPkg)

        // 规则没命中，但可能是「确认时间还没等够」而不是「不是广告」。
        // 这时主动安排一次短延迟重扫，而不是干等下一个界面事件 ——
        // 内容事件被 350ms 节流挡掉、或页面静止不产生事件时，
        // 光靠事件碰运气会把响应拖到 1 秒以上。
        // 引擎会回报「还有规则在等确认」以及还要等多久。
        if (action == null) {
            val wait = RuleEngine.pendingConfirmWaitMs(fgPkg)
            if (wait > 0L) {
                // 这条是诊断关键：判据已命中、只是确认没等够，还要等多久。
                val nowMs = SystemClock.uptimeMillis()
                if (nowMs - lastConfirmLogAt >= REPORT_LOG_GAP_MS) {
                    lastConfirmLogAt = nowMs
                    DevLog.event("scan", "判据命中，等确认 ${wait}ms")
                }
                scheduleRetry(wait.coerceAtLeast(60L), "等待规则确认(${wait}ms)")
            } else if (BuildConfig.DEBUG) {
                DevLog.event("scan", "本帧未命中任何规则")
            }
        }
        
        // 横屏橙色按钮检测（仅广告跳过）
        val nowOrange = SystemClock.uptimeMillis()
        val landscapeAmbiguous = action == null &&
            isLandscapeAmbiguous(frameW, frameH, pageText, fgPkg)
            
        if (landscapeAmbiguous && nowOrange >= nextAllowedAt) {
            val fresh = orangeAt != 0L && nowOrange - orangeAt <= ORANGE_RATIO_FRESH_MS
            if (!fresh) {
                requestOrangeProbe()
                if (!orangeRetryPending) {
                    orangeRetryPending = true
                    scheduleRetry(ORANGE_RETRY_MS, "橙色按钮探测")
                }
                recycleAll(nodes)
                return
            }
            orangeRetryPending = false
            if (orangeIsButton && orangeSeq != lastCountedOrangeSeq) {
                lastCountedOrangeSeq = orangeSeq
                orangeHitCount++
            } else if (!orangeIsButton) {
                orangeHitCount = 0
            }
            if (orangeSeq != lastLoggedOrangeSeq) {
                lastLoggedOrangeSeq = orangeSeq
                Log.d(TAG, "横屏橙色检测: $orangeInfo 命中 $orangeHitCount/$ORANGE_HITS_REQUIRED")
            }
            if (orangeHitCount >= ORANGE_HITS_REQUIRED) {
                orangeHitCount = 0
                orangeAt = 0L
                action = DramaAction(DramaActionType.SWIPE_UP, null, DramaRules.REASON_ORANGE_AD, immediate = true)
            } else if (orangeIsButton) {
                requestOrangeProbe()
                orangeRetryPending = true
                scheduleRetry(ORANGE_RETRY_MS, "橙色按钮确认")
                recycleAll(nodes)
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
            requestOrangeProbe()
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
                recycleAll(nodes)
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
                recycleAll(nodes)
                return
            }
            
            // 冷却检查
            val isAdSwipe = action.type == DramaActionType.SWIPE_UP && !isEndCard
            val now = SystemClock.uptimeMillis()
            val sinceLastAdSwipe = now - lastAdSwipeAt
            if (isAdSwipe && sinceLastAdSwipe > AD_SWIPE_STREAK_RESET_MS) resetAdSwipeChain()
            val chainElapsed = if (adSwipeChainStartedAt == 0L) 0L else now - adSwipeChainStartedAt
            val chainGap = if (adSwipeStreak < AD_SWIPE_FAST_ATTEMPTS) {
                AD_SWIPE_MIN_RETRY_GAP_MS
            } else {
                AD_SWIPE_WATCHDOG_GAP_MS
            }
            val adSwipeRetry = isAdSwipe &&
                adSwipeStreak in 1 until AD_SWIPE_MAX_ATTEMPTS &&
                chainElapsed <= AD_SWIPE_TOTAL_BUDGET_MS &&
                sinceLastAdSwipe >= chainGap
                
            if (now < nextAllowedAt && !adSwipeRetry) {
                if (now - lastCooldownNoticeAt >= 500L) {
                    lastCooldownNoticeAt = now
                    val remain = (nextAllowedAt - now).coerceAtLeast(50L)
                    scheduleRetry(remain, "冷却结束补扫")
                }
                recycleAll(nodes)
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
            DevLog.event("a11y", "${action.reason}")
            A11yState.lastAction = action.reason
            A11yState.lastActionAt = now

            val ok = perform(action)
            if (action.reason == DramaRules.REASON_SPARSE_AD) sparseAdSinceAt = 0L
            if (ok) {
                runCatching { StatsStore.bump(service, fgPkg, statLabelOf(fgPkg)) }
            }

            Log.i(TAG, "执行${if (ok) "成功" else "失败"}: ${action.type} (${action.reason})")
            report(if (ok) "已执行: ${action.reason}" else "动作执行失败", onResult)
            
            // 广告上滑链补扫
            if (isAdSwipe) {
                if (adSwipeChainStartedAt == 0L) adSwipeChainStartedAt = now
                adSwipeStreak += 1
                lastAdSwipeAt = now
                val chainElapsedNow = now - adSwipeChainStartedAt
                val inBudget = adSwipeStreak < AD_SWIPE_MAX_ATTEMPTS &&
                    chainElapsedNow <= AD_SWIPE_TOTAL_BUDGET_MS
                if (inBudget) {
                    val gap = if (adSwipeStreak < AD_SWIPE_FAST_ATTEMPTS) {
                        AD_SWIPE_MIN_RETRY_GAP_MS
                    } else {
                        AD_SWIPE_WATCHDOG_GAP_MS
                    }
                    scheduleRetry(gap, "广告上滑补扫")
                }
            }
        } else {
            report("未检测到片尾或广告", onResult)
            maybeScheduleRetry(fgPkg, isWindowStateChange, pageText)
        }
        recycleAll(nodes)
    }

    /** 统一上报：同时写状态对象和回调，避免 UI 与日志不一致。 */
    private fun report(msg: String, onResult: (String) -> Unit) {
        // 落一条诊断日志：以前只有「动作执行」才写日志，
        // 「为什么没执行、卡在哪一步」完全没有记录，用户反馈慢时无从定位。
        // 这里节流成最多每 400ms 一条，避免高频扫描把日志刷爆。
        val now = SystemClock.uptimeMillis()
        if (now - lastReportLogAt >= REPORT_LOG_GAP_MS) {
            lastReportLogAt = now
            DevLog.event("scan", msg)
        }
        A11yState.status = msg
        onResult(msg)
    }

    private fun foregroundPackage(): String? {
        val windows = try { service.windows } catch (_: Throwable) { emptyList() }
        for (w in windows) {
            if (!w.isActive) continue
            val root = try { w.root } catch (_: Throwable) { null } ?: continue
            try {
                root.packageName?.toString()?.let { return it }
            } finally {
                recycleQuietly(root)
            }
        }
        return try {
            service.rootInActiveWindow?.packageName?.toString()
        } catch (_: Throwable) { null }
    }

    private fun screenFrame(): Rect? {
        val windows = try { service.windows } catch (_: Throwable) { emptyList() }
        for (w in windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION || !w.isActive) continue
            val root = w.root ?: continue
            try {
                val r = Rect()
                root.getBoundsInScreen(r)
                if (!r.isEmpty) return r
            } finally {
                @Suppress("DEPRECATION")
                try { root.recycle() } catch (_: Throwable) {}
            }
        }
        val dm = service.resources.displayMetrics
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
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
        return !DramaRules.hasPlaybackControls(pageText)
    }

    /** 统计卡片上显示的短名，不认识就退回包名末段。 */
    private fun statLabelOf(pkg: String): String = when (pkg) {
        DramaRules.HONGUO_PACKAGE -> "红果"
        else -> pkg.substringAfterLast('.').take(6)
    }

    private fun perform(action: DramaAction): Boolean {
        return when (action.type) {
            DramaActionType.CLICK -> {
                val node = action.node ?: return false
                try {
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (_: Throwable) { false }
            }
            DramaActionType.SWIPE_UP -> swipe(up = true)
            DramaActionType.SWIPE_DOWN -> swipe(up = false)
            DramaActionType.SWIPE_LEFT -> swipe(horizontal = true, toRight = false)
            DramaActionType.SWIPE_RIGHT -> swipe(horizontal = true, toRight = true)
            DramaActionType.BACK -> {
                lastSelfGestureAt = SystemClock.uptimeMillis()
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
        }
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
        lastSelfGestureAt = SystemClock.uptimeMillis()
        return service.dispatchGesture(gesture, null, null)
    }

    private fun requestOrangeProbe() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = SystemClock.uptimeMillis()
        if (orangeProbeInFlight || now - lastOrangeProbeAt < ORANGE_PROBE_INTERVAL_MS) return
        orangeProbeInFlight = true
        lastOrangeProbeAt = now
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                probeExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        var isButton = false
                        var info = "截图解析失败"
                        try {
                            val hw = result.hardwareBuffer
                            val bmp = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                            if (bmp != null) {
                                val r = computeOrangeBar(bmp)
                                isButton = r.first
                                info = r.second
                            }
                            try { hw.close() } catch (_: Throwable) {}
                        } catch (t: Throwable) {
                            Log.w(TAG, "橙色探测解析失败: $t")
                        } finally {
                            onOrangeResult(isButton, info)
                        }
                    }
                    override fun onFailure(errorCode: Int) {
                        onOrangeResult(false, "截图失败 code=$errorCode")
                    }
                },
            )
        } catch (t: Throwable) {
            onOrangeResult(false, "调用截图异常")
        }
    }

    private fun onOrangeResult(isButton: Boolean, info: String) {
        orangeIsButton = isButton
        orangeInfo = info
        orangeSeq++
        orangeAt = SystemClock.uptimeMillis()
        orangeProbeInFlight = false
    }

    private fun computeOrangeBar(src: Bitmap): Pair<Boolean, String> {
        val sw = try {
            val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
            Canvas(out).drawBitmap(src, 0f, 0f, null)
            out
        } catch (t: Throwable) {
            try { src.copy(Bitmap.Config.ARGB_8888, false) } catch (_: Throwable) { null }
        } ?: return false to "copy bitmap 失败"
        
        try {
            val w = sw.width
            val h = sw.height
            if (w <= 0 || h <= 0) return false to "截图尺寸异常"
            
            val step = ORANGE_SAMPLE_STEP
            val gw = (w + step - 1) / step
            val gh = (h + step - 1) / step
            val totalCells = gw * gh
            val grid = IntArray(totalCells)
            val row = IntArray(w)
            val accR = IntArray(gw)
            val accG = IntArray(gw)
            val accB = IntArray(gw)
            val accN = IntArray(gw)
            var orangeCells = 0
            var gy = 0
            
            for (y in 0 until h) {
                sw.getPixels(row, 0, w, 0, y, w, 1)
                for (gx in 0 until gw) {
                    val xs = gx * step
                    val xe = if (xs + step < w) xs + step else w
                    var sr = 0; var sg = 0; var sb = 0
                    for (x in xs until xe) {
                        val c = row[x]
                        sr += (c shr 16) and 0xFF
                        sg += (c shr 8) and 0xFF
                        sb += c and 0xFF
                    }
                    accR[gx] += sr; accG[gx] += sg; accB[gx] += sb; accN[gx] += xe - xs
                }
                if ((y + 1) % step == 0 || y == h - 1) {
                    val base = gy * gw
                    for (gx in 0 until gw) {
                        val n = accN[gx]
                        if (n > 0) {
                            val r = accR[gx] / n; val g = accG[gx] / n; val b = accB[gx] / n
                            if (r >= 140 && g in 40..200 && b <= 110 && r - b >= 70 && r >= g && g >= b) {
                                grid[base + gx] = (r shl 16) or (g shl 8) or b
                                orangeCells++
                            }
                        }
                        accR[gx] = 0; accG[gx] = 0; accB[gx] = 0; accN[gx] = 0
                    }
                    gy++
                }
            }
            
            if (orangeCells == 0) return false to "无橙色像素"
            
            // 连通块分析（简化版）
            val visited = BooleanArray(totalCells)
            // 复用同一个栈，避免每个连通块都新建大数组
            val stack = IntArray(orangeCells.coerceAtLeast(1))
            var bestSize = 0
            var barHit = false
            var ctaHit = false

            for (start in 0 until totalCells) {
                if (grid[start] == 0 || visited[start]) continue
                var sp = 0
                stack[sp++] = start
                visited[start] = true
                var size = 0
                var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE
                var x1 = -1; var y1 = -1
                
                while (sp > 0) {
                    val idx = stack[--sp]
                    size++
                    val cx = idx % gw; val cy = idx / gw
                    if (cx < x0) x0 = cx; if (cx > x1) x1 = cx
                    if (cy < y0) y0 = cy; if (cy > y1) y1 = cy
                    for (d in intArrayOf(-1, 1, -gw, gw)) {
                        val n = idx + d
                        if (n in 0 until totalCells && grid[n] != 0 && !visited[n]) {
                            if (d == -1 && cx == 0) continue
                            if (d == 1 && cx == gw - 1) continue
                            visited[n] = true
                            stack[sp++] = n
                        }
                    }
                }
                
                if (size < ORANGE_MIN_CELLS) continue
                if (size > bestSize) bestSize = size
                
                val bw = (x1 - x0 + 1) * step
                val bh = (y1 - y0 + 1) * step
                val fill = size.toFloat() / ((x1 - x0 + 1) * (y1 - y0 + 1))
                val aspect = bw.toFloat() / bh.toFloat().coerceAtLeast(1f)
                val centerYFrac = ((y0 + y1) / 2f * step) / h
                val centerXFrac = ((x0 + x1) / 2f * step) / w
                
                val isBarShape = fill >= ORANGE_FILL_MIN &&
                    bw >= w * ORANGE_MIN_WIDTH_FRAC &&
                    bh >= ORANGE_MIN_HEIGHT_PX &&
                    bh <= h * ORANGE_MAX_HEIGHT_FRAC &&
                    aspect >= ORANGE_MIN_ASPECT &&
                    centerYFrac >= ORANGE_MIN_CENTER_Y_FRAC
                    
                val isCtaShape = fill >= ORANGE_CTA_FILL_MIN &&
                    bw >= w * ORANGE_CTA_MIN_WIDTH_FRAC &&
                    bw <= w * ORANGE_CTA_MAX_WIDTH_FRAC &&
                    bh >= h * ORANGE_CTA_MIN_HEIGHT_FRAC &&
                    bh <= h * ORANGE_CTA_MAX_HEIGHT_FRAC &&
                    centerXFrac >= ORANGE_CTA_MIN_CENTER_X_FRAC &&
                    centerYFrac >= ORANGE_CTA_MIN_CENTER_Y_FRAC
                
                if (isBarShape) barHit = true
                if (isCtaShape) ctaHit = true
            }
            
            val info = "橙色块 $bestSize 格"
            return (barHit || ctaHit) to info
        } finally {
            sw.recycle()
        }
    }

    private fun collectNodes(root: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            if (isDragging) return
            val node = stack.removeLast()
            val visible = try { node.isVisibleToUser } catch (_: Throwable) { false }
            if (!visible) {
                // 不可见子树整棵跳过，同时回收这一个句柄避免长时间运行后句柄泄漏
                recycleQuietly(node)
                continue
            }
            if (!node.text.isNullOrEmpty() ||
                !node.contentDescription.isNullOrEmpty() ||
                !node.viewIdResourceName.isNullOrEmpty() ||
                node.className?.toString()?.contains(DramaRules.AD_RENDER_VIEW_CLASS) == true
            ) {
                out.add(node)
            }
            for (i in 0 until node.childCount) {
                stack.add(node.getChild(i) ?: continue)
            }
        }
    }

    private fun collectFromAllWindows(out: MutableList<AccessibilityNodeInfo>, fgPkg: String) {
        val windows = try { service.windows } catch (_: Throwable) { emptyList() }
        for (win in windows) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                win.type != AccessibilityWindowInfo.TYPE_SYSTEM
            ) continue
            val root = try { win.root } catch (_: Throwable) { null } ?: continue
            try {
                val pkg = root.packageName?.toString()
                if (pkg in NON_TARGET_PACKAGES) continue
                if (!win.isActive && pkg != fgPkg) continue
                collectNodes(root, out)
            } finally {
                // 根节点本身通常没有文案，不会进入 out，需要单独回收
                if (out.none { it === root }) recycleQuietly(root)
            }
        }
        if (out.isEmpty()) {
            val root = try { service.rootInActiveWindow } catch (_: Throwable) { null }
            if (root != null) {
                try {
                    collectNodes(root, out)
                } finally {
                    if (out.none { it === root }) recycleQuietly(root)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun recycleQuietly(node: AccessibilityNodeInfo?) {
        if (node == null) return
        try { node.recycle() } catch (_: Throwable) {}
    }

    @Suppress("DEPRECATION")
    private fun recycleAll(nodes: List<AccessibilityNodeInfo>) {
        for (n in nodes) recycleQuietly(n)
    }
}
