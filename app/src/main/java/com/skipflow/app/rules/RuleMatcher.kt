package com.skipflow.app.rules

import com.skipflow.app.accessibility.DramaActionType
import com.skipflow.app.accessibility.DramaRules
import com.skipflow.app.accessibility.PageSignals
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 规则匹配器（从 [RuleEngine] 分离）：只负责「这一帧、这条规则命中吗」。
 *
 * 七种判据与六道页面前置条件逐行保持原语义与顺序。
 * 不含冷却、限流、开关、开关默认值、持久确认、版本门槛 ——
 * 那些是 [RuleSafety] 与 [RuleCompiler] 的职责。
 */
internal object RuleMatcher {

    internal fun evaluate(
        spec: RuleSpec,
        regexes: List<Regex>,
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        frameW: Int,
        frameH: Int,
    ): Pair<DramaActionType, AccessibilityNodeInfo?>? {
        val action = actionTypeOf(spec.action) ?: return null

        // ===== 页面前置条件（与具体判据无关，先统一过一遍）=====
        // 设计原则：这些原语描述「这是不是一个该处理的页面」，与「是不是广告」分开。
        // 规则作者先框定作用范围，再写命中判据，两者互不干扰。

        // 1) 文案必须全含（肯定式）：描述目标页面骨架，如信息流底部的「首页」「朋友」
        if (spec.require.isNotEmpty() &&
            !spec.require.all { it.isNotBlank() && pageText.contains(it) }
        ) return null

        // 2) 控件状态必须存在（肯定式）：如「必须有可滚动容器」
        if (spec.requireState.isNotBlank() &&
            !matchNodeStateNamed(spec.requireState, nodes)
        ) return null

        // 3) 数量区间：文案/节点太少说明不是信息流页，太多说明是长列表
        if (spec.minPageTextLen >= 0 && pageText.length < spec.minPageTextLen) return null
        if (spec.minNodes >= 0 && nodes.size < spec.minNodes) return null

        // 排除条件优先于一切判据：命中任一就整条不成立。
        // 放在最前面是为了让语义最简单 —— 「这一页不是我要处理的那类页面」，
        // 后面所有判据都不用再算。
        if (spec.exclude.any { it.isNotBlank() && pageText.contains(it) }) return null
        // 结构化排除：树里有对应状态的节点就整条不成立。
        // 评论区/搜索面板打开时会出现 isEditable 输入框，用它排除比匹配提示语可靠。
        if (spec.excludeState.isNotBlank() &&
            matchNodeStateNamed(spec.excludeState, nodes)
        ) return null
        val matched = when (spec.type) {
            "pageText" -> matchText(spec, regexes, pageText)
            "viewId" -> matchViewId(spec, nodes)
            "className" -> matchClassName(spec, nodes, pageText)
            "sparse" -> matchSparse(spec, nodes, pageText)
            "adBadge" -> matchAdBadge(spec, nodes, frameW, frameH)
            "nodeState" -> matchNodeState(spec, nodes)
            "clickText" -> return clickTarget(spec, nodes, frameW, frameH)
                ?.let { action to it }
            else -> false
        }
        if (!matched) return null
        // 滑动手势不需要节点；点击类已经在上面返回
        return action to null
    }

    internal fun matchText(spec: RuleSpec, regexes: List<Regex>, pageText: String): Boolean {
        val anyHit = spec.any.any { it.isNotBlank() && pageText.contains(it) }
        if (anyHit && spec.any.isNotEmpty()) return true
        // 预编译正则：不再每帧 Regex(pattern) 重编（编译比匹配本身贵得多）
        val regexHit = regexes.any { r ->
            runCatching { r.containsMatchIn(pageText) }.getOrDefault(false)
        }
        if (regexHit && regexes.isNotEmpty()) return true
        if (spec.contains.isEmpty() && spec.any.isEmpty() && spec.regex.isEmpty()) return false
        return spec.contains.all { pageText.contains(it) } && spec.contains.isNotEmpty()
    }

    internal fun matchViewId(spec: RuleSpec, nodes: List<AccessibilityNodeInfo>): Boolean {
        if (spec.any.isEmpty()) return false
        return nodes.any { node ->
            val id = node.viewIdResourceName ?: return@any false
            spec.any.any { it.isNotBlank() && id.endsWith(it) }
        }
    }

    internal fun matchClassName(
        spec: RuleSpec,
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
    ): Boolean {
        if (spec.any.isEmpty()) return false
        // 文案太长说明是内容页（正剧播放器也是 TextureView），不当广告处理
        if (spec.maxPageTextLen >= 0 && pageText.length > spec.maxPageTextLen) return false
        return nodes.any { node ->
            val cls = node.className?.toString() ?: return@any false
            spec.any.any { it.isNotBlank() && cls.contains(it) }
        }
    }

    /**
     * 结构判据：树里是否存在处于某个状态的节点。
     *
     * 之所以单独做一种判据类型：页面文案会随版本改，控件的布尔属性不会。
     * 「评论面板打开」最稳的判据是树里出现了 isEditable 的输入框，
     * 这比匹配「说点什么」之类提示语可靠。做成规则后，
     * 这类判断不必再写死在 App 的护栏层里。
     */
    internal fun matchNodeState(spec: RuleSpec, nodes: List<AccessibilityNodeInfo>): Boolean =
        matchNodeStateNamed(spec.state, nodes)

    /** 树里是否有节点处于 [stateName] 描述的状态。 */
    internal fun matchNodeStateNamed(
        stateName: String,
        nodes: List<AccessibilityNodeInfo>,
    ): Boolean {
        if (stateName.isBlank()) return false
        return nodes.any { node ->
            runCatching {
                when (stateName) {
                    "editable" -> node.isEditable
                    "clickable" -> node.isClickable
                    "scrollable" -> node.isScrollable
                    "checkable" -> node.isCheckable
                    "selected" -> node.isSelected
                    "focused" -> node.isFocused
                    else -> false
                }
            }.getOrDefault(false)
        }
    }

    internal fun matchSparse(
        spec: RuleSpec,
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
    ): Boolean {
        if (spec.maxNodes >= 0 && nodes.size > spec.maxNodes) return false
        if (spec.maxPageTextLen >= 0 && pageText.length > spec.maxPageTextLen) return false
        if (DramaRules.hasPlaybackControls(pageText)) return false
        return true
    }

    internal fun matchAdBadge(
        spec: RuleSpec,
        nodes: List<AccessibilityNodeInfo>,
        frameW: Int,
        frameH: Int,
    ): Boolean {
        val rect = android.graphics.Rect()
        return nodes.any { node ->
            val text = node.text?.toString().orEmpty() + node.contentDescription?.toString().orEmpty()
            if (!text.contains("广告")) return@any false
            if (spec.region != "topRight") return@any true
            node.getBoundsInScreen(rect)
            rect.right > frameW * 0.6f && rect.top < frameH * 0.3f
        }
    }

    /** 找到可点的「跳过 / 关闭」类小按钮；尺寸超限或整屏容器一律拒绝。 */
    internal fun clickTarget(
        spec: RuleSpec,
        nodes: List<AccessibilityNodeInfo>,
        frameW: Int,
        frameH: Int,
    ): AccessibilityNodeInfo? {
        if (spec.any.isEmpty()) return null
        val maxW = if (spec.maxWidthRatio > 0f) frameW * spec.maxWidthRatio else frameW.toFloat()
        val maxH = if (spec.maxHeightRatio > 0f) frameH * spec.maxHeightRatio else frameH.toFloat()
        val rect = android.graphics.Rect()
        for (node in nodes) {
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (!spec.any.any { it.isNotBlank() && (text.contains(it) || desc.contains(it)) }) continue
            if (DramaRules.isOversizedClickTarget(node, frameW, frameH)) continue
            node.getBoundsInScreen(rect)
            if (rect.width() > maxW || rect.height() > maxH) continue
            val target = clickableSelfOrAncestor(node, frameW, frameH) ?: continue
            return target
        }
        return null
    }

    internal fun clickableSelfOrAncestor(
        node: AccessibilityNodeInfo,
        frameW: Int,
        frameH: Int,
    ): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 3) {
            if (cur.isClickable && cur.isEnabled &&
                !DramaRules.isOversizedClickTarget(cur, frameW, frameH)
            ) {
                return cur
            }
            cur = cur.parent
            depth++
        }
        return null
    }

    internal fun actionTypeOf(action: String): DramaActionType? = when (action) {
        "swipeUp" -> DramaActionType.SWIPE_UP
        "swipeDown" -> DramaActionType.SWIPE_DOWN
        "click" -> DramaActionType.CLICK
        "back" -> DramaActionType.BACK
        else -> null // wait / none 不是动作
    }

}
