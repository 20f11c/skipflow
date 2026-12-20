package com.skipflow.app.rules

/**
 * 纯 JVM 的规则判据求值器。
 *
 * 这里只负责「这条规则是否命中、命中后做什么动作」，不处理限流、持久确认、
 * 订阅缓存与规则来源。护栏与动作执行留在 Android 侧适配器，保持既有行为。
 * 求值顺序与原 RuleEngine.evaluate 完全一致：
 * require -> requireState -> minPageTextLen -> minNodes -> exclude -> excludeState -> 类型判据。
 */
object RuleEvaluator {

    fun actionKindOf(action: String): RuleActionKind? = when (action) {
        "swipeUp" -> RuleActionKind.SWIPE_UP
        "swipeDown" -> RuleActionKind.SWIPE_DOWN
        "click" -> RuleActionKind.CLICK
        "back" -> RuleActionKind.BACK
        else -> null
    }

    /**
     * 判断规则的判据是否成立（不要求 action 能映射为可执行动作）。
     *
     * `wait` / `none` 在规则引擎里不产生动作，因此 [evaluate] 会返回 null；
     * 但采集器需要识别「广告角标」这种只识别不动作的规则，所以单独提供本函数。
     */
    fun matchesCondition(
        spec: RuleSpec,
        regexes: List<Regex>,
        nodes: List<RuleNode>,
        pageText: String,
        frameW: Int,
        frameH: Int,
    ): Boolean {
        if (!passesCommonGuards(spec, nodes, pageText)) return false
        return when (spec.type) {
            "pageText" -> matchText(spec, regexes, pageText)
            "viewId" -> matchViewId(spec, nodes)
            "className" -> matchClassName(spec, nodes, pageText)
            "sparse" -> matchSparse(spec, nodes, pageText)
            "adBadge" -> matchAdBadge(spec, nodes, frameW, frameH)
            "nodeState" -> matchNodeState(spec, nodes)
            "clickText" -> clickTarget(spec, nodes, frameW, frameH) != null
            else -> false
        }
    }

    private fun passesCommonGuards(
        spec: RuleSpec,
        nodes: List<RuleNode>,
        pageText: String,
    ): Boolean {
        if (spec.require.isNotEmpty() &&
            !spec.require.all { it.isNotBlank() && pageText.contains(it) }
        ) return false
        if (spec.requireState.isNotBlank() && !matchNodeStateNamed(spec.requireState, nodes)) {
            return false
        }
        if (spec.minPageTextLen >= 0 && pageText.length < spec.minPageTextLen) return false
        if (spec.minNodes >= 0 && nodes.size < spec.minNodes) return false
        if (spec.exclude.any { it.isNotBlank() && pageText.contains(it) }) return false
        if (spec.excludeState.isNotBlank() && matchNodeStateNamed(spec.excludeState, nodes)) {
            return false
        }
        return true
    }

    fun evaluate(
        spec: RuleSpec,
        regexes: List<Regex>,
        nodes: List<RuleNode>,
        pageText: String,
        frameW: Int,
        frameH: Int,
    ): RuleEvaluation? {
        val action = actionKindOf(spec.action) ?: return null
        if (!passesCommonGuards(spec, nodes, pageText)) return null
        if (spec.type == "clickText") {
            val targetId = clickTarget(spec, nodes, frameW, frameH) ?: return null
            return RuleEvaluation(RuleActionKind.CLICK, targetId)
        }
        val matched = when (spec.type) {
            "pageText" -> matchText(spec, regexes, pageText)
            "viewId" -> matchViewId(spec, nodes)
            "className" -> matchClassName(spec, nodes, pageText)
            "sparse" -> matchSparse(spec, nodes, pageText)
            "adBadge" -> matchAdBadge(spec, nodes, frameW, frameH)
            "nodeState" -> matchNodeState(spec, nodes)
            else -> false
        }
        if (!matched) return null
        return RuleEvaluation(action, null)
    }

    private fun matchText(spec: RuleSpec, regexes: List<Regex>, pageText: String): Boolean {
        val anyHit = spec.any.any { it.isNotBlank() && pageText.contains(it) }
        if (anyHit && spec.any.isNotEmpty()) return true
        // 页面文本来自无障碍树，长度不可控；超长文本不跑正则，避免高开销匹配拖住扫描。
        val regexHit = pageText.length <= MAX_REGEX_INPUT_LENGTH &&
            regexes.any { r ->
                runCatching { r.containsMatchIn(pageText) }.getOrDefault(false)
            }
        if (regexHit && regexes.isNotEmpty()) return true
        if (spec.contains.isEmpty() && spec.any.isEmpty() && spec.regex.isEmpty()) return false
        return spec.contains.all { pageText.contains(it) } && spec.contains.isNotEmpty()
    }

    private fun matchViewId(spec: RuleSpec, nodes: List<RuleNode>): Boolean {
        if (spec.any.isEmpty()) return false
        return nodes.any { node ->
            val id = node.viewId ?: return@any false
            spec.any.any { it.isNotBlank() && id.endsWith(it) }
        }
    }

    private fun matchClassName(
        spec: RuleSpec,
        nodes: List<RuleNode>,
        pageText: String,
    ): Boolean {
        if (spec.any.isEmpty()) return false
        if (spec.maxPageTextLen >= 0 && pageText.length > spec.maxPageTextLen) return false
        return nodes.any { node ->
            val cls = node.className ?: return@any false
            spec.any.any { it.isNotBlank() && cls.contains(it) }
        }
    }

    private fun matchNodeState(spec: RuleSpec, nodes: List<RuleNode>): Boolean =
        matchNodeStateNamed(spec.state, nodes)

    private fun matchNodeStateNamed(stateName: String, nodes: List<RuleNode>): Boolean {
        if (stateName.isBlank()) return false
        return nodes.any { node ->
            when (stateName) {
                "editable" -> node.isEditable
                "clickable" -> node.isClickable
                "scrollable" -> node.isScrollable
                "checkable" -> node.isCheckable
                "selected" -> node.isSelected
                "focused" -> node.isFocused
                else -> false
            }
        }
    }

    private fun matchSparse(
        spec: RuleSpec,
        nodes: List<RuleNode>,
        pageText: String,
    ): Boolean {
        if (spec.maxNodes >= 0 && nodes.size > spec.maxNodes) return false
        if (spec.maxPageTextLen >= 0 && pageText.length > spec.maxPageTextLen) return false
        // 复用 core 单源护栏，避免与 RuleGuardrails 各持一份关键词表（Kimi优化方案 阶段C）。
        if (RuleGuardrails.hasPlaybackControls(pageText)) return false
        return true
    }

    private fun matchAdBadge(
        spec: RuleSpec,
        nodes: List<RuleNode>,
        frameW: Int,
        frameH: Int,
    ): Boolean {
        return nodes.any { node ->
            if (!node.text.contains("广告") && !node.contentDescription.contains("广告")) {
                return@any false
            }
            if (spec.region != "topRight") return@any true
            val rect = node.bounds() ?: return@any false
            rect.right > frameW * 0.6f && rect.top < frameH * 0.3f
        }
    }

    private fun clickTarget(
        spec: RuleSpec,
        nodes: List<RuleNode>,
        frameW: Int,
        frameH: Int,
    ): Int? {
        if (spec.any.isEmpty()) return null
        val maxW = if (spec.maxWidthRatio > 0f) frameW * spec.maxWidthRatio else frameW.toFloat()
        val maxH = if (spec.maxHeightRatio > 0f) frameH * spec.maxHeightRatio else frameH.toFloat()
        for (node in nodes) {
            val text = node.text
            val desc = node.contentDescription
            if (!spec.any.any { it.isNotBlank() && (text.contains(it) || desc.contains(it)) }) continue
            val rect = node.bounds() ?: continue
            if (isOversizedClickTarget(rect, frameW, frameH)) continue
            if (rect.width > maxW || rect.height > maxH) continue
            val target = clickableSelfOrAncestor(node, frameW, frameH) ?: continue
            return target.nodeId
        }
        return null
    }

    private fun clickableSelfOrAncestor(
        node: RuleNode,
        frameW: Int,
        frameH: Int,
    ): RuleNode? {
        var cur: RuleNode? = node
        var depth = 0
        while (cur != null && depth < 3) {
            if (cur.isClickable && cur.isEnabled) {
                val rect = cur.bounds()
                if (rect != null && !isOversizedClickTarget(rect, frameW, frameH)) return cur
            }
            cur = cur.parent
            depth++
        }
        return null
    }

    /** 与 DramaRules.isOversizedClickTarget 相同：面积 ≥ 屏幕 60% 视为整页容器。 */
    fun isOversizedClickTarget(rect: RuleBounds, frameW: Int, frameH: Int): Boolean {
        if (frameW <= 0 || frameH <= 0) return false
        val area = rect.width.toLong() * rect.height.toLong()
        val screen = frameW.toLong() * frameH.toLong()
        return area * 10 >= screen * 6
    }

    private const val MAX_REGEX_INPUT_LENGTH = 4096
}
