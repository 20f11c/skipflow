package com.skipflow.capture

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Snapshot V4 构建与落盘（兼容 V3.1 的 schemaVersion=3 对象）。
 *
 * 采集只记录当前界面事实：节点树、根节点真实关系、窗口 ID 和内容会话引用。
 * 节点数组保持真实前序父子关系，多窗口/多根不伪造 virtual root。
 * V4 变化检测元数据以可选字段追加，不改变已有 V3 节点与标签语义。
 */
object Capture {
    /** 对象结构仍为 V3 兼容格式；V4 运行时能力通过 collectorProtocolVersion 标识。 */
    const val SCHEMA_VERSION = 3
    const val COLLECTOR_PROTOCOL_VERSION = 4
    const val COLLECTOR_VERSION = "1.3.4"
    const val SNAPSHOT_POLICY_VERSION = SnapshotPolicy.VERSION
    private const val MAX_NODES = 1600
    private const val DAILY_LIMIT_BYTES = 80L * 1024 * 1024
    /** 手动即时采集读取预算：需留出 Snapshot+Label 写盘时间，且不能超过悬浮窗反馈期限。 */
    const val MANUAL_READ_BUDGET_MS = 12_000L

    @Volatile private var limitCheckedAt = 0L
    @Volatile private var limitExceeded = false

    data class Snapshot(
        val id: String,
        val nodes: Int,
        val ts: Long = System.currentTimeMillis(),
        val seq: Long = 0L,
    )

    /**
     * 还没落盘的 Snapshot 草稿。
     * 调度器先用 [signature] 判断“是否值得保存”，通过后才调用 [save] 分配 seq 并写入。
     */
    data class Draft(
        val id: String,
        val nodes: JSONArray,
        val roots: JSONArray,
        val signature: String,
        val stableTexts: Set<String>,
        val view: ChangeView,
    )

    private val timeRegex = Regex("\\d{1,2}:\\d{2}(?::\\d{2})?")
    private val percentRegex = Regex("\\d+(?:\\.\\d+)?\\s*%")
    private val durationRegex = Regex("\\d+\\s*(?:秒|分钟|小时|s|sec|min)")
    private val fractionRegex = Regex("\\d+\\s*/\\s*\\d+")
    private val countRegex = Regex("^[\\d.,+万千kKwW亿eE\\-]+$")
    private val chromeWords = setOf(
        "关注", "点赞", "评论", "收藏", "分享", "转发", "发送", "返回",
        "首页", "消息", "我", "更多", "搜索", "取消", "确定", "保存",
    )
    private val volatileIdHints = listOf(
        "progress", "time", "duration", "seek", "count", "like", "comment",
        "share", "follow", "play_time", "elapsed",
    )
    /**
     * V3 使用新文件名，避免把 V3 记录写进旧 V2 的 nodes-/scenes-/labels- 文件、
     * 造成两种 schema 语义在同一文件里静默混合。旧数据保留原样，由显式迁移器处理。
     */
    fun nodesFile(): String = "snapshots-${dayStamp()}.jsonl"
    fun scenesFile(): String = "scenes-v3-${dayStamp()}.jsonl"
    fun contentSessionsFile(): String = "content-sessions-${dayStamp()}.jsonl"
    fun metricsFile(): String = "metrics-${dayStamp()}.jsonl"

    fun dayStamp(at: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(at))

    fun nodesFileFor(at: Long): String = "snapshots-${dayStamp(at)}.jsonl"

    fun scenesFileFor(at: Long): String = "scenes-v3-${dayStamp(at)}.jsonl"

    private fun sha256(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** ContentSession 指纹算法版本 + 内容；不是广告概率，也不含未脱敏的额外信息。 */
    fun contentFingerprint(stableTexts: Set<String>): String {
        val sorted = stableTexts.sorted().joinToString("\u001f")
        return sha256("$sorted")
    }

    private fun redact(value: String): String = value
        .replace(Regex("(?<!\\d)(?:\\+?\\d[ -]?){7,15}(?!\\d)"), "[REDACTED_PHONE]")
        .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "[REDACTED_EMAIL]")

    /** 把容易随时间变化的文本归一化；这只是去重/内容检测特征，不修改落盘的原始节点文本。 */
    private fun normalizeText(value: String): String {
        var s = value.trim()
        if (s.isEmpty()) return ""
        s = s.replace(timeRegex, " ")
        s = s.replace(percentRegex, " ")
        s = s.replace(durationRegex, " ")
        s = s.replace(fractionRegex, " ")
        s = s.replace(Regex("\\s+"), " ").trim()
        if (s.isEmpty() || countRegex.matches(s)) return ""
        if (s.length < 2) return ""
        return s
    }

    private fun isVolatileNode(node: JSONObject): Boolean {
        val id = node.optString("id").lowercase(Locale.ROOT)
        if (id.isBlank()) return false
        val tail = id.substringAfterLast('/')
        // 只用资源 ID 的尾部词判断易变控件，避免 "account" 误含 "count" 之类的误伤。
        return volatileIdHints.any { hint ->
            tail == hint || tail.endsWith("_$hint") || tail.startsWith("${hint}_") ||
                (tail.endsWith(hint) && hint.length >= 6)
        }
    }

    /**
     * 音源/原声归属是当前 BGM 的展示元数据，不是页面状态或广告判据。
     * 这类节点变化不应触发新快照；原始节点仍完整写入 Snapshot 供离线分析。
     * 匹配完整读屏文案「音乐，…，按钮」，避免误伤正文恰好以「音乐」开头的节点。
     */
    private fun isTransientAudioNode(node: JSONObject): Boolean {
        val cd = node.optString("cd").trim()
        val text = node.optString("t").trim()
        fun audioLabel(value: String): Boolean =
            (value.startsWith("音乐，") || value.startsWith("音乐,")) && value.endsWith("按钮")
        return audioLabel(cd) || audioLabel(text)
    }

    private fun stableTextOf(node: JSONObject): String {
        if (isVolatileNode(node) || isTransientAudioNode(node)) return ""
        val raw = buildString {
            append(node.optString("t"))
            val cd = node.optString("cd")
            if (cd.isNotBlank() && cd != node.optString("t")) {
                if (isNotEmpty()) append(' ')
                append(cd)
            }
        }
        val normalized = normalizeText(raw)
        if (normalized.isBlank() || normalized in chromeWords) return ""
        return normalized
    }

    private fun stableTexts(nodes: JSONArray): Set<String> {
        val out = LinkedHashSet<String>()
        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            val text = stableTextOf(node)
            if (text.isNotBlank()) out.add(text)
            if (out.size >= 32) break
        }
        return out
    }

    /**
     * V4 分层规范化视图（Signature v4：只看可见节点，排除音源展示节点和坐标抖动）。
     * 只用于比较与哈希；原始节点 JSON 及文本不做改写。
     */
    fun buildChangeView(nodes: JSONArray): ChangeView {
        val structuralRows = ArrayList<String>(nodes.length())
        val semanticRows = ArrayList<String>(nodes.length())
        val dynamicRows = ArrayList<String>(nodes.length())
        val rawRows = ArrayList<String>(nodes.length())
        val texts = LinkedHashSet<String>()
        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            // 音源节点完全不进入比较视图：出现/消失/换歌都不改变任何一层签名；
            // 原始节点仍写在 Snapshot.nodes 里，离线分析不受影响。
            if (isTransientAudioNode(node)) {
                continue
            }
            // 预加载/离屏节点（v=false）属于信息流缓存，不是用户看到的页面状态。
            // 它们大量存在，且会随预加载和控件复用以不同顺序出现；计入变化会
            // 让同屏内容不断保存。原始节点仍保留在 Snapshot.nodes 里。
            if (!node.optBoolean("v", false)) continue
            val index = node.optInt("i")
            // 结构层：真实父子关系、节点类型与可操作状态；不编造跨窗口连接。
            // 坐标（bounds）不参与签名：动画、进度条与控件重用会让整棵子树
            // 抖动几像素，但用户看到的内容没有变化。位置变化不影响广告判断。
            structuralRows.add(
                listOf(
                    "i=$index",
                    "p=${node.optInt("p")}",
                    "d=${node.optInt("d")}",
                    "cls=${node.optString("cls")}",
                    "c=${node.optBoolean("c", false)}",
                    "s=${node.optBoolean("s", false)}",
                ).joinToString("|")
            )
            val stableText = stableTextOf(node)
            if (stableText.isNotBlank()) texts.add(stableText)
            // 语义层：稳定文本、资源 ID、可见性/可操作状态和选中状态。
            semanticRows.add(
                listOf(
                    "id=${node.optString("id")}",
                    "t=$stableText",
                    "dis=${node.optBoolean("dis", false)}",
                    "v=${node.optBoolean("v", false)}",
                    "f=${node.optBoolean("f", false)}",
                    "sel=${node.optBoolean("sel", false)}",
                    "chk=${node.optBoolean("chk", false)}",
                    "checked=${node.optBoolean("checked", false)}",
                    "focus=${node.optBoolean("focus", false)}",
                ).joinToString("|")
            )
            // 动态层：只有原始文本/描述与稳定文本不同（时间、进度、计数等）才进入。
            val rawText = node.optString("t")
            val rawCd = node.optString("cd")
            val rawTextKey = normalizeText(buildString {
                if (rawText.isNotBlank()) append(rawText)
                if (rawCd.isNotBlank()) {
                    if (isNotEmpty()) append(' ')
                    append(rawCd)
                }
            })
            val dynamicText = if (rawCd != rawText || rawTextKey != stableText) rawTextKey else ""
            if (dynamicText.isNotBlank()) {
                dynamicRows.add("i=${node.optInt("i")}|raw=$dynamicText")
            }
            rawRows.add(
                listOf(
                    node.optInt("i").toString(),
                    node.optString("t"),
                    node.optString("cd"),
                ).joinToString("|")
            )
        }
        return ChangeView(
            structuralRows = structuralRows,
            semanticRows = semanticRows,
            dynamicRows = dynamicRows,
            rawRows = rawRows,
            stableTexts = texts,
            structuralSignature = sha256("structure-v4\n" + structuralRows.joinToString("\n")),
            semanticSignature = sha256("semantic-v4\n" + semanticRows.joinToString("\n")),
            dynamicSignature = sha256("dynamic-v4\n" + dynamicRows.joinToString("\n")),
            signatureVersion = ChangeDetector.SIGNATURE_VERSION,
        )
    }

    /** 兼容旧调用：保留一个组合签名，供外部诊断或旧数据比对。 */
    fun stableSignature(nodes: JSONArray): String {
        val view = buildChangeView(nodes)
        return sha256(view.structuralSignature + ":" + view.semanticSignature + ":" + view.semanticSignature)
    }

    data class WalkResult(
        val nodes: JSONArray,
        val roots: JSONArray,
        val cancelled: Boolean,
    )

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
            if (cancelled() || SystemClock.elapsedRealtime() > deadlineElapsedMs) {
                break
            }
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
        val timedOut = SystemClock.elapsedRealtime() > deadlineElapsedMs
        // 一旦取消/超时，节点前缀不是完整页面，不能当作有效快照交付。
        val aborted = cancelled() || timedOut
        while (stack.isNotEmpty()) {
            val item = stack.removeLast()
            if (roots.none { it === item.node }) {
                @Suppress("DEPRECATION")
                runCatching { item.node.recycle() }
            }
        }
        return WalkResult(nodes, rootIds, aborted)
    }

    /**
     * 读取并规范化当前节点树，但还不落盘。
     * 任一根节点归属不明确、或白名单在读取过程中变化，都 fail-closed 返回 null。
     */
    fun buildDraft(
        ctx: Context,
        roots: List<AccessibilityNodeInfo>,
        fgPkg: String,
        cancelled: () -> Boolean = { false },
        deadlineElapsedMs: Long = SystemClock.elapsedRealtime() + MANUAL_READ_BUDGET_MS,
    ): Draft? {
        if (!CollectorPolicy.allows(ctx, fgPkg) || roots.isEmpty()) return null
        // 任意候选根节点归属不一致就拒绝整份快照，不能把不同包名的节点拼在一起。
        if (roots.any { runCatching { it.packageName?.toString() }.getOrNull() != fgPkg }) return null
        val walked = walk(roots, cancelled, deadlineElapsedMs)
        if (walked.cancelled) return null
        val nodes = walked.nodes
        if (nodes.length() == 0) return null
        val view = buildChangeView(nodes)
        return Draft(
            id = UUID.randomUUID().toString(),
            nodes = nodes,
            roots = walked.roots,
            signature = view.semanticSignature,
            stableTexts = view.stableTexts,
            view = view,
        )
    }

    /** 写入一份已通过变化判断的 Snapshot V3。写入失败返回 null，调用方不得推进 seq/标注。 */
    fun save(
        ctx: Context,
        draft: Draft,
        fgPkg: String,
        frameW: Int,
        frameH: Int,
        sceneId: String,
        seq: Long,
        source: String,
        eventType: String? = null,
        windowId: Int? = null,
        contentId: String? = null,
        captureReason: String? = null,
        change: ChangeResult? = null,
        signatureVersion: String = ChangeDetector.SIGNATURE_VERSION,
        snapshotPolicyVersion: String = SNAPSHOT_POLICY_VERSION,
    ): Snapshot? {
        if (!CollectorPolicy.allows(ctx, fgPkg)) return null
        // 每日 80MB 上限必须在写入路径生效，而不只是 UI 显示。
        // 原来 overDailyLimit 只在 MainActivity 查询，服务仍持续写入，
        // 界面却提示「采集已暂停」——文案与行为相反（Kimi优化方案 阶段A）。
        // 这里用实时大小判断（不走 UI 的 60s 缓存），保证 fail-closed。
        if (isDailyLimitReached(ctx)) return null
        val now = System.currentTimeMillis()
        val obj = JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            // V4 运行时元数据使用可选字段，旧读取方可忽略；不改写 V3 节点/ID 语义。
            put("collectorProtocolVersion", COLLECTOR_PROTOCOL_VERSION)
            put("collectorVersion", COLLECTOR_VERSION)
            put("captureReason", captureReason ?: JSONObject.NULL)
            put("changeFlags", JSONArray((change?.flags ?: emptySet()).map { it }))
            put("baselineSnapshotId", change?.baselineSnapshotId ?: JSONObject.NULL)
            put("signatureVersion", signatureVersion)
            put("snapshotPolicyVersion", snapshotPolicyVersion)
            put("id", draft.id)
            put("sceneId", sceneId)
            put("seq", seq)
            put("ts", now)
            put("elapsedMs", SystemClock.elapsedRealtime())
            put("pkg", fgPkg)
            put("w", frameW); put("h", frameH)
            put("n", draft.nodes.length())
            put("source", source)
            put("eventType", eventType ?: JSONObject.NULL)
            put("windowId", windowId ?: JSONObject.NULL)
            put("contentId", contentId ?: JSONObject.NULL)
            put("roots", draft.roots)
            put("nodes", draft.nodes)
        }
        if (!Jsonl.append(ctx, nodesFile(), obj.toString() + "\n")) return null
        return Snapshot(draft.id, draft.nodes.length(), now, seq)
    }

    /** 兼容旧调用：构建并立即写入。 */
    fun snapshot(
        ctx: Context,
        roots: List<AccessibilityNodeInfo>,
        fgPkg: String,
        frameW: Int,
        frameH: Int,
        sceneId: String,
        seq: Long,
        source: String,
        eventType: String? = null,
        windowId: Int? = null,
        contentId: String? = null,
        captureReason: String? = null,
        change: ChangeResult? = null,
    ): Snapshot? {
        val draft = buildDraft(ctx, roots, fgPkg) ?: return null
        return save(ctx, draft, fgPkg, frameW, frameH, sceneId, seq, source, eventType, windowId, contentId, captureReason, change)
    }

    /** UI 展示用：带 60 秒缓存，避免每 10 秒扫全量 jsonl 时反复读盘。 */
    fun overDailyLimit(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - limitCheckedAt < 60_000L) return limitExceeded
        limitCheckedAt = now
        limitExceeded = isDailyLimitReached(ctx)
        return limitExceeded
    }

    /** 写入路径用：实时读取当日快照大小，fail-closed，不走 UI 缓存。 */
    private fun isDailyLimitReached(ctx: Context): Boolean =
        runCatching { Jsonl.sizeOf(ctx, nodesFile()) > DAILY_LIMIT_BYTES }
            .getOrDefault(false)

    fun stats(ctx: Context): Pair<Int, Long> =
        runCatching { Jsonl.countLines(ctx, nodesFile()) to Jsonl.sizeOf(ctx, nodesFile()) }
            .getOrDefault(0 to 0L)

    /** 清空今日全部原始数据；Scene/ContentSession 也一并清掉，避免留下引用不到快照的统计记录。 */
    fun clear(ctx: Context) {
        Jsonl.deleteAll(ctx, nodesFile())
        Jsonl.deleteAll(ctx, scenesFile())
        Jsonl.deleteAll(ctx, contentSessionsFile())
        Jsonl.deleteAll(ctx, metricsFile())
        limitCheckedAt = 0L
        limitExceeded = false
    }
}
