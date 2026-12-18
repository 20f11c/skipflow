package com.skipflow.capture

/**
 * 采集策略接口（V3.1 §18.3）。
 *
 * 策略只提供调度间隔建议和内容变化证据，不能写 Snapshot/Label，也不能绕过
 * 白名单、窗口归属或隐私校验。策略异常时调用方回退到 [DefaultStrategy]。
 */
interface CollectionStrategy {
    fun suggestNextInterval(context: CollectionContext): Long
    fun assessContentChange(
        previous: Set<String>?,
        current: Set<String>,
    ): ContentChangeAssessment
}

data class CollectionContext(
    val stableChecks: Int,
    val highChange: Boolean,
    val hasBaseline: Boolean,
)

data class ContentChangeAssessment(
    /** same / changed / uncertain */
    val result: String,
    val confidence: Double,
)

/**
 * 默认策略：不依赖任何应用包名或页面结构，只使用规范化稳定文本。
 */
object DefaultStrategy : CollectionStrategy {
    const val VERSION = "default-strategy-v2"
    const val DETECTOR_VERSION = "content-detector-v1"
    const val FEATURE_VERSION = "stable-text-v1"
    const val SIGNATURE_VERSION = "signature-v1"
    const val CONTENT_TYPE = "unknown"

    const val BASE_INTERVAL_MS = 3_000L
    const val HIGH_CHANGE_INTERVAL_MS = 1_000L
    const val MAX_INTERVAL_MS = 15_000L

    override fun suggestNextInterval(context: CollectionContext): Long {
        if (context.highChange) return HIGH_CHANGE_INTERVAL_MS
        // 长时间稳定时逐步拉长，但始终保留一个合理的最大间隔上限。
        return (BASE_INTERVAL_MS + context.stableChecks.coerceAtLeast(0) * 1_500L)
            .coerceAtMost(MAX_INTERVAL_MS)
    }

    override fun assessContentChange(
        previous: Set<String>?,
        current: Set<String>,
    ): ContentChangeAssessment {
        // 稳定证据不足时返回 uncertain，绝不伪称识别出了内容身份。
        if (current.size < 2) return ContentChangeAssessment("uncertain", 0.0)
        if (previous == null) return ContentChangeAssessment("same", 0.5)
        if (previous.isEmpty()) return ContentChangeAssessment("uncertain", 0.0)
        val shared = current.count { it in previous }
        // 用较小集合作分母：广告浮层新增文案不应把原有内容判成切换。
        val denominator = minOf(previous.size, current.size).coerceAtLeast(1)
        val overlap = shared.toDouble() / denominator
        val union = (previous + current).size.coerceAtLeast(1)
        val jaccard = shared.toDouble() / union
        return when {
            overlap >= 0.5 || jaccard >= 0.35 ->
                ContentChangeAssessment("same", 0.55 + 0.4 * overlap)
            overlap <= 0.2 && shared <= 1 ->
                ContentChangeAssessment("changed", 0.6 + 0.35 * (1.0 - overlap))
            else ->
                ContentChangeAssessment("uncertain", 0.3 + 0.3 * (1.0 - overlap))
        }
    }
}
