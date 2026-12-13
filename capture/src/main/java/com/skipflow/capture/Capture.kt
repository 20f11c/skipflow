package com.skipflow.capture

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 节点树快照与落盘。
 *
 * 输出格式：JSONL（一行一个快照），方便 `grep` / `jq` / 直接读。
 * 位置：`Download/DSH-Go/capture/nodes-YYYY-MM-DD.jsonl`（公共下载目录）。
 * 这个目录不需要「所有文件访问」权限，ADB 和本机 shell 都能读。
 */
object Capture {

    /** 一次快照的结果：id 用来和标注文件关联，nodes 是抓到多少节点。 */
    data class Snapshot(val id: String, val nodes: Int)

    /**
     * 单次快照的节点上限。
     *
     * 实测抖音信息流一屏 100–170 个有效节点，1600 已经是很宽松的上限；
     * 设上限是为了防止个别页面（长列表、超大 WebView）把遍历拖到几秒以上，
     * 那正是 ANR 的来源。到顶就收手，采到的数据照样能用于找特征。
     */
    private const val MAX_NODES = 1600

    /** 同一毫秒内多次抓取时用来区分 id。 */
    private var seq = 0

    private fun dayName(prefix: String): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return "$prefix-$day.jsonl"
    }

    fun nodesFile(): String = dayName("nodes")

    /**
     * 一个节点精简后的字段。层级用 depth 表示，不用嵌套 —— 扁平更好 grep。
     *
     * 完全空白的节点只保留「可点 / 可滚」的，因为要的是结构信息；
     * 纯装饰节点会占据大量行数却没有分析价值。
     */
    private fun nodeToJson(node: AccessibilityNodeInfo, depth: Int): JSONObject? {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (text.isBlank() && desc.isBlank() && !node.isClickable && !node.isScrollable) return null

        return JSONObject().apply {
            put("d", depth)
            put("cls", node.className?.toString()?.substringAfterLast('.') ?: "")
            if (node.viewIdResourceName != null) put("id", node.viewIdResourceName)
            if (text.isNotBlank()) put("t", text)
            if (desc.isNotBlank()) put("cd", desc)
            put("b", JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom)))
            if (node.isClickable) put("c", true)
            if (node.isScrollable) put("s", true)
            if (node.isEditable) put("e", true)
            if (!node.isEnabled) put("dis", true)
        }
    }

    /**
     * 迭代遍历节点树（不用递归）。
     *
     * 为什么改成迭代：抖音的树深度能到 30+ 层、节点 160+，递归版本在
     * 更复杂的页面上有栈溢出风险；而且迭代能随时看 [MAX_NODES] 提前收手。
     *
     * 还加了 [MAX_NODES] 上限：采集是为了分析，超过这个量级再多也只是
     * 让文件更大、遍历更久，对找特征没有帮助。
     */
    private fun walk(root: AccessibilityNodeInfo, out: MutableList<JSONObject>) {
        // 栈里放 (节点, 深度)；节点句柄由本函数负责回收
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.addLast(root to 0)
        while (stack.isNotEmpty()) {
            if (out.size >= MAX_NODES) break
            val (node, depth) = stack.removeLast()
            try {
                nodeToJson(node, depth)?.let { out.add(it) }
                if (out.size >= MAX_NODES) break
                // 逆序压栈，弹出时保持文档顺序
                for (i in node.childCount - 1 downTo 0) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    stack.addLast(child to depth + 1)
                }
            } finally {
                // root 由调用方回收；其余节点在这里回收
                if (node !== root) {
                    @Suppress("DEPRECATION")
                    runCatching { node.recycle() }
                }
            }
        }
        // 提前收手时栈里可能还有没处理的节点，一并回收
        while (stack.isNotEmpty()) {
            val (node, _) = stack.removeLast()
            if (node !== root) {
                @Suppress("DEPRECATION")
                runCatching { node.recycle() }
            }
        }
    }

    /**
     * 抓一次快照并落盘。
     *
     * @return 快照信息；null 表示没有任何可用内容（不写文件）
     */
    fun snapshot(
        ctx: Context,
        roots: List<AccessibilityNodeInfo>,
        fgPkg: String,
        frameW: Int,
        frameH: Int,
        note: String = "",
    ): Snapshot? {
        val nodes = ArrayList<JSONObject>(256)
        for (root in roots) {
            if (nodes.size >= MAX_NODES) break
            walk(root, nodes)
        }
        if (nodes.isEmpty()) return null

        val now = System.currentTimeMillis()
        // 唯一 id：标注文件靠它关联到具体快照
        val id = "s" + now.toString(36) + "-" + (seq++)
        val obj = JSONObject().apply {
            put("id", id)
            put("ts", now)
            put("pkg", fgPkg)
            put("w", frameW)
            put("h", frameH)
            put("n", nodes.size)
            if (note.isNotBlank()) put("note", note)
            put("nodes", JSONArray(nodes))
        }
        Jsonl.append(ctx, nodesFile(), obj.toString() + "\n")
        return Snapshot(id, nodes.size)
    }

    /**
     * 空树也写一条。
     *
     * 为什么：在直播间这类页面，节点树可能真的读不出来。这时候如果什么都不写，
     * 用户那一下标注就白点了，而且我们事后无法知道「哪一屏读不到」。
     * 写一条 n=0 的快照，等于把这次失败变成可分析的数据。
     */
    fun emptySnapshot(ctx: Context, fgPkg: String, frameW: Int, frameH: Int, note: String): Snapshot {
        val now = System.currentTimeMillis()
        val id = "e" + now.toString(36) + "-" + (seq++)
        val obj = JSONObject().apply {
            put("id", id)
            put("ts", now)
            put("pkg", fgPkg)
            put("w", frameW)
            put("h", frameH)
            put("n", 0)
            put("empty", true)
            if (note.isNotBlank()) put("note", note)
            put("nodes", JSONArray())
        }
        Jsonl.append(ctx, nodesFile(), obj.toString() + "\n")
        return Snapshot(id, 0)
    }

    /**
     * 当天数据超过这个大小就停止自动采集。
     *
     * 实测 18 分钟产生 15MB，重度使用一天能到几个 GB —— 会直接撑爆手机存储，
     * 而且用户往往意识不到。到上限后只停「自动采集」，手动标记仍然可用
     * （那是用户主动的一次操作，不应该被限额挡掉）。
     */
    private const val DAILY_LIMIT_BYTES = 80L * 1024 * 1024

    /** 上限检查的缓存（查询 MediaStore 有开销，不必每次采集都查）。 */
    @Volatile private var limitCheckedAt = 0L
    @Volatile private var limitExceeded = false

    /** 当天文件是否已超过上限；每 60 秒才真正查一次。 */
    fun overDailyLimit(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - limitCheckedAt < 60_000L) return limitExceeded
        limitCheckedAt = now
        limitExceeded = Jsonl.sizeOf(ctx, nodesFile()) > DAILY_LIMIT_BYTES
        return limitExceeded
    }

    /** 当天快照数（行数）与字节数。 */
    fun stats(ctx: Context): Pair<Int, Long> = runCatching {
        Jsonl.countLines(ctx, nodesFile()) to Jsonl.sizeOf(ctx, nodesFile())
    }.getOrDefault(0 to 0L)

    fun clear(ctx: Context) {
        Jsonl.deleteAll(ctx, nodesFile())
    }
}
