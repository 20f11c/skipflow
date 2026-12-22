package com.skipflow.capture

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

/** 极简节点树读取：只遍历并生成 JSON，不落盘、不写标签、不做规则判断。 */
object Capture {

    private const val MAX_NODES = 1600
    const val MANUAL_READ_BUDGET_MS = 20_000L

    data class Draft(
        val nodes: JSONArray,
        val roots: JSONArray,
    )

    data class WalkResult(
        val nodes: JSONArray,
        val roots: JSONArray,
        val cancelled: Boolean,
    )

    private fun redact(value: String): String = value
        .replace(Regex("(?<!\\d)(?:\\+?\\d[ -]?){7,15}(?!\\d)"), "[REDACTED_PHONE]")
        .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "[REDACTED_EMAIL]")

    private fun walk(
        roots: List<AccessibilityNodeInfo>,
        cancelled: () -> Boolean,
        deadlineElapsedMs: Long,
    ): WalkResult {
        data class Entry(val node: AccessibilityNodeInfo, val depth: Int, val parent: Int)
        val stack = ArrayDeque<Entry>()
        for (rootIndex in roots.indices.reversed()) stack.addLast(Entry(roots[rootIndex], 0, -1))
        val nodes = JSONArray()
        val rootIds = JSONArray()
        while (stack.isNotEmpty() && nodes.length() < MAX_NODES) {
            if (cancelled() || SystemClock.elapsedRealtime() > deadlineElapsedMs) break
            val (node, depth, parent) = stack.removeLast()
            val index = nodes.length()
            if (parent < 0) rootIds.put(index)
            try {
                val bounds = Rect()
                runCatching { node.getBoundsInScreen(bounds) }
                nodes.put(JSONObject().apply {
                    put("i", index); put("p", parent); put("d", depth)
                    put("cls", runCatching { node.className?.toString() }.getOrNull().orEmpty())
                    put("id", runCatching { node.viewIdResourceName }.getOrNull().orEmpty())
                    put("t", redact(runCatching { node.text?.toString() }.getOrNull().orEmpty()))
                    put("cd", redact(runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty()))
                    put("b", JSONArray(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)))
                    put("c", runCatching { node.isClickable }.getOrNull() ?: JSONObject.NULL)
                    put("s", runCatching { node.isScrollable }.getOrNull() ?: JSONObject.NULL)
                    val isEnabled = runCatching { node.isEnabled }.getOrNull()
                    put("dis", isEnabled?.not() ?: JSONObject.NULL)
                    put("editable", runCatching { node.isEditable }.getOrNull() ?: JSONObject.NULL)
                    put("v", runCatching { node.isVisibleToUser }.getOrNull() ?: JSONObject.NULL)
                    put("f", runCatching { node.isFocusable }.getOrNull() ?: JSONObject.NULL)
                    put("sel", runCatching { node.isSelected }.getOrNull() ?: JSONObject.NULL)
                    put("chk", runCatching { node.isCheckable }.getOrNull() ?: JSONObject.NULL)
                    put("checked", runCatching { node.isChecked }.getOrNull() ?: JSONObject.NULL)
                    put("focus", runCatching { node.isFocused }.getOrNull() ?: JSONObject.NULL)
                })
                for (childIndex in (runCatching { node.childCount }.getOrDefault(0) - 1) downTo 0) {
                    runCatching { node.getChild(childIndex) }.getOrNull()?.let {
                        stack.addLast(Entry(it, depth + 1, index))
                    }
                }
            } finally {
                if (roots.none { it === node }) {
                    @Suppress("DEPRECATION")
                    runCatching { node.recycle() }
                }
            }
        }
        val aborted = cancelled() || SystemClock.elapsedRealtime() > deadlineElapsedMs
        while (stack.isNotEmpty()) {
            val item = stack.removeLast()
            if (roots.none { it === item.node }) {
                @Suppress("DEPRECATION")
                runCatching { item.node.recycle() }
            }
        }
        return WalkResult(nodes, rootIds, aborted)
    }

    fun buildDraft(
        roots: List<AccessibilityNodeInfo>,
        cancelled: () -> Boolean = { false },
        deadlineElapsedMs: Long = SystemClock.elapsedRealtime() + MANUAL_READ_BUDGET_MS,
    ): Draft? {
        if (roots.isEmpty()) return null
        val walked = walk(roots, cancelled, deadlineElapsedMs)
        if (walked.cancelled || walked.nodes.length() == 0) return null
        return Draft(walked.nodes, walked.roots)
    }
}
