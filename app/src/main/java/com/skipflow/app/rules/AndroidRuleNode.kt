package com.skipflow.app.rules

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.IdentityHashMap

/**
 * 一次求值内 AccessibilityNodeInfo 与稳定 id 的映射。
 *
 * 点击目标可能是父节点（不在采集到的节点列表里），所以用身份表按需登记，
 * 保证 RuleEvaluator 返回的 nodeId 能还原成真实节点。
 */
internal class RuleNodeHandles {
    private val ids = IdentityHashMap<AccessibilityNodeInfo, Int>()
    private val nodes = HashMap<Int, AccessibilityNodeInfo>()
    private var nextId = 1

    fun wrap(info: AccessibilityNodeInfo): RuleNode = AndroidRuleNode(info, this)

    fun idOf(info: AccessibilityNodeInfo): Int {
        ids[info]?.let { return it }
        val id = nextId++
        ids[info] = id
        nodes[id] = info
        return id
    }

    fun node(id: Int): AccessibilityNodeInfo? = nodes[id]
}

/** AccessibilityNodeInfo → RuleNode 的懒适配器，属性只在判据真正读取时访问。 */
private class AndroidRuleNode(
    private val info: AccessibilityNodeInfo,
    private val handles: RuleNodeHandles,
) : RuleNode {
    override val nodeId: Int = handles.idOf(info)
    override val text: String get() = safeRead("") { info.text?.toString().orEmpty() }
    override val contentDescription: String get() = safeRead("") { info.contentDescription?.toString().orEmpty() }
    override val viewId: String? get() = safeRead(null) { info.viewIdResourceName }
    override val className: String? get() = safeRead(null) { info.className?.toString() }
    override val isClickable: Boolean get() = safeRead(false) { info.isClickable }
    override val isEnabled: Boolean get() = safeRead(false) { info.isEnabled }
    override val isEditable: Boolean get() = safeRead(false) { info.isEditable }
    override val isScrollable: Boolean get() = safeRead(false) { info.isScrollable }
    override val isCheckable: Boolean get() = safeRead(false) { info.isCheckable }
    override val isSelected: Boolean get() = safeRead(false) { info.isSelected }
    override val isFocused: Boolean get() = safeRead(false) { info.isFocused }
    override val parent: RuleNode?
        get() = runCatching { info.parent }.getOrNull()?.let { handles.wrap(it) }

    override fun bounds(): RuleBounds? = runCatching {
        val rect = Rect()
        info.getBoundsInScreen(rect)
        RuleBounds(rect.left, rect.top, rect.right, rect.bottom)
    }.getOrNull()

    private fun <T> safeRead(fallback: T, read: () -> T): T =
        try { read() } catch (_: Throwable) { fallback }
}
