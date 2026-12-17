package com.skipflow.capture

import android.content.Context
import org.json.JSONObject
import kotlin.math.ceil

/**
 * Scene / ContentSession 的“每个 ID 一条最终实体”持久化。
 *
 * 运行中状态变化只在内存更新，落盘时整份覆盖当天文件，避免把 snapshotCount 的
 * 每次中间值追加成多条 Scene（V3 §4.4）。Snapshot 与 Label 仍是只追加。
 */
object EntityStore {
    data class Scene(
        val id: String,
        val pkg: String,
        val startAt: Long,
        var endAt: Long? = null,
        var snapshotCount: Int = 0,
        var firstSeq: Long? = null,
        var lastSeq: Long? = null,
        var status: String = "open",
        var endReason: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("schemaVersion", 3)
            put("id", id); put("pkg", pkg)
            put("startAt", startAt)
            put("endAt", endAt ?: JSONObject.NULL)
            put("snapshotCount", snapshotCount)
            put("firstSeq", firstSeq ?: JSONObject.NULL)
            put("lastSeq", lastSeq ?: JSONObject.NULL)
            put("status", status)
            put("endReason", endReason ?: JSONObject.NULL)
        }
    }

    data class ContentSession(
        val id: String,
        val sceneId: String,
        val pkg: String,
        val contentType: String,
        val fingerprint: String,
        val identityConfidence: Double,
        val startSeq: Long,
        var endSeq: Long? = null,
        var status: String = "active",
        val detectionSource: String = "generic",
        val detectorVersion: String = DefaultStrategy.DETECTOR_VERSION,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("schemaVersion", 1)
            put("id", id); put("sceneId", sceneId); put("pkg", pkg)
            put("contentType", contentType)
            put("fingerprint", fingerprint)
            put("identityConfidence", identityConfidence)
            put("startSeq", startSeq)
            put("endSeq", endSeq ?: JSONObject.NULL)
            put("status", status)
            put("detectionSource", detectionSource)
            put("detectorVersion", detectorVersion)
        }
    }

    private val scenesByDay = HashMap<String, LinkedHashMap<String, JSONObject>>()
    private val sessionsByDay = HashMap<String, LinkedHashMap<String, JSONObject>>()

    @Synchronized
    fun loadScenes(ctx: Context, day: String): MutableMap<String, JSONObject> {
        scenesByDay[day]?.let { return it }
        val map = LinkedHashMap<String, JSONObject>()
        Jsonl.readAll(ctx, "scenes-v3-$day.jsonl").lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            runCatching {
                val o = JSONObject(line)
                val id = o.optString("id")
                if (id.isNotBlank()) map[id] = o
            }
        }
        scenesByDay[day] = map
        return map
    }

    @Synchronized
    fun putScene(ctx: Context, scene: Scene, day: String = Capture.dayStamp(scene.startAt)): Boolean {
        val map = loadScenes(ctx, day)
        map[scene.id] = scene.toJson()
        return writeMap(ctx, "scenes-v3-$day.jsonl", map)
    }

    @Synchronized
    fun loadSessions(ctx: Context, day: String): MutableMap<String, JSONObject> {
        sessionsByDay[day]?.let { return it }
        val map = LinkedHashMap<String, JSONObject>()
        Jsonl.readAll(ctx, "content-sessions-$day.jsonl").lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            runCatching {
                val o = JSONObject(line)
                val id = o.optString("id")
                if (id.isNotBlank()) map[id] = o
            }
        }
        sessionsByDay[day] = map
        return map
    }

    @Synchronized
    fun putSession(ctx: Context, session: ContentSession, day: String): Boolean {
        val map = loadSessions(ctx, day)
        map[session.id] = session.toJson()
        return writeMap(ctx, "content-sessions-$day.jsonl", map)
    }

    @Synchronized
    fun clearCaches() {
        scenesByDay.clear()
        sessionsByDay.clear()
    }

    private fun writeMap(ctx: Context, name: String, map: Map<String, JSONObject>): Boolean {
        if (map.isEmpty()) return true
        val content = buildString {
            map.values.forEach { append(it.toString()).append('\n') }
        }
        return Jsonl.replace(ctx, name, content)
    }
}

/**
 * V4 Metrics 统一聚合器。按固定 60 秒窗口落盘，只保留聚合计数与耗时分位数，
 * 不写入页面文本、个人内容或未经平台可靠提供的伪精确资源值。
 *
 * 口径：
 * - checksStarted/checksSucceeded/checksFailed 只统计实际读取节点树的检查；
 * - eligibility 拒绝单独计数，不算 checksFailed；
 * - snapshotsSaved = autoSnapshotsSaved + manualSnapshotsSaved；
 * - activeReadMax 在采集工程内恒为 1 或 0，由调度器串行读取保证。
 */
class MetricsAggregator {
    private var windowStart = System.currentTimeMillis()
    private var eventsReceived = 0
    private var eventsCoalesced = 0
    private var debounceSuppressed = 0
    private var pollTicks = 0
    private var tasksEnqueued = 0
    private var tasksStarted = 0
    private var tasksCompleted = 0
    private var tasksCancelled = 0
    private var tasksExpired = 0
    private var queueDepthMax = 0
    private val queueWaitMs = ArrayList<Long>()
    private var activeReadMax = 0
    private var taskConflict = 0
    private var checksStarted = 0
    private var checksSucceeded = 0
    private var checksFailed = 0
    private var autoCandidates = 0
    private var autoSnapshotsSaved = 0
    private var autoSnapshotsFailed = 0
    private var autoSuppressed = 0
    private var manualCandidates = 0
    private var manualSnapshotsSaved = 0
    private var manualFailures = 0
    private var writesSucceeded = 0
    private var writeFailures = 0
    private var retries = 0
    private var recoveries = 0
    private var corruptLines = 0
    private var jsonlBytesWritten = 0L
    private var metricWakeups = 0
    private var taskWorkMs = 0L
    private var readDurations = ArrayList<Long>()
    private var nodeCounts = ArrayList<Int>()
    private var windowCounts = ArrayList<Int>()
    private var rootCounts = ArrayList<Int>()
    private var eligibilityCounts = LinkedHashMap<String, Int>()
    private var changeDecisionCounts = LinkedHashMap<String, Int>()
    private var suppressReasonCounts = LinkedHashMap<String, Int>()
    private var captureReasonCounts = LinkedHashMap<String, Int>()
    private var failureTypeCounts = LinkedHashMap<String, Int>()
    private var snapshotsSaved = 0

    private fun bump(map: MutableMap<String, Int>, key: String) {
        map[key] = (map[key] ?: 0) + 1
    }

    @Synchronized fun eventReceived() { eventsReceived += 1 }
    @Synchronized fun eventCoalesced() { eventsCoalesced += 1 }
    @Synchronized fun eventDebounceSuppressed() { debounceSuppressed += 1 }
    @Synchronized fun pollTick() { pollTicks += 1 }
    @Synchronized fun taskEnqueued(queueDepth: Int) {
        tasksEnqueued += 1
        if (queueDepth > queueDepthMax) queueDepthMax = queueDepth
    }
    @Synchronized fun taskStarted(waitMs: Long) {
        tasksStarted += 1
        activeReadMax = maxOf(activeReadMax, 1)
        if (waitMs >= 0) queueWaitMs.add(waitMs)
    }
    @Synchronized fun taskCompleted() { tasksCompleted += 1 }
    @Synchronized fun taskCancelled() { tasksCancelled += 1 }
    @Synchronized fun taskExpired() { tasksExpired += 1 }
    @Synchronized fun taskConflict() { taskConflict += 1 }
    @Synchronized fun taskWork(durationMs: Long) { taskWorkMs += durationMs.coerceAtLeast(0L) }
    @Synchronized fun checkStarted() { checksStarted += 1 }
    @Synchronized fun checkSucceeded(durationMs: Long, nodes: Int, windows: Int, roots: Int) {
        checksSucceeded += 1
        readDurations.add(durationMs.coerceAtLeast(0L))
        if (nodes > 0) nodeCounts.add(nodes)
        if (windows > 0) windowCounts.add(windows)
        if (roots > 0) rootCounts.add(roots)
    }
    @Synchronized fun checkFailed(durationMs: Long, failureType: String) {
        checksFailed += 1
        readDurations.add(durationMs.coerceAtLeast(0L))
        bump(failureTypeCounts, failureType)
    }
    @Synchronized fun eligibility(result: EligibilityResult) { bump(eligibilityCounts, result.name) }
    @Synchronized fun autoCandidate() { autoCandidates += 1 }
    @Synchronized fun manualCandidate() { manualCandidates += 1 }
    @Synchronized fun snapshotSaved(source: String) {
        snapshotsSaved += 1
        if (source == "manual") manualSnapshotsSaved += 1 else autoSnapshotsSaved += 1
    }
    @Synchronized fun snapshotFailed(source: String) {
        if (source == "manual") manualFailures += 1 else autoSnapshotsFailed += 1
    }
    @Synchronized fun suppressed(reason: String) {
        autoSuppressed += 1
        bump(suppressReasonCounts, reason)
    }
    @Synchronized fun saveDecision(changeType: String, reason: String) {
        bump(changeDecisionCounts, "$changeType:$reason")
        if (reason.isNotBlank() && !reason.startsWith("suppressed_")) bump(captureReasonCounts, reason)
    }
    @Synchronized fun writeSuccess(bytes: Long) {
        writesSucceeded += 1
        jsonlBytesWritten += bytes.coerceAtLeast(0L)
    }
    @Synchronized fun writeFailure() { writeFailures += 1 }
    @Synchronized fun writeRetry() { retries += 1 }
    @Synchronized fun writeRecovery() { recoveries += 1 }
    @Synchronized fun corruptLine() { corruptLines += 1 }
    @Synchronized fun wakeup() { metricWakeups += 1 }

    /** 兼容 V3 调用形式的薄封装；新代码应调用细分方法。 */
    @Synchronized
    fun check(ok: Boolean, durationMs: Long, nodes: Int, savedSnapshot: Boolean) {
        if (!ok) checkFailed(durationMs, "unknown")
    }

    @Synchronized
    fun flush(ctx: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - windowStart < WINDOW_MS) return
        val metrics = JSONObject().apply {
            put("schemaVersion", 4)
            put("windowStart", windowStart)
            put("windowEnd", now)
            put("collectionStrategyVersion", DefaultStrategy.VERSION)
            put("signatureVersion", ChangeDetector.SIGNATURE_VERSION)
            put("snapshotPolicyVersion", SnapshotPolicy.VERSION)
            put("eligibilityGateVersion", EligibilityGate.VERSION)
            put("collectorVersion", Capture.COLLECTOR_VERSION)
            put("collectorProtocolVersion", Capture.COLLECTOR_PROTOCOL_VERSION)
            put("eligibility", JSONObject(eligibilityCounts))
            put("checksStarted", checksStarted)
            put("checksSucceeded", checksSucceeded)
            put("checksFailed", checksFailed)
            put("eventsReceived", eventsReceived)
            put("eventsCoalesced", eventsCoalesced)
            put("debounceSuppressed", debounceSuppressed)
            put("pollTicks", pollTicks)
            put("tasksEnqueued", tasksEnqueued)
            put("tasksStarted", tasksStarted)
            put("tasksCompleted", tasksCompleted)
            put("tasksCancelled", tasksCancelled)
            put("tasksExpired", tasksExpired)
            put("queueDepthMax", queueDepthMax)
            put("queueWaitMsP50", percentile(queueWaitMs, 0.50))
            put("queueWaitMsP95", percentile(queueWaitMs, 0.95))
            put("activeReadMax", activeReadMax)
            put("taskConflict", taskConflict)
            put("checkDurationMsP50", percentile(readDurations, 0.50))
            put("checkDurationMsP95", percentile(readDurations, 0.95))
            put("checkDurationMsP99", percentile(readDurations, 0.99))
            put("checkDurationMsMax", readDurations.maxOrNull() ?: 0L)
            put("nodeCountMean", if (nodeCounts.isEmpty()) 0.0 else nodeCounts.average())
            put("nodeCountP95", percentile(nodeCounts.map { it.toLong() }, 0.95))
            put("nodeCountMax", nodeCounts.maxOrNull() ?: 0)
            put("windowCountMean", if (windowCounts.isEmpty()) 0.0 else windowCounts.average())
            put("rootCountMean", if (rootCounts.isEmpty()) 0.0 else rootCounts.average())
            put("failureTypes", JSONObject(failureTypeCounts))
            put("autoSnapshotCandidates", autoCandidates)
            put("autoSnapshotsSaved", autoSnapshotsSaved)
            put("autoSnapshotsFailed", autoSnapshotsFailed)
            put("autoSnapshotsSuppressed", autoSuppressed)
            put("manualSnapshotCandidates", manualCandidates)
            put("manualSnapshotsSaved", manualSnapshotsSaved)
            put("manualSnapshotFailures", manualFailures)
            put("snapshotsSaved", snapshotsSaved)
            put("saveDecisions", JSONObject(changeDecisionCounts))
            put("suppressedReasons", JSONObject(suppressReasonCounts))
            put("captureReasons", JSONObject(captureReasonCounts))
            put("writesSucceeded", writesSucceeded)
            put("writeFailures", writeFailures)
            put("writeRetries", retries)
            put("writeRecoveries", recoveries)
            put("corruptLines", corruptLines)
            put("jsonlBytesWritten", jsonlBytesWritten)
            put("scheduledWakeups", metricWakeups)
            put("taskWorkMs", taskWorkMs)
            // 以下为平台无法可靠直接提供时的明确占位，不作为精确值或功耗结论。
            put("collectorCpuTimeMs", JSONObject.NULL)
            put("memoryPssKb", JSONObject.NULL)
            put("cpuTimeAvailable", false)
            put("memoryAvailable", false)
        }
        Jsonl.append(ctx, "metrics-${Capture.dayStamp(windowStart)}.jsonl", metrics.toString())
        reset(now)
    }

    private fun reset(now: Long) {
        windowStart = now
        eventsReceived = 0; eventsCoalesced = 0; debounceSuppressed = 0; pollTicks = 0
        tasksEnqueued = 0; tasksStarted = 0; tasksCompleted = 0; tasksCancelled = 0; tasksExpired = 0
        queueDepthMax = 0; queueWaitMs.clear(); activeReadMax = 0; taskConflict = 0
        checksStarted = 0; checksSucceeded = 0; checksFailed = 0
        autoCandidates = 0; autoSnapshotsSaved = 0; autoSnapshotsFailed = 0; autoSuppressed = 0
        manualCandidates = 0; manualSnapshotsSaved = 0; manualFailures = 0
        writesSucceeded = 0; writeFailures = 0; retries = 0; recoveries = 0; corruptLines = 0
        jsonlBytesWritten = 0L; metricWakeups = 0; taskWorkMs = 0L
        readDurations.clear(); nodeCounts.clear(); windowCounts.clear(); rootCounts.clear()
        eligibilityCounts.clear(); changeDecisionCounts.clear(); suppressReasonCounts.clear()
        captureReasonCounts.clear(); failureTypeCounts.clear(); snapshotsSaved = 0
    }

    private fun percentile(values: List<Long>, p: Double): Long {
        if (values.isEmpty()) return 0L
        return percentileLong(values.sorted(), p)
    }

    private fun percentileLong(values: List<Long>, p: Double): Long {
        if (values.isEmpty()) return 0L
        val idx = (ceil(p * values.size).toInt() - 1).coerceIn(0, values.size - 1)
        return values[idx]
    }

    companion object {
        const val WINDOW_MS = 60_000L
    }
}
