package com.skipflow.app.rules

import org.json.JSONArray
import org.json.JSONObject

/**
 * 规则包 JSON -> [RulePackage] 的纯解析器。
 *
 * 整包级不合规返回 null（整包拒收），单条规则不合规只丢那条并写入 warnings，
 * 与 docs/rules-schema.md 的约定一致。这里不碰磁盘、网络与 Android API。
 */
object RuleParser {
    const val MAX_RULES = 200
    const val DEFAULT_COOLDOWN_MS = 1500L

    private val TYPES = setOf(
        "pageText", "viewId", "className", "clickText", "sparse", "adBadge", "nodeState",
    )
    /** nodeState 支持的节点状态名，来自 AccessibilityNodeInfo 的布尔属性。 */
    private val NODE_STATES = setOf(
        "editable", "clickable", "scrollable", "checkable", "selected", "focused",
    )
    private val ACTIONS = setOf("swipeUp", "swipeDown", "click", "back", "wait", "none")
    private val REGIONS = setOf("any", "topRight", "topLeft")

    fun parse(
        raw: String,
        /** 调用方已完成验签后传入的信任状态；parser 本身不做密码学操作。 */
        trust: RuleTrust = RuleTrust.UNVERIFIED,
    ): RulePackage? {
        // 静态托管常给 UTF-8 BOM，org.json 会把它当成非法字符。
        val root = runCatching { JSONObject(raw.removePrefix("\uFEFF")) }.getOrNull() ?: return null

        // 不认识的 schemaVersion 一律拒收：新格式可能有本版 App 理解不了的语义。
        if (root.optInt("schemaVersion", -1) != 1) return null
        val name = root.textOrNull("name") ?: return null
        val packageName = root.textOrNull("package") ?: return null
        // 通配包名整包拒收：远程规则不得声明「操作任意 App」（Kimi优化方案 §3.1）。
        if (packageName == "*" || packageName.contains(",")) return null
        val version = root.textOrNull("version") ?: return null
        // 版本号约定用点分数字（推荐日期形式 2026.12.11）。
        // 不合规只记警告、不拒收整包 —— 第三方源写 v1.0 之类的很常见，
        // 为此让整个规则包失效太严格；比较时按数字段处理即可。
        val versionOk = version.matches(Regex("""\d+(\.\d+)*"""))
        val rules = root.optJSONArray("rules") ?: return null
        if (rules.length() > MAX_RULES) return null

        // 规则包声明的开关：UI 据此渲染，用户切换后实时生效
        val switchList = ArrayList<RuleSwitch>()
        root.optJSONArray("switches")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.textOrNull("id") ?: continue
                switchList += RuleSwitch(
                    id = id,
                    label = obj.textOrNull("label") ?: id,
                    description = obj.textOrNull("description").orEmpty(),
                    defaultOn = obj.optBoolean("defaultOn", false),
                )
            }
        }

        val warnings = ArrayList<String>()
        if (!versionOk) warnings += "version \"$version\" 不是点分数字，建议用 2026.12.11 这类格式"
        val specs = ArrayList<RuleSpec>(rules.length())
        for (i in 0 until rules.length()) {
            val obj = rules.optJSONObject(i)
            if (obj == null) {
                warnings += "rules[$i]: 不是对象，已丢弃"
                continue
            }
            parseRule(obj, warnings)?.let { specs += it }
        }

        // 规则引用了未声明的开关 → 该规则永远匹配不到，记警告并清空 switch
        val declared = switchList.map { it.id }.toSet()
        val fixed = specs.map { spec ->
            if (spec.switch.isNotEmpty() && spec.switch !in declared) {
                warnings += "${spec.id}: 引用了未声明的开关 \"${spec.switch}\"，已忽略"
                spec.copy(switch = "")
            } else {
                spec
            }
        }

        return RulePackage(
            schemaVersion = 1,
            name = name,
            packageName = packageName,
            version = version,
            minAppVersion = root.textOrNull("minAppVersion"),
            rules = fixed,
            switches = switchList,
            // 信任状态由调用方在验签后传入；parser 不根据任意 signature 字段自授权。
            // 旧版本「有 signature 字段即 signed=true」可被第三方伪造，已废弃（Kimi优化方案 §3.1）。
            signed = trust == RuleTrust.VERIFIED_OFFICIAL,
            trust = trust,
            warnings = warnings,
            fetchedAt = 0L,
            homepage = root.textOrNull("homepage"),
        )
    }

    /** 解析单条规则，非法返回 null 并把原因（含 id）追加到 [warnings]。 */
    private fun parseRule(obj: JSONObject, warnings: MutableList<String>): RuleSpec? {
        val id = obj.textOrNull("id")
        if (id == null) {
            warnings += "存在缺少 id 的规则，已丢弃"
            return null
        }
        val type = obj.textOrNull("type")
        if (type == null || type !in TYPES) {
            warnings += "$id: type「${type ?: "缺失"}」不支持，已丢弃"
            return null
        }
        val action = obj.textOrNull("action")
        if (action == null || action !in ACTIONS) {
            warnings += "$id: action「${action ?: "缺失"}」不支持，已丢弃"
            return null
        }
        // clickText 的语义就是「点这个节点」，配别的动作没有意义，宁可丢弃也不要替用户猜。
        if (type == "clickText" && action != "click") {
            warnings += "$id: clickText 只能配 click，已丢弃"
            return null
        }

        val anchor = obj.optJSONObject("anchor")
        if (anchor == null) {
            warnings += "$id: 缺少 anchor，已丢弃"
            return null
        }
        // 兜底规则没有阈值就等于「任何页面都像广告」，比不生效危险得多。
        if (type == "sparse" && (!anchor.has("maxNodes") || !anchor.has("maxPageTextLen"))) {
            warnings += "$id: sparse 需要 maxNodes 与 maxPageTextLen，已丢弃"
            return null
        }

        val regexes = anchor.textList("regex")
        if (!SafeRegex.isSafeList(regexes)) {
            warnings += "$id: 正则超过安全限制（最多 ${SafeRegex.MAX_PATTERNS} 条，单条最多 " +
                "${SafeRegex.MAX_PATTERN_LENGTH} 字符、${SafeRegex.MAX_QUANTIFIERS} 个量词），整条已丢弃"
            return null
        }
        // 这里先试编译：坏正则会静默地让规则永不命中，不如丢掉并告诉用户是哪条。
        for (r in regexes) {
            if (runCatching { Regex(r) }.isFailure) {
                warnings += "$id: 正则「$r」编译失败，整条已丢弃"
                return null
            }
        }

        val region = anchor.textOrNull("region") ?: "any"
        val regionOk = region in REGIONS
        if (!regionOk) warnings += "$id: region「$region」不支持，按 any 处理"

        return RuleSpec(
            id = id,
            type = type,
            action = action,
            any = anchor.textList("any"),
            regex = regexes,
            contains = anchor.textList("contains"),
            exclude = anchor.textList("exclude"),
            require = anchor.textList("require"),
            requireState = anchor.textOrNull("requireState") ?: "",
            minPageTextLen = anchor.optInt("minPageTextLen", -1),
            minNodes = anchor.optInt("minNodes", -1),
            state = anchor.textOrNull("state") ?: "",
            excludeState = anchor.textOrNull("excludeState") ?: "",
            maxPageTextLen = anchor.optInt("maxPageTextLen", -1),
            maxNodes = anchor.optInt("maxNodes", -1),
            maxWidthRatio = anchor.optDouble("maxWidthRatio", -1.0).toFloat(),
            maxHeightRatio = anchor.optDouble("maxHeightRatio", -1.0).toFloat(),
            region = if (regionOk) region else "any",
            immediate = obj.optBoolean("immediate", false),
            // 负的冷却/确认时长没有语义，夹到 0，免得引擎那边再判一次。
            cooldownMs = obj.optLong("cooldownMs", DEFAULT_COOLDOWN_MS).coerceAtLeast(0L),
            confirmMs = obj.optLong("confirmMs", 0L).coerceAtLeast(0L),
            skipGuardrails = obj.optBoolean("skipGuardrails", false),
            markAsAd = if (obj.has("markAsAd")) obj.optBoolean("markAsAd", false) else (type == "adBadge"),
            switch = obj.optString("switch", ""),
            minAppVersion = obj.textOrNull("minAppVersion") ?: "",
            note = obj.textOrNull("note") ?: "",
        )
    }

    /** 只接受字符串：数字/对象一律当作缺失，避免 `1.0` / `"1.0"` 之类的歧义。 */
    private fun JSONObject.textOrNull(key: String): String? {
        val v = opt(key) as? String
        return if (v.isNullOrBlank()) null else v.trim()
    }

    /** 字符串数组；非字符串元素静默跳过（数组本身坏了不算整条规则坏）。 */
    private fun JSONObject.textList(key: String): List<String> {
        val arr: JSONArray = optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.opt(i) as? String
            if (!v.isNullOrBlank()) out += v.trim()
        }
        return out
    }
}
