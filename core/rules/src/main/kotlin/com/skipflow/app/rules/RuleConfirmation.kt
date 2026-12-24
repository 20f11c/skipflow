package com.skipflow.app.rules

/**
 * 规则确认计时器：纯状态，不依赖 Android，时间由调用方注入（便于单测）。
 *
 * 一条规则在条件首次成立时开始计时；之后每次扫描只要条件仍然成立，
 * 就继续累计而不是重新计时。满足 confirmMs 时返回 0 并清除本轮计时。
 */
class RuleConfirmationTracker(
    /**
     * 判据在确认期间短暂缺席的容忍窗口。
     *
     * 无障碍树在动画/广告播放下会出现单帧漏读，若一次求值未命中就立刻清零，
     * 400ms 确认会被反复打断，表现为日志一直“判据命中但等确认”。
     * 0 = 旧语义（任何一次未命中立即清零）。
     */
    private val missGraceMs: Long = 0L,
    private val clock: () -> Long,
) {
    private val since = HashMap<String, Long>()
    private val lastSeenAt = HashMap<String, Long>()

    /**
     * 记录本次命中并返回还需等待的时间（毫秒）。返回 0 表示确认已满足，
     * 本轮计时已被消费；下次命中会重新开始一个新的确认周期。
     */
    fun check(ruleId: String, confirmMs: Long): Long {
        if (confirmMs <= 0L) return 0L
        val now = clock()
        lastSeenAt[ruleId] = now
        val first = since.getOrPut(ruleId) { now }
        val remain = (confirmMs - (now - first)).coerceAtLeast(0L)
        if (remain == 0L) {
            since.remove(ruleId)
            lastSeenAt.remove(ruleId)
        }
        return remain
    }

    /** 条件已不成立（或规则被跳过/冷却）：清除该规则计时。 */
    fun clear(ruleId: String) {
        since.remove(ruleId)
        lastSeenAt.remove(ruleId)
    }

    /**
     * 本轮实际求值过、但没有命中的规则才清除计时；
     * 因高优先级规则提前返回而未求值的规则保持原计时，避免“条件消失”误判。
     */
    fun clearEvaluatedMisses(evaluated: Set<String>, matched: Set<String>) {
        if (since.isEmpty()) return
        val now = clock()
        val stale = since.keys.filter { ruleId ->
            if (ruleId !in evaluated || ruleId in matched) return@filter false
            if (missGraceMs <= 0L) return@filter true
            val lastSeen = lastSeenAt[ruleId]
            lastSeen == null || now - lastSeen > missGraceMs
        }
        stale.forEach {
            since.remove(it)
            lastSeenAt.remove(it)
        }
    }

    /**
     * 规则仍在确认计时中、但本轮判据暂时缺席时，距离 missGrace 到期还剩多久。
     *
     * 只要返回值 > 0，调用方就应在宽限期内安排一次补扫：不能因为某次漏读
     * 把 `pendingConfirmWait` 置 0 —— 那样下一次扫描只能等无障碍事件，
     * 间隔很容易超过宽限期，计时会被清掉，之后又从 0ms 重新确认。
     */
    fun graceRemainMs(ruleId: String): Long {
        if (missGraceMs <= 0L) return 0L
        if (!since.containsKey(ruleId)) return 0L
        val lastSeen = lastSeenAt[ruleId] ?: return 0L
        return (lastSeen + missGraceMs - clock()).coerceAtLeast(0L)
    }

    fun clearAll() {
        since.clear()
        lastSeenAt.clear()
    }

    /** 仅用于诊断/测试：某条规则是否正在等待确认。 */
    fun isPending(ruleId: String): Boolean = since.containsKey(ruleId)
}

/**
 * 规则的 per-rule 动作冷却。规则包里的 cooldownMs 此前只是解析保留字段，
 * 这里按规则建立最小动作间隔，避免同一条规则在广告浮层仍停留时
 * 每隔一个扫描周期重新进入 confirm 等待并重复动作。
 */
class RuleCooldownTracker(private val clock: () -> Long) {
    private val lastActionAt = HashMap<String, Long>()

    fun isReady(key: String, cooldownMs: Long): Boolean {
        if (cooldownMs <= 0L) return true
        val last = lastActionAt[key] ?: return true
        return clock() - last >= cooldownMs
    }

    fun markAction(key: String) {
        lastActionAt[key] = clock()
    }

    fun clearAll() = lastActionAt.clear()
}
