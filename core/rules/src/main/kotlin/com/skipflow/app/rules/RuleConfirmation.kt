package com.skipflow.app.rules

/**
 * 规则确认计时器：纯状态，不依赖 Android，时间由调用方注入（便于单测）。
 *
 * 一条规则在条件首次成立时开始计时；之后每次扫描只要条件仍然成立，
 * 就继续累计而不是重新计时。满足 confirmMs 时返回 0 并清除本轮计时。
 */
class RuleConfirmationTracker(private val clock: () -> Long) {
    private val since = HashMap<String, Long>()

    /**
     * 记录本次命中并返回还需等待的时间（毫秒）。返回 0 表示确认已满足，
     * 本轮计时已被消费；下次命中会重新开始一个新的确认周期。
     */
    fun check(ruleId: String, confirmMs: Long): Long {
        if (confirmMs <= 0L) return 0L
        val now = clock()
        val first = since.getOrPut(ruleId) { now }
        val remain = (confirmMs - (now - first)).coerceAtLeast(0L)
        if (remain == 0L) since.remove(ruleId)
        return remain
    }

    /** 条件已不成立（或规则被跳过/冷却）：清除该规则计时。 */
    fun clear(ruleId: String) {
        since.remove(ruleId)
    }

    /**
     * 本轮实际求值过、但没有命中的规则才清除计时；
     * 因高优先级规则提前返回而未求值的规则保持原计时，避免“条件消失”误判。
     */
    fun clearEvaluatedMisses(evaluated: Set<String>, matched: Set<String>) {
        if (since.isEmpty()) return
        val stale = since.keys.filter { it in evaluated && it !in matched }
        stale.forEach { since.remove(it) }
    }

    fun clearAll() = since.clear()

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
