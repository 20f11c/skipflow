package com.skipflow.app.rules

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.skipflow.app.accessibility.DramaAction
import com.skipflow.app.accessibility.DramaRules

/**
 * 声明式规则引擎：把订阅到的 [RuleSpec] 变成一次具体动作（协调层）。
 *
 * 第三阶段把职责拆成四块，本类只保留编排：
 * - 规则加载/缓存/编译 → [RuleCompiler]
 * - 七种判据 + 页面前置条件 → [RuleMatcher]
 * - 开关/护栏/确认/限流 → [RuleSafety]
 * 公开入口 [match] / [invalidate] / [compiledPackageNames] / [pendingConfirmWaitMs] /
 * [consumeFirstHitAt] 的签名与语义与拆分前一致，检测器无需改动。
 *
 * 设计约束（见 docs/rules-schema.md §6）：
 *  - 规则只能描述「看到什么、做什么」，护栏一律留在引擎里，规则包改不动；
 *  - 引擎判断不出来时返回 null，由调用方回退到内置的 [DramaRules]；
 *  - 只读缓存，不发网络请求（拉取由 RuleStore 负责）。
 */
object RuleEngine {

    private const val TAG = "SDRuleEngine"

    /** 因 App 版本过低被跳过的规则 id，供诊断页展示。 */
    val skippedByVersion: Set<String>
        get() = RuleCompiler.skippedByVersion

    /** 还有多久该重扫（0 = 不需要）。 */
    fun pendingConfirmWaitMs(pkg: String): Long = RuleSafety.pendingConfirmWaitMs()

    /** 取出并清空首次命中时刻；没有则返回 0。 */
    fun consumeFirstHitAt(): Long = RuleSafety.consumeFirstHitAt()

    /** 订阅被增删改或重新拉取后调用，下一次匹配重新编译。 */
    fun invalidate() = RuleCompiler.invalidate()

    /** 已加载规则覆盖的包名集合。 */
    fun compiledPackageNames(ctx: Context): Set<String> = RuleCompiler.packageNames(ctx)

    /**
     * 用订阅规则匹配一次动作。返回 null 表示「规则包没命中」或「被护栏拦下」，
     * 调用方应当继续用内置规则兜底。
     */
    fun match(
        ctx: Context,
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        frameW: Int,
        frameH: Int,
        fgPkg: String,
    ): DramaAction? {
        if (frameW <= 0 || frameH <= 0) return null
        val all = RuleCompiler.compiledRules(ctx)
        if (all.isEmpty()) return null

        RuleSafety.onMatchStarted()
        val landscape = frameW > frameH
        val hasControls = DramaRules.hasPlaybackControls(pageText)
        val countdown = DramaRules.remainingCountdownSeconds(pageText)
        val listing = DramaRules.isListingPage(pageText)

        for (rule in all) {
            if (rule.packageName != fgPkg && rule.packageName != "*") continue
            val spec = rule.spec

            // 护栏 0–4：开关、列表页、正剧保护、倒计时、横屏
            when (RuleSafety.preCheck(ctx, rule.subId, spec, listing, hasControls, countdown, landscape)) {
                RuleSafety.Guard.Skip -> continue
                RuleSafety.Guard.Abort -> return null
                RuleSafety.Guard.Pass -> Unit
            }

            // 六道前置条件 + 七种判据（顺序与语义保持原样）
            val hit = RuleMatcher.evaluate(spec, rule.regexes, nodes, pageText, frameW, frameH)
                ?: continue

            // 护栏 5–6：持久确认与限流
            when (RuleSafety.postCheck(rule.subId, spec, pageText)) {
                RuleSafety.Guard.Skip -> continue
                RuleSafety.Guard.Abort -> return null
                RuleSafety.Guard.Pass -> Unit
            }

            val reason = RuleSafety.reasonOf(spec)
            Log.i(TAG, "规则命中: ${spec.id} → ${spec.action} ($reason)")
            return DramaAction(
                type = hit.first,
                node = hit.second,
                reason = reason,
                immediate = spec.immediate,
            )
        }
        return null
    }
}
