package com.skipflow.app.rules

/**
 * 规则求值只需要这些页面信息，与 Android 的 AccessibilityNodeInfo 解耦。
 *
 * 实现方负责懒读取真实节点（子类只应在求值需要时才调用 Android API），
 * 这样 core 模块可以完全在 JVM 上做差分测试与回归测试。
 */
interface RuleNode {
    /** 稳定标识，用于把命中的点击目标映射回调用方的真实节点。 */
    val nodeId: Int
    val text: String
    val contentDescription: String
    val viewId: String?
    val className: String?
    val isClickable: Boolean
    val isEnabled: Boolean
    val isEditable: Boolean
    val isScrollable: Boolean
    val isCheckable: Boolean
    val isSelected: Boolean
    val isFocused: Boolean
    val parent: RuleNode?

    /** 读取失败返回 null（调用方按无法获取边界处理）。 */
    fun bounds(): RuleBounds?
}

/** 与 android.graphics.Rect 同语义的纯数据边界。 */
data class RuleBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** 规则动作的纯语义类型，与无障碍执行层解耦。 */
enum class RuleActionKind {
    CLICK,
    SWIPE_UP,
    SWIPE_DOWN,
    BACK,
}

/** 单条规则的求值结果；[clickNodeId] 非空时表示 CLICK 指向的节点。 */
data class RuleEvaluation(
    val action: RuleActionKind,
    val clickNodeId: Int?,
)
