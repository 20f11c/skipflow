package com.skipflow.capture

import android.content.Context
import com.skipflow.app.rules.RuleEvaluator
import com.skipflow.app.rules.RuleGuardrails
import com.skipflow.app.rules.RuleNode
import com.skipflow.app.rules.RuleParser
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleSpec
import com.skipflow.app.rules.RuleBounds
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections

/**
 * 采集器里的只判断、不动手规则引擎。
 *
 * 解析、判据求值、护栏语义都来自 core/rules —— 与主应用同一套规则包和同一份
 * RuleEvaluator，不复制关键词或正则。区别只在于：
 * - 不执行动作、不限流、不做 confirm/cooldown 状态；
 * - 规则包来自共享的 app/src/main/assets/rules/<pkg>.json（与主应用同一份）；
 * - 节点来自已保存的 Snapshot JSON，只使用可见节点（与主应用读取的节点集合一致）。
 */
object RuleAdJudge {
    data class Verdict(
        val isAd: Boolean,
        val ruleId: String,
        val ruleVersion: String,
        val rulePackage: String,
    )

    private data class Compiled(
        val spec: RuleSpec,
        val regexes: List<Regex>,
        val switchOn: Boolean,
    )

    private data class Pack(
        val name: String,
        val version: String,
        val rules: List<Compiled>,
    )

    private val cache = Collections.synchronizedMap(HashMap<String, Pack?>())

    /** 用规则包判断当前快照是否为广告；没有规则包或没有命中返回 null。 */
    fun judge(
        ctx: Context,
        pkg: String,
        nodes: JSONArray,
        frameW: Int,
        frameH: Int,
    ): Verdict? {
        val pack = pack(ctx, pkg) ?: return null
        val pair = toRuleNodes(nodes)
        val ruleNodes = pair.first
        val pageText = pair.second
        for (rule in pack.rules) {
            if (RuleGuardrails.skipReason(rule.spec, pageText, frameW, frameH, rule.switchOn) != null) {
                continue
            }
            if (!RuleEvaluator.matchesCondition(
                    rule.spec, rule.regexes, ruleNodes, pageText, frameW, frameH,
                )
            ) continue
            // 与主应用一致：按规则顺序，第一条命中的规则决定结果。
            // 片尾续播等非广告规则命中时说明不是广告；广告规则命中才是 ad。
            return Verdict(
                isAd = rule.spec.markAsAd,
                ruleId = rule.spec.id,
                ruleVersion = pack.version,
                rulePackage = pack.name,
            )
        }
        return null
    }

    /** 采集器 APK 内置规则包；按包名取 assets/rules/<pkg>.json。 */
    private fun pack(ctx: Context, pkg: String): Pack? {
        if (pkg.isBlank() || "/" in pkg || ".." in pkg) return null
        if (cache.containsKey(pkg)) return cache[pkg]
        val loaded = runCatching {
            val raw = ctx.assets.open("rules/$pkg.json").bufferedReader().use { it.readText() }
            val pkgObj: RulePackage = RuleParser.parse(raw) ?: return@runCatching null
            val defaults = pkgObj.switches.associate { it.id to it.defaultOn }
            Pack(
                name = pkgObj.name,
                version = pkgObj.version,
                rules = pkgObj.rules.map { spec ->
                    Compiled(
                        spec = spec,
                        regexes = spec.regex
                            .takeIf { com.skipflow.app.rules.SafeRegex.isSafeList(it) }
                            .orEmpty()
                            .mapNotNull { pattern -> runCatching { Regex(pattern) }.getOrNull() },
                        switchOn = if (spec.switch.isBlank()) true else defaults[spec.switch] ?: true,
                    )
                },
            )
        }.getOrNull()
        cache[pkg] = loaded
        return loaded
    }

    /**
     * 把 Snapshot 节点转成 main app 规则引擎使用的节点集合和 pageText。
     *
     * 主应用的 AccessibilityTreeReader 只收可见节点，并且只把 text/cd/viewId/TextureView
     * 节点纳入列表和 pageText。采集器快照里保存了不可见节点（例如浮层下面的正剧页），
     * 如果直接整页求值，会把背景页的「选集/第42集」算进护栏，导致规则判错。
     */
    private fun toRuleNodes(nodes: JSONArray): Pair<List<RuleNode>, String> {
        val byIndex = HashMap<Int, JSONObject>()
        for (i in 0 until nodes.length()) {
            val obj = nodes.optJSONObject(i) ?: continue
            byIndex[obj.optInt("i", i)] = obj
        }
        val out = ArrayList<RuleNode>()
        val text = StringBuilder()
        for (i in 0 until nodes.length()) {
            val obj = nodes.optJSONObject(i) ?: continue
            if (!obj.optBoolean("v", false)) continue
            val t = obj.optString("t", "")
            val cd = obj.optString("cd", "")
            val id = obj.optString("id", "")
            val cls = obj.optString("cls", "")
            if (t.isEmpty() && cd.isEmpty() && id.isEmpty() && !cls.contains("TextureView")) continue
            out += JsonRuleNode(obj, byIndex)
            if (t.isNotEmpty()) text.append(t).append(' ')
            if (cd.isNotEmpty()) text.append(cd).append(' ')
        }
        return out to text.toString()
    }

    private class JsonRuleNode(
        private val obj: JSONObject,
        private val byIndex: Map<Int, JSONObject>,
    ) : RuleNode {
        override val nodeId: Int = obj.optInt("i", 0)
        override val text: String get() = obj.optString("t", "")
        override val contentDescription: String get() = obj.optString("cd", "")
        override val viewId: String? get() = obj.optString("id", "").ifBlank { null }
        override val className: String? get() = obj.optString("cls", "").ifBlank { null }
        override val isClickable: Boolean get() = obj.optBoolean("c", false)
        override val isEnabled: Boolean get() = !obj.optBoolean("dis", false)
        override val isEditable: Boolean get() = obj.optBoolean("editable", false)
        override val isScrollable: Boolean get() = obj.optBoolean("s", false)
        override val isCheckable: Boolean get() = obj.optBoolean("chk", false)
        override val isSelected: Boolean get() = obj.optBoolean("sel", false)
        override val isFocused: Boolean get() = obj.optBoolean("focus", false)
        override val parent: RuleNode?
            get() {
                val p = obj.optInt("p", -1)
                if (p < 0) return null
                return byIndex[p]?.let { JsonRuleNode(it, byIndex) }
            }

        override fun bounds(): RuleBounds? {
            val b = obj.optJSONArray("b") ?: return null
            if (b.length() < 4) return null
            return RuleBounds(b.optInt(0), b.optInt(1), b.optInt(2), b.optInt(3))
        }
    }
}
