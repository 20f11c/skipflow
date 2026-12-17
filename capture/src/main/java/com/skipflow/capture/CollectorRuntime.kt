package com.skipflow.capture

/**
 * V4 EligibilityGate：所有采集入口共用的资格判定。
 *
 * 只做纯逻辑判定，不读取节点树、不访问 Android API，便于单元测试和审计。
 */
enum class EligibilityResult {
    ELIGIBLE,
    NOT_IN_ALLOWLIST,
    NO_ACTIVE_WINDOW,
    PACKAGE_UNCONFIRMED,
    WINDOW_PACKAGE_MISMATCH,
    SERVICE_UNAVAILABLE,
    USER_PAUSED,
    SCENE_CLOSED,
}

data class WindowEvidence(
    val isApplication: Boolean,
    val rootPackage: String?,
)

data class ForegroundEvidence(
    val active: WindowEvidence?,
    val applicationWindows: List<WindowEvidence>,
)

data class EligibilityInput(
    val serviceAvailable: Boolean,
    val collectorEnabled: Boolean,
    val allowlist: Set<String>,
    val selfPackage: String,
    val foreground: ForegroundEvidence,
    val sceneId: String?,
    val scenePkg: String?,
    val sceneStatus: String?,
    val sceneGeneration: Long,
    val expectedSceneId: String?,
    val expectedSceneGeneration: Long?,
    val expectedFg: String?,
)

data class EligibilityDecision(
    val result: EligibilityResult,
    val pkg: String? = null,
    val endReason: String? = null,
)

object EligibilityGate {
    const val VERSION = "eligibility-gate-v1"

    fun evaluate(input: EligibilityInput): EligibilityDecision {
        if (!input.serviceAvailable) {
            return EligibilityDecision(EligibilityResult.SERVICE_UNAVAILABLE, null, "service_stopped")
        }
        if (!input.collectorEnabled) {
            return EligibilityDecision(EligibilityResult.USER_PAUSED, null, "service_stopped")
        }
        val active = input.foreground.active
            ?: return EligibilityDecision(EligibilityResult.NO_ACTIVE_WINDOW, null, "app_switched")
        if (!active.isApplication) {
            return EligibilityDecision(EligibilityResult.NO_ACTIVE_WINDOW, null, "app_switched")
        }
        val pkg = active.rootPackage
        if (pkg.isNullOrBlank()) {
            return EligibilityDecision(EligibilityResult.PACKAGE_UNCONFIRMED, null, "permission_or_context_lost")
        }
        if (pkg == input.selfPackage) {
            return EligibilityDecision(EligibilityResult.NOT_IN_ALLOWLIST, null, "left_allowlist")
        }
        if (pkg !in input.allowlist) {
            return EligibilityDecision(EligibilityResult.NOT_IN_ALLOWLIST, null, "left_allowlist")
        }
        if (input.expectedFg != null && input.expectedFg != pkg) {
            return EligibilityDecision(EligibilityResult.WINDOW_PACKAGE_MISMATCH, null, "permission_or_context_lost")
        }
        // 多窗口场景必须逐窗口确认归属；任一应用窗口根节点归属缺失都 fail-closed。
        if (input.foreground.applicationWindows.any { it.rootPackage.isNullOrBlank() }) {
            return EligibilityDecision(EligibilityResult.PACKAGE_UNCONFIRMED, null, "permission_or_context_lost")
        }
        if (input.foreground.applicationWindows.none { it.rootPackage == pkg }) {
            return EligibilityDecision(EligibilityResult.WINDOW_PACKAGE_MISMATCH, null, "permission_or_context_lost")
        }
        if (input.expectedSceneId != null) {
            val generationOk = input.expectedSceneGeneration == null ||
                input.sceneGeneration == input.expectedSceneGeneration
            if (input.sceneId == null || input.sceneStatus != "open" ||
                input.sceneId != input.expectedSceneId || !generationOk ||
                input.scenePkg != pkg
            ) {
                // 这是执行中 Scene 被切换/关闭的过期任务，不应关闭当前新 Scene。
                return EligibilityDecision(EligibilityResult.SCENE_CLOSED, null, null)
            }
        }
        return EligibilityDecision(EligibilityResult.ELIGIBLE, pkg, null)
    }
}

/**
 * 分层变化检测的规范化视图。
 *
 * 行列表只在内存中使用，用于计算 delta 和 hash；原始 Snapshot 节点树不被改写。
 */
data class ChangeView(
    val structuralRows: List<String>,
    val semanticRows: List<String>,
    val dynamicRows: List<String>,
    val rawRows: List<String>,
    val stableTexts: Set<String>,
    val structuralSignature: String,
    val semanticSignature: String,
    val dynamicSignature: String,
    val signatureVersion: String = ChangeDetector.SIGNATURE_VERSION,
)

data class Baseline(
    val snapshotId: String,
    val view: ChangeView,
)

data class ChangeResult(
    val flags: Set<String>,
    val structuralDelta: Int,
    val semanticDelta: Int,
    val dynamicDelta: Int,
    val changedNodeCount: Int,
    val baselineSnapshotId: String?,
    val signatureVersion: String,
    val comparisonConfidence: Double,
) {
    val isUnknown: Boolean get() = flags.contains(ChangeDetector.UNKNOWN)
    val hasStructuralOrSemantic: Boolean
        get() = flags.contains(ChangeDetector.STRUCTURAL) || flags.contains(ChangeDetector.SEMANTIC)
}

/**
 * V4 ChangeDetector：输出变化证据，不输出、不推断广告标签。
 */
object ChangeDetector {
    const val VERSION = "change-detector-v2"
    const val SIGNATURE_VERSION = "signature-v3-layered"

    const val STRUCTURAL = "STRUCTURAL"
    const val SEMANTIC = "SEMANTIC"
    const val DYNAMIC = "DYNAMIC"
    const val NO_CHANGE = "NO_CHANGE"
    const val UNKNOWN = "UNKNOWN"

    fun compare(baseline: Baseline?, current: ChangeView): ChangeResult {
        if (baseline == null) {
            return ChangeResult(
                flags = setOf(UNKNOWN),
                structuralDelta = 0,
                semanticDelta = 0,
                dynamicDelta = 0,
                changedNodeCount = 0,
                baselineSnapshotId = null,
                signatureVersion = current.signatureVersion,
                comparisonConfidence = 0.0,
            )
        }
        val structuralDelta = diffCount(baseline.view.structuralRows, current.structuralRows)
        val semanticDelta = diffCount(baseline.view.semanticRows, current.semanticRows)
        // 动态层比较原始文本/描述差异，但先扣除已被语义层识别的差异，
        // 避免同一个真实文本变化同时被标成 SEMANTIC + DYNAMIC。
        val dynamicRowsDelta = diffCount(baseline.view.dynamicRows, current.dynamicRows)
        val rawDelta = diffCount(baseline.view.rawRows, current.rawRows)
        val dynamicDelta = if (rawDelta > semanticDelta) rawDelta - semanticDelta else dynamicRowsDelta
        val flags = LinkedHashSet<String>()
        if (structuralDelta > 0) flags.add(STRUCTURAL)
        if (semanticDelta > 0) flags.add(SEMANTIC)
        if (dynamicDelta > 0) flags.add(DYNAMIC)
        if (flags.isEmpty()) flags.add(NO_CHANGE)

        val changedNodeCount = diffAny(
            listOf(
                baseline.view.structuralRows,
                baseline.view.semanticRows,
                baseline.view.dynamicRows,
                baseline.view.rawRows,
            ),
            listOf(
                current.structuralRows,
                current.semanticRows,
                current.dynamicRows,
                current.rawRows,
            ),
        )
        val confidence = if (current.structuralRows.isEmpty()) 0.0 else 0.95
        return ChangeResult(
            flags = flags,
            structuralDelta = structuralDelta,
            semanticDelta = semanticDelta,
            dynamicDelta = dynamicDelta,
            changedNodeCount = changedNodeCount,
            baselineSnapshotId = baseline.snapshotId,
            signatureVersion = current.signatureVersion,
            comparisonConfidence = confidence,
        )
    }

    /** 用于 Metrics 口径的单一主类型；changeFlags 仍保留全部维度。 */
    fun primaryChangeType(flags: Set<String>): String = when {
        flags.contains(STRUCTURAL) -> STRUCTURAL
        flags.contains(SEMANTIC) -> SEMANTIC
        flags.contains(DYNAMIC) -> DYNAMIC
        flags.contains(NO_CHANGE) -> NO_CHANGE
        else -> UNKNOWN
    }

    private fun diffCount(a: List<String>, b: List<String>): Int {
        val max = maxOf(a.size, b.size)
        var count = 0
        for (i in 0 until max) {
            if (a.getOrNull(i) != b.getOrNull(i)) count++
        }
        return count
    }

    private fun diffAny(a: List<List<String>>, b: List<List<String>>): Int {
        val max = a.maxOfOrNull { it.size } ?: 0
        val maxOther = b.maxOfOrNull { it.size } ?: 0
        val n = maxOf(max, maxOther)
        var changed = 0
        for (i in 0 until n) {
            var different = false
            for (listIndex in a.indices) {
                if (a[listIndex].getOrNull(i) != b.getOrNull(listIndex)?.getOrNull(i)) {
                    different = true
                    break
                }
            }
            if (different) changed++
        }
        return changed
    }
}

/**
 * V4 SnapshotPolicy：检查与保存分离。只给保存决策和原因，不改写原始节点。
 */
object SnapshotPolicy {
    const val VERSION = "snapshot-policy-v2"
    const val MAX_AUTO_SAVES_PER_MINUTE = 120

    enum class Action { SAVE, SUPPRESS }

    data class Input(
        val source: String,
        val isFirstBaseline: Boolean,
        val change: ChangeResult,
        val nowElapsedMs: Long,
        val lastSavedElapsedMs: Long?,
        val heartbeatIntervalMs: Long,
        val autoSavesInWindow: Int,
    )

    data class Decision(
        val action: Action,
        val captureReason: String?,
        val suppressReason: String?,
    )

    fun decide(input: Input): Decision {
        if (input.source == "manual") {
            return Decision(Action.SAVE, "manual", null)
        }
        if (input.isFirstBaseline) {
            return Decision(Action.SAVE, "first_baseline", null)
        }
        if (input.autoSavesInWindow >= MAX_AUTO_SAVES_PER_MINUTE) {
            return Decision(Action.SUPPRESS, null, "sampling_cap")
        }
        if (input.change.isUnknown) {
            // 基线缺失或数据不完整时采取保守策略：保存候选，避免静默丢失页面状态。
            return Decision(Action.SAVE, "unknown_conservative", null)
        }
        if (input.change.flags.contains(ChangeDetector.NO_CHANGE)) {
            // 和上一次采集相比没有变化：不写快照，也不再用心跳补写。
            return Decision(Action.SUPPRESS, null, "no_change")
        }
        // 只有动态字段变化（播放进度、计数、音源/原声归属等）不单独保存；
        // 这类噪声对广告样本无意义，结构或语义变化仍正常保存。
        if (!input.change.flags.contains(ChangeDetector.STRUCTURAL) &&
            !input.change.flags.contains(ChangeDetector.SEMANTIC)
        ) {
            return Decision(Action.SUPPRESS, null, "dynamic_only")
        }
        // 有结构或语义变化就保存；定时心跳不再单独触发写入。
        val reason = when {
            input.change.flags.contains(ChangeDetector.STRUCTURAL) -> "structural_change"
            input.change.flags.contains(ChangeDetector.SEMANTIC) -> "semantic_change"
            else -> "dynamic_change"
        }
        return Decision(Action.SAVE, reason, null)
    }
}
