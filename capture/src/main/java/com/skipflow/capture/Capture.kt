package com.skipflow.capture

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Snapshot V2 writer. Nodes retain their real preorder parent relationships, including multiple roots. */
object Capture {
    data class Snapshot(val id: String, val nodes: Int)
    private const val MAX_NODES = 1600
    private const val DAILY_LIMIT_BYTES = 80L * 1024 * 1024
    @Volatile private var limitCheckedAt = 0L
    @Volatile private var limitExceeded = false

    fun nodesFile(): String = "nodes-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.jsonl"

    private fun redact(value: String): String = value
        .replace(Regex("(?<!\\d)(?:\\+?\\d[ -]?){7,15}(?!\\d)"), "[REDACTED_PHONE]")
        .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "[REDACTED_EMAIL]")

    private fun walk(roots: List<AccessibilityNodeInfo>): Pair<JSONArray, JSONArray> {
        data class Entry(val node: AccessibilityNodeInfo, val depth: Int, val parent: Int, val rootOrdinal: Int)
        val stack = ArrayDeque<Entry>()
        for (rootIndex in roots.indices.reversed()) stack.addLast(Entry(roots[rootIndex], 0, -1, rootIndex))
        val nodes = JSONArray()
        val rootIds = JSONArray()
        while (stack.isNotEmpty() && nodes.length() < MAX_NODES) {
            val (node, depth, parent, rootOrdinal) = stack.removeLast()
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
                    put("v", runCatching { node.isVisibleToUser }.getOrNull() ?: JSONObject.NULL)
                    put("f", runCatching { node.isFocusable }.getOrNull() ?: JSONObject.NULL)
                    put("sel", runCatching { node.isSelected }.getOrNull() ?: JSONObject.NULL)
                    put("chk", runCatching { node.isCheckable }.getOrNull() ?: JSONObject.NULL)
                    put("checked", runCatching { node.isChecked }.getOrNull() ?: JSONObject.NULL)
                    put("focus", runCatching { node.isFocused }.getOrNull() ?: JSONObject.NULL)
                })
                for (childIndex in (runCatching { node.childCount }.getOrDefault(0) - 1) downTo 0) {
                    runCatching { node.getChild(childIndex) }.getOrNull()?.let {
                        stack.addLast(Entry(it, depth + 1, index, rootOrdinal))
                    }
                }
            } finally {
                if (roots.none { it === node }) {
                    @Suppress("DEPRECATION")
                    runCatching { node.recycle() }
                }
            }
        }
        while (stack.isNotEmpty()) {
            val item = stack.removeLast()
            if (roots.none { it === item.node }) {
                @Suppress("DEPRECATION")
                runCatching { item.node.recycle() }
            }
        }
        return nodes to rootIds
    }

    fun snapshot(ctx: Context, roots: List<AccessibilityNodeInfo>, fgPkg: String, frameW: Int, frameH: Int,
                 sceneId: String, seq: Long, source: String, eventType: String? = null): Snapshot? {
        if (!CollectorPolicy.allows(ctx, fgPkg) || roots.isEmpty()) return null
        // Fail closed if any candidate root belongs to a different package.
        if (roots.any { runCatching { it.packageName?.toString() }.getOrNull() != fgPkg }) return null
        val (nodes, rootIds) = walk(roots)
        if (nodes.length() == 0) return null
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val obj = JSONObject().apply {
            put("schemaVersion", 2); put("id", id); put("sceneId", sceneId); put("seq", seq)
            put("ts", now); put("elapsedMs", SystemClock.elapsedRealtime()); put("pkg", fgPkg)
            put("w", frameW); put("h", frameH); put("n", nodes.length())
            put("source", source); put("eventType", eventType ?: JSONObject.NULL)
            put("roots", rootIds); put("nodes", nodes)
        }
        Jsonl.append(ctx, nodesFile(), obj.toString() + "\n")
        return Snapshot(id, nodes.length())
    }

    fun overDailyLimit(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - limitCheckedAt < 60_000L) return limitExceeded
        limitCheckedAt = now
        limitExceeded = Jsonl.sizeOf(ctx, nodesFile()) > DAILY_LIMIT_BYTES
        return limitExceeded
    }
    fun stats(ctx: Context): Pair<Int, Long> = runCatching { Jsonl.countLines(ctx, nodesFile()) to Jsonl.sizeOf(ctx, nodesFile()) }.getOrDefault(0 to 0L)
    fun clear(ctx: Context) = Jsonl.deleteAll(ctx, nodesFile())
}
