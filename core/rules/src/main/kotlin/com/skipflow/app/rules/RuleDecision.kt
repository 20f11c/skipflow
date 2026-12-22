package com.skipflow.app.rules

/**
 * 结构化匹配决策（Kimi优化方案 §4.3）。
 *
 * 用显式类型取代 `null + last*` 全局变量组合语义：调用方拿到一个 Decision 就能
 * 判断「是否允许内置兜底」「是否需要调度重扫」「下次何时重扫」，不再依赖下一次
 * 读取 RuleEngine 的全局诊断字段。
 *
 * 本文件只定义纯模型与策略，**不改变任何运行时行为**；RuleEngine 后续批次接入。
 */

/** 决策大类。 */
enum class DecisionKind {
    /** 找到可进入 ActionGate 的候选动作；不允许内置兜底。 */
    ACTION,
    /** 当前快照没有任何条件命中；允许内置兜底，由事件/看门狗驱动下一次。 */
    NO_MATCH,
    /** 被开关、授权、护栏或兼容性明确拒绝；默认不兜底、不重扫。 */
    REJECTED,
    /** 条件命中但确认/冷却/限流暂未放行；不兜底，携带剩余等待时间用于重扫。 */
    SUPPRESSED,
    /** 单帧或规则求值失败；保守停止，按退避策略重扫。 */
    ERROR,
}

/** 拒绝/抑制原因的稳定代码（日志、统计、UI 共用，避免中文 reason 做逻辑判断）。 */
enum class DecisionReason {
    NONE,
    SWITCH_OFF,
    TARGET_NOT_GRANTED,
    LISTING_PAGE,
    PLAYBACK_CONTROLS,
    COUNTDOWN,
    LANDSCAPE,
    MIN_APP_VERSION,
    CONFIRMING,
    COOLDOWN,
    THROTTLED,
    EVALUATION_ERROR,
}

/**
 * 一次匹配的结构化结果。
 *
 * @param frameId 帧标识（当前扫描代次），便于把诊断与具体快照关联。
 * @param sessionKey 会话键（前台包 + 窗口/场景代次），避免跨会话误用。
 * @param ruleKey 规则键（subId:ruleId），跨订阅隔离。
 * @param reasonCode 稳定原因代码。
 * @param nextScanAfterMs 建议下次重扫延时；0 表示无需主动重扫。
 */
data class RuleDecision(
    val kind: DecisionKind,
    val action: RuleActionKind? = null,
    val clickNodeId: Int? = null,
    val frameId: Long = 0L,
    val sessionKey: String = "",
    val ruleKey: String = "",
    val reasonCode: DecisionReason = DecisionReason.NONE,
    val nextScanAfterMs: Long = 0L,
) {
    /** 是否允许回退到内置规则（方案 §4.3）。 */
    val allowFallback: Boolean
        get() = kind == DecisionKind.NO_MATCH

    /** 是否应主动调度重扫（方案 §4.3）。 */
    val shouldRescan: Boolean
        get() = kind == DecisionKind.SUPPRESSED && nextScanAfterMs > 0L

    companion object {
        fun noMatch(frameId: Long = 0L, sessionKey: String = "") = RuleDecision(
            kind = DecisionKind.NO_MATCH,
            frameId = frameId,
            sessionKey = sessionKey,
        )

        fun action(
            action: RuleActionKind,
            frameId: Long = 0L,
            sessionKey: String = "",
            ruleKey: String = "",
            clickNodeId: Int? = null,
        ) = RuleDecision(
            kind = DecisionKind.ACTION,
            action = action,
            clickNodeId = clickNodeId,
            frameId = frameId,
            sessionKey = sessionKey,
            ruleKey = ruleKey,
        )

        fun rejected(
            reason: DecisionReason,
            frameId: Long = 0L,
            sessionKey: String = "",
            ruleKey: String = "",
        ) = RuleDecision(
            kind = DecisionKind.REJECTED,
            frameId = frameId,
            sessionKey = sessionKey,
            ruleKey = ruleKey,
            reasonCode = reason,
        )

        /**
         * 构造抑制决策。保证至少 [MIN_RESCAN_MS] 的下次重扫延时：
         * 否则 suppressed 却 shouldRescan=false，会让"确认/冷却/限流等待"无人驱动重扫。
         */
        fun suppressed(
            reason: DecisionReason,
            nextScanAfterMs: Long,
            frameId: Long = 0L,
            sessionKey: String = "",
            ruleKey: String = "",
        ) = RuleDecision(
            kind = DecisionKind.SUPPRESSED,
            frameId = frameId,
            sessionKey = sessionKey,
            ruleKey = ruleKey,
            reasonCode = reason,
            nextScanAfterMs = nextScanAfterMs.coerceAtLeast(MIN_RESCAN_MS),
        )

        /** 抑制态的最小重扫间隔，与 RuleEngine.suppressedRetryDelayMs 的 60ms 下限对齐。 */
        private const val MIN_RESCAN_MS = 60L

        fun error(
            frameId: Long = 0L,
            sessionKey: String = "",
        ) = RuleDecision(
            kind = DecisionKind.ERROR,
            frameId = frameId,
            sessionKey = sessionKey,
            reasonCode = DecisionReason.EVALUATION_ERROR,
        )
    }
}
