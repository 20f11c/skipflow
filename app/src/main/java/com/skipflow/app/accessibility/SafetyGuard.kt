package com.skipflow.app.accessibility

/**
 * 自动化安全护栏与节流状态。
 *
 * 从 DramaDetector 里抽出的「什么时候可以动作」的全部规则：
 * 倒计时保护、动作冷却、广告连续上滑预算、稀疏树持久确认、
 * 用户手动回滑暂停、自己手势产生的滚动过滤。
 *
 * 只做时间与计数的判断，不读节点、不做动作，因此可以被单独审阅和测试。
 * 所有阈值与旧实现逐字一致，语义不变。
 */
class SafetyGuard {

    /** 下一次允许动作的时间点（uptimeMillis）。 */
    var nextAllowedAt = 0L
        private set

    private var lastActionAt = 0L
    private var lastCooldownNoticeAt = 0L

    // ---- 倒计时保护 ----
    private var countdownDeadlineAt = 0L
    private var lastParsedSeconds = -1

    // ---- 广告连续上滑链 ----
    private var adSwipeStreak = 0
    private var lastAdSwipeAt = 0L
    private var adSwipeChainStartedAt = 0L

    // ---- 稀疏树确认 ----
    private var sparseAdSinceAt = 0L

    // ---- 用户手势 ----
    private var lastSelfGestureAt = 0L
    private var userScrollPausedUntil = 0L

    /** 新窗口出现：清空倒计时、上滑链、稀疏树确认（与旧实现一致）。 */
    fun onWindowChanged() {
        countdownDeadlineAt = 0L
        lastParsedSeconds = -1
        resetAdSwipeChain()
        sparseAdSinceAt = 0L
    }

    /** 记下我们自己刚发过手势，之后的滚动事件要忽略。 */
    fun markSelfGesture(now: Long) {
        lastSelfGestureAt = now
    }

    /** 这次滚动是不是我们自己造成的（手势后 1.2 秒内）。 */
    fun isSelfGesture(now: Long): Boolean = now - lastSelfGestureAt < SELF_GESTURE_GRACE_MS

    /** 用户手动往回滑：暂停自动操作一段时间。 */
    fun onUserScrollBack(now: Long) {
        userScrollPausedUntil = now + USER_SCROLL_PAUSE_MS
        resetAdSwipeChain()
        sparseAdSinceAt = 0L
    }

    fun isUserScrollPaused(now: Long): Boolean = now < userScrollPausedUntil

    /** 用户暂停到期后多久该主动补扫一次（不干等看门狗）。 */
    fun userScrollResumeDelayMs(): Long = USER_SCROLL_PAUSE_MS + 80L

    fun resetAdSwipeChain() {
        adSwipeStreak = 0
        adSwipeChainStartedAt = 0L
    }

    /**
     * 倒计时窗口内不滑动。
     *
     * 解析页面上的剩余秒数，更新截止时间，返回当前是否仍欠在窗口里。
     * 逻辑与原 DramaDetector.withinCountdownWindow 完全一致。
     */
    fun withinCountdownWindow(pageText: String, now: Long): Boolean {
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

    /** 倒计时还剩多久（毫秒）。 */
    fun countdownRemainMs(now: Long): Long =
        (countdownDeadlineAt - now).coerceAtLeast(0L)

    /** 倒计时挡住动作时，清空冷却让到点后立即补扫。 */
    fun clearCooldown() {
        nextAllowedAt = 0L
    }

    /**
     * 当前是否允许执行动作。
     *
     * 普通动作看冷却窗口；广告连续上滑在预算（次数 / 总时长）内按链式间隔放行。
     */
    fun canAct(now: Long, isAdSwipe: Boolean): Boolean {
        if (isAdSwipe && now - lastAdSwipeAt > AD_SWIPE_STREAK_RESET_MS) {
            resetAdSwipeChain()
        }
        val chainElapsed = if (adSwipeChainStartedAt == 0L) 0L else now - adSwipeChainStartedAt
        val sinceLastAdSwipe = now - lastAdSwipeAt
        val chainGap = if (adSwipeStreak < AD_SWIPE_FAST_ATTEMPTS) {
            AD_SWIPE_MIN_RETRY_GAP_MS
        } else {
            AD_SWIPE_WATCHDOG_GAP_MS
        }
        val adSwipeRetry = isAdSwipe &&
            adSwipeStreak in 1 until AD_SWIPE_MAX_ATTEMPTS &&
            chainElapsed <= AD_SWIPE_TOTAL_BUDGET_MS &&
            sinceLastAdSwipe >= chainGap
        return now >= nextAllowedAt || adSwipeRetry
    }

    /**
     * 冷却中的提示节流：距离上次提示是否已过 500ms。
     * 返回 true 表示调用方可以记一条「冷却结束补扫」。
     */
    fun shouldLogCooldownNotice(now: Long): Boolean {
        if (now - lastCooldownNoticeAt < 500L) return false
        lastCooldownNoticeAt = now
        return true
    }

    fun cooldownRemainMs(now: Long): Long = (nextAllowedAt - now).coerceAtLeast(50L)

    /**
     * 开始一次动作：按动作原因设置冷却（穿山甲 6 秒，其余 800ms）。
     * 返回是否属于穿山甲冷却。
     */
    fun onActionStarted(now: Long, reason: String) {
        val pangle = reason.contains("穿山甲")
        nextAllowedAt = now + if (pangle) PANGLE_AD_COOLDOWN_MS else MIN_ACTION_INTERVAL_MS
        lastActionAt = now
    }

    /**
     * 广告上滑成功后累计链式次数；仍在预算内返回下一次补扫的间隔（毫秒），
     * 否则返回 null 不再自动补扫。
     */
    fun onAdSwipePerformed(now: Long): Long? {
        if (adSwipeChainStartedAt == 0L) adSwipeChainStartedAt = now
        adSwipeStreak += 1
        lastAdSwipeAt = now
        val chainElapsedNow = now - adSwipeChainStartedAt
        val inBudget = adSwipeStreak < AD_SWIPE_MAX_ATTEMPTS &&
            chainElapsedNow <= AD_SWIPE_TOTAL_BUDGET_MS
        if (!inBudget) return null
        return if (adSwipeStreak < AD_SWIPE_FAST_ATTEMPTS) {
            AD_SWIPE_MIN_RETRY_GAP_MS
        } else {
            AD_SWIPE_WATCHDOG_GAP_MS
        }
    }

    /**
     * 稀疏树广告需要持续确认 [SPARSE_AD_CONFIRM_MS]。
     *
     * @return null 表示已经确认够久、可以动作；否则返回还需等待的毫秒数。
     * 规则原因不是稀疏树时顺手复位计时。
     */
    fun sparseConfirmRemainMs(now: Long, reason: String?): Long? {
        if (reason != DramaRules.REASON_SPARSE_AD) {
            sparseAdSinceAt = 0L
            return null
        }
        if (sparseAdSinceAt == 0L) sparseAdSinceAt = now
        val held = now - sparseAdSinceAt
        if (held < SPARSE_AD_CONFIRM_MS) {
            return (SPARSE_AD_CONFIRM_MS - held).coerceAtLeast(50L)
        }
        return null
    }

    /** 稀疏树动作已执行，清空确认计时。 */
    fun onSparsePerformed() {
        sparseAdSinceAt = 0L
    }

    companion object {
        /** 两次动作之间的最小间隔。 */
        const val MIN_ACTION_INTERVAL_MS = 800L
        /** 穿山甲广告冷却时间。 */
        const val PANGLE_AD_COOLDOWN_MS = 6_000L

        // ---- 广告连续上滑 ----
        const val AD_SWIPE_MIN_RETRY_GAP_MS = 700L
        const val AD_SWIPE_FAST_ATTEMPTS = 7
        const val AD_SWIPE_WATCHDOG_GAP_MS = 1_500L
        const val AD_SWIPE_TOTAL_BUDGET_MS = 40_000L
        const val AD_SWIPE_MAX_ATTEMPTS = 30
        const val AD_SWIPE_STREAK_RESET_MS = 10_000L

        /** 稀疏树广告确认时长。 */
        const val SPARSE_AD_CONFIRM_MS = 800L

        /** 我们自己发手势后多久内的滚动事件算「自己造成的」。 */
        const val SELF_GESTURE_GRACE_MS = 1_200L

        /** 用户手动滑动后暂停自动操作多久。 */
        const val USER_SCROLL_PAUSE_MS = 1_200L
    }
}
