package com.skipflow.app.rules

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.skipflow.app.accessibility.DramaRules

/**
 * 规则引擎的安全护栏与限流（从 [RuleEngine] 分离）。
 *
 * 负责匹配前/匹配后的所有「该不该动」判断：
 * 0) 规则开关（实时读取，不进编译缓存）
 * 1) 列表页不动作（skipGuardrails 可跳过）
 * 2) 正剧保护：有播放控件时不动作（immediate 的片尾可越过，skipGuardrails 可跳过）
 * 3) 倒计时窗口内不滑动
 * 4) 横屏不做滑动
 * 5) confirmMs 持久确认（稀疏树除外），未满足时记录重扫等待时间
 * 6) 同订阅冷却（600ms）与每分钟次数上限（30）
 *
 * 这些阈值与语义与旧 RuleEngine.match 逐行一致；规则包改不动它们。
 */
internal object RuleSafety {

    private const val TAG = "SDRuleEngine"

    /** 同一订阅两次动作之间的最小间隔。 */
    private const val MIN_GAP_MS = 600L

    /** 同一订阅每分钟最多动作次数，超出自动停到下一分钟。 */
    private const val MAX_PER_MINUTE = 30

    private val lastActionAt = HashMap<String, Long>()
    private val windowStart = HashMap<String, Long>()
    private val windowCount = HashMap<String, Int>()
    private var lastThrottleLogAt = 0L

    /** ruleId → (文案指纹, 首次见到的时间)，用于 confirmMs 持久确认。 */
    private val confirmSince = HashMap<String, Pair<Long, Long>>()

    /** 上一轮匹配里，离「确认满足」还差多久（毫秒）；0 表示没有等待中的规则。 */
    @Volatile
    private var pendingConfirmWait = 0L

    /** 规则首次命中的时刻（uptimeMillis），用于算响应耗时。 */
    @Volatile
    private var firstHitAt = 0L

    /** 匹配结果：放行 / 跳过这条规则 / 整个匹配立即结束。 */
    sealed interface Guard {
        /** 放行，继续判定与动作。 */
        data object Pass : Guard
        /** 这条规则不适用，继续看下一条。 */
        data object Skip : Guard
        /** 命中但还在等待条件（确认/限流），整次匹配返回 null。 */
        data object Abort : Guard
    }

    /**
     * 护栏 0–4：只看页面状态与规则声明，不判定具体判据。
     *
     * @param countdown 页面倒计时秒数（null 表示没有倒计时）
     */
    fun preCheck(
        ctx: Context,
        subId: String,
        spec: RuleSpec,
        listing: Boolean,
        hasControls: Boolean,
        countdown: Int?,
        landscape: Boolean,
    ): Guard {
        // 开关 0：实时判断规则开关（不能放编译缓存，否则切换要等一分钟才生效）
        if (spec.switch.isNotEmpty()) {
            val key = RuleSwitchStore.keyOf(subId, spec.switch)
            val defaultOn = RuleCompiler.switchDefaults[key] ?: true
            if (!RuleSwitchStore.isOn(ctx, key, defaultOn)) return Guard.Skip
        }
        // 护栏 1：列表页（首页/详情/剧场）不触发任何动作
        if (listing && !spec.skipGuardrails) return Guard.Skip
        // 护栏 2：正剧保护。只有 immediate 的规则（片尾）能越过它
        if (hasControls && !spec.immediate && !spec.skipGuardrails) return Guard.Skip
        // 护栏 3：倒计时窗口内不滑动（点击「跳过」仍然允许）
        if (countdown != null && spec.action.startsWith("swipe")) return Guard.Skip
        // 护栏 4：横屏只允许点击跳过按钮，不做任何滑动
        if (landscape && spec.action.startsWith("swipe")) return Guard.Skip
        return Guard.Pass
    }

    /** 护栏 5 与 6：判据命中之后、真正动手之前。 */
    fun postCheck(
        subId: String,
        spec: RuleSpec,
        pageText: String,
        now: Long = SystemClock.uptimeMillis(),
        elapsedNow: Long = SystemClock.elapsedRealtime(),
    ): Guard {
        // 记下第一次判据命中的时刻，供检测器算响应耗时
        if (firstHitAt == 0L) firstHitAt = now

        // 护栏 5：持久确认。同一段文案必须连续存在够 confirmMs 才算数。
        // 稀疏树除外：检测器那边已经有一份 800ms 确认，重复计时会变 1.6s。
        if (spec.confirmMs > 0 && spec.id != "sparse-fallback" &&
            !confirmHeld(spec.id, pageText, spec.confirmMs, elapsedNow)
        ) {
            val remain = confirmRemainMs(spec.id, spec.confirmMs, elapsedNow)
            if (remain > 0L && (pendingConfirmWait == 0L || remain < pendingConfirmWait)) {
                pendingConfirmWait = remain
            }
            return Guard.Abort
        }

        // 护栏 6：限流。只挡「真正要动手」的那一个，不挡扫描与判据。
        if (!takeToken(subId, elapsedNow)) {
            if (elapsedNow - lastThrottleLogAt >= 2_000L) {
                lastThrottleLogAt = elapsedNow
                Log.d(TAG, "订阅 $subId 触发限流，暂停 ${MIN_GAP_MS}ms")
            }
            return Guard.Abort
        }
        return Guard.Pass
    }

    /** 一轮匹配开始前清空等待提示。 */
    fun onMatchStarted() {
        pendingConfirmWait = 0L
    }

    /** 还有多久该重扫（0 = 不需要）。 */
    fun pendingConfirmWaitMs(): Long = pendingConfirmWait

    /** 取出并清空首次命中时刻；没有则返回 0。 */
    fun consumeFirstHitAt(): Long {
        val v = firstHitAt
        firstHitAt = 0L
        return v
    }

    /** 规则 id → 动作原因文案（与旧 RuleEngine.reasonOf 一致）。 */
    fun reasonOf(spec: RuleSpec): String = when (spec.id) {
        "end-card-continue" -> DramaRules.REASON_END_CARD
        "sparse-fallback" -> DramaRules.REASON_SPARSE_AD
        "live-ad-render-view" -> DramaRules.REASON_LIVE_AD
        "playable-ad-texture" -> DramaRules.REASON_TEXTURE_AD
        "ad-container" -> DramaRules.REASON_AD_CONTAINER
        "ad-badge" -> DramaRules.REASON_AD_BADGE
        else -> spec.id.ifBlank { "未知规则" }
    }

    // ------------------------------------------------------------ 限流

    private fun takeToken(subId: String, now: Long): Boolean {
        val last = lastActionAt[subId] ?: 0L
        if (now - last < MIN_GAP_MS) return false
        val start = windowStart[subId] ?: now
        if (now - start >= 60_000L) {
            windowStart[subId] = now
            windowCount[subId] = 0
        }
        val count = (windowCount[subId] ?: 0) + 1
        if (count > MAX_PER_MINUTE) return false
        windowCount[subId] = count
        lastActionAt[subId] = now
        return true
    }

    // ---------------------------------------------------------- 持久确认

    /** 距离该规则确认满足还差多少毫秒；没在计时中返回 [confirmMs]。 */
    private fun confirmRemainMs(ruleId: String, confirmMs: Long, now: Long): Long {
        val prev = confirmSince[ruleId] ?: return confirmMs
        val elapsed = now - prev.second
        return (confirmMs - elapsed).coerceAtLeast(0L)
    }

    /** 页面文案的指纹：hashCode 拼上长度，几乎不会碰撞，又不用存整串。 */
    private fun fingerprintOf(pageText: String): Long =
        (pageText.hashCode().toLong() shl 32) or (pageText.length.toLong() and 0xFFFFFFFFL)

    /**
     * 同一段文案连续保持够时长才算命中；文案一变就重新计时。
     *
     * 只要文案没变，就用「首帧到现在」的真实时长判断，一次扫描也能过。
     */
    private fun confirmHeld(ruleId: String, pageText: String, confirmMs: Long, now: Long): Boolean {
        val fp = fingerprintOf(pageText)
        val prev = confirmSince[ruleId]
        if (prev == null || prev.first != fp) {
            confirmSince[ruleId] = fp to now
            return confirmMs <= 0L
        }
        if (now - prev.second >= confirmMs) {
            confirmSince.remove(ruleId)
            return true
        }
        return false
    }
}
