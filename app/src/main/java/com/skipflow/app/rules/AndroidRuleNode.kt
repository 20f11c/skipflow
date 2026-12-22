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
    private val wrappers = IdentityHashMap<AccessibilityNodeInfo, AndroidRuleNode>()
    private var nextId = 1
    /** 复用临时 Rect，避免单次扫描内为每个节点的 bounds() 反复分配。 */
    private val scratchRect = Rect()

    fun wrap(info: AccessibilityNodeInfo): RuleNode =
        wrappers[info] ?: AndroidRuleNode(info, this).also { wrappers[info] = it }

    fun idOf(info: AccessibilityNodeInfo): Int {
        ids[info]?.let { return it }
        val id = nextId++
        ids[info] = id
        nodes[id] = info
        return id
    }

    fun node(id: Int): AccessibilityNodeInfo? = nodes[id]

    fun boundsOf(info: AccessibilityNodeInfo): RuleBounds? = runCatching {
        scratchRect.setEmpty()
        info.getBoundsInScreen(scratchRect)
        RuleBounds(scratchRect.left, scratchRect.top, scratchRect.right, scratchRect.bottom)
    }.getOrNull()
}

/**
 * 一次扫描的惰性节点视图。
 *
 * 规则判据只用到 `size`（minNodes）或 `pageText` 时不会构造任何 [RuleNode]；
 * 只有真正的节点型判据遍历到某个下标时，才按需创建并缓存包装对象。
 */
internal class LazyRuleNodes(
    private val raw: List<AccessibilityNodeInfo>,
) : java.util.AbstractList<RuleNode>() {
    private var handlesCache: RuleNodeHandles? = null

    private fun handles(): RuleNodeHandles =
        handlesCache ?: RuleNodeHandles().also { handlesCache = it }

    override val size: Int get() = raw.size
    override fun get(index: Int): RuleNode = handles().wrap(raw[index])

    /** 只在 clickText 命中后调用；没有节点型规则时 handles 仍为 null。 */
    fun clickNode(nodeId: Int): AccessibilityNodeInfo? = handlesCache?.node(nodeId)
}

/** AccessibilityNodeInfo → RuleNode 的懒适配器，属性只在判据真正读取时访问。 */
private class AndroidRuleNode(
    private val info: AccessibilityNodeInfo,
    private val handles: RuleNodeHandles,
) : RuleNode {
    override val nodeId: Int = handles.idOf(info)

    private var textCache: String? = null
    private var contentDescriptionCache: String? = null
    private var viewIdLoaded = false
    private var viewIdCache: String? = null
    private var classNameLoaded = false
    private var classNameCache: String? = null
    private var clickableLoaded = false
    private var clickableCache = false
    private var enabledLoaded = false
    private var enabledCache = false
    private var editableLoaded = false
    private var editableCache = false
    private var scrollableLoaded = false
    private var scrollableCache = false
    private var checkableLoaded = false
    private var checkableCache = false
    private var selectedLoaded = false
    private var selectedCache = false
    private var focusedLoaded = false
    private var focusedCache = false
    private var parentLoaded = false
    private var parentCache: RuleNode? = null
    private var boundsLoaded = false
    private var boundsCache: RuleBounds? = null

    override val text: String
        get() = textCache ?: safeRead("") { info.text?.toString().orEmpty() }.also { textCache = it }
    override val contentDescription: String
        get() = contentDescriptionCache
            ?: safeRead("") { info.contentDescription?.toString().orEmpty() }.also {
                contentDescriptionCache = it
            }
    override val viewId: String?
        get() {
            if (!viewIdLoaded) {
                viewIdCache = safeRead(null) { info.viewIdResourceName }
                viewIdLoaded = true
            }
            return viewIdCache
        }
    override val className: String?
        get() {
            if (!classNameLoaded) {
                classNameCache = safeRead(null) { info.className?.toString() }
                classNameLoaded = true
            }
            return classNameCache
        }
    override val isClickable: Boolean
        get() {
            if (!clickableLoaded) {
                clickableCache = safeRead(false) { info.isClickable }
                clickableLoaded = true
            }
            return clickableCache
        }
    override val isEnabled: Boolean
        get() {
            if (!enabledLoaded) {
                enabledCache = safeRead(false) { info.isEnabled }
                enabledLoaded = true
            }
            return enabledCache
        }
    override val isEditable: Boolean
        get() {
            if (!editableLoaded) {
                editableCache = safeRead(false) { info.isEditable }
                editableLoaded = true
            }
            return editableCache
        }
    override val isScrollable: Boolean
        get() {
            if (!scrollableLoaded) {
                scrollableCache = safeRead(false) { info.isScrollable }
                scrollableLoaded = true
            }
            return scrollableCache
        }
    override val isCheckable: Boolean
        get() {
            if (!checkableLoaded) {
                checkableCache = safeRead(false) { info.isCheckable }
                checkableLoaded = true
            }
            return checkableCache
        }
    override val isSelected: Boolean
        get() {
            if (!selectedLoaded) {
                selectedCache = safeRead(false) { info.isSelected }
                selectedLoaded = true
            }
            return selectedCache
        }
    override val isFocused: Boolean
        get() {
            if (!focusedLoaded) {
                focusedCache = safeRead(false) { info.isFocused }
                focusedLoaded = true
            }
            return focusedCache
        }
    override val parent: RuleNode?
        get() {
            if (!parentLoaded) {
                parentCache = runCatching { info.parent }.getOrNull()?.let { handles.wrap(it) }
                parentLoaded = true
            }
            return parentCache
        }

    override fun bounds(): RuleBounds? {
        if (!boundsLoaded) {
            boundsCache = handles.boundsOf(info)
            boundsLoaded = true
        }
        return boundsCache
    }

    private fun <T> safeRead(fallback: T, read: () -> T): T =
        try { read() } catch (_: Throwable) { fallback }
}
