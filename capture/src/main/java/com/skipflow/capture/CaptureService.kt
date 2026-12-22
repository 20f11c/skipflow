package com.skipflow.capture

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import android.os.Build

/** 一次「标记」的结果，交给悬浮条显示。 */
data class MarkResult(
    val ok: Boolean,
    /** 抓到的节点数。 */
    val nodes: Int,
    /** 一句话说明，直接显示。 */
    val detail: String,
)

/**
 * V4 采集服务。
 *
 * 架构边界：
 * - Accessibility 事件只进入 [CollectionScheduler] 的去抖/合并入口；
 * - 调度器是唯一决定任务开始、取消、过期和并发的地方；
 * - 任务执行前/后都经过 [EligibilityGate]（fail-closed）；
 * - [Capture.buildDraft] 只读取节点生成草稿，不决定保存；
 * - [ChangeDetector] 只给变化证据，[SnapshotPolicy] 决定是否落盘；
 * - [MetricsAggregator] 只保留聚合计数，不保存页面文本。
 *
 * worker 始终是单线程，且调度状态保证同一时刻最多一个 READING。
 */
class CaptureService : AccessibilityService() {

    companion object {
        private const val DEBOUNCE_MS = 350L
        private const val IDLE_CHECK_MS = 5_000L
        private const val HEARTBEAT_MS = 30_000L
        private const val IDLE_TIMEOUT_MS = 60_000L
        private const val POLL_AFTER_FAILURE_MS = 2_000L
        private const val SERVICE_VERSION = "1.2.0"
        private const val COPY_NODES_LABEL = "copy_nodes"

        @Volatile var enabled: Boolean = false
            private set
        @Volatile var count: Int = 0
        @Volatile var lastPackage: String = ""
        @Volatile var lastAt: Long = 0L
        @Volatile var instance: CaptureService? = null

        internal fun recordMiss(ctx: android.content.Context, obj: org.json.JSONObject) {
            Jsonl.append(ctx, "miss-${Capture.dayStamp()}.jsonl", obj.toString())
        }
    }

    private data class WindowRoots(
        val roots: List<AccessibilityNodeInfo>,
        val activeWindowId: Int?,
        val windows: Int,
        val evidence: ForegroundEvidence?,
    )

    private data class ManualWaiter(
        val token: Long,
        val label: String,
        val callback: (MarkResult) -> Unit,
    )

    private data class RuntimeState(
        val scene: EntityStore.Scene? = null,
        val contentSession: EntityStore.ContentSession? = null,
        val baseline: Baseline? = null,
        val lastSavedElapsedMs: Long? = null,
        val lastValidCheckElapsedMs: Long = 0L,
        val stableChecks: Int = 0,
        val highChange: Boolean = false,
        val generation: Long = 0L,
        val autoSaveElapsedMs: List<Long> = emptyList(),
    )

    private val handler = Handler(Looper.getMainLooper())
    private var worker: ExecutorService = newWorker()
    private val metrics = MetricsAggregator()
    private val scheduler = CollectionScheduler(metrics)

    /** 手动标广告后的时间线锚点；只用于后续自动快照的同文本回填。 */
    @Volatile private var adAnchor: AdAnchor? = null

    /** 本服务进程内已追加过手动时间线 ad 的快照 id，避免重复写标签。 */
    private val timelineLabelled = java.util.Collections.synchronizedSet(HashSet<String>())

    /** 时间线回填比较慢（要流式读当天快照文件），放到独立线程，不占采集 worker。 */
    private var backfillExecutor: ExecutorService = newBackfillExecutor()

    private fun newBackfillExecutor(): ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "capture-ad-backfill").apply { isDaemon = true }
        }

    private val stateLock = Any()
    private var runtime = RuntimeState()
    private val manualLock = Any()
    private val waiters = LinkedHashMap<Long, ManualWaiter>()
    private var nextManualToken = 1L

    private val wakeLock = Any()
    private var wakePosted = false
    private val wakeRunnable = Runnable {
        synchronized(wakeLock) { wakePosted = false }
        dispatchQueued()
    }

    private fun newWorker(): ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "capture-worker-v4").apply { isDaemon = true }
        }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        CollectorPolicy.pruneUninstalled(this)
        enabled = CollectorPolicy.enabled(this)
        if (worker.isShutdown) worker = newWorker()
        if (backfillExecutor.isShutdown) backfillExecutor = newBackfillExecutor()
        handler.removeCallbacks(wakeRunnable)
        synchronized(wakeLock) { wakePosted = false }
        recoverStaleScenes()
        runCatching { scheduler.start(SystemClock.elapsedRealtime()) }

        if (!enabled) {
            metrics.eligibility(EligibilityResult.USER_PAUSED)
        } else {
            runCatching { scheduler.requestAuto(SystemClock.elapsedRealtime(), TaskKind.RESUME, "service_connected", 0L) }
            scheduleWake()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.packageName?.toString() == packageName) return
        if (!CollectorPolicy.enabled(this)) return
        runCatching { scheduler.onEvent(SystemClock.elapsedRealtime(), event.eventType.toString(), DEBOUNCE_MS) }
        scheduleWake()
    }

    override fun onInterrupt() = Unit

    /** 主线程调用：allowlist 或总开关变化后立即重新校验。 */
    fun refreshPolicy() {
        enabled = CollectorPolicy.enabled(this)
        if (!enabled) {
            handler.removeCallbacks(wakeRunnable)
            scheduler.stop()
            val cancelled = scheduler.cancelQueued("service_stopped")
            notifyManualFailures(cancelled, "采集开关已关闭，未生成标注")
            metrics.eligibility(EligibilityResult.USER_PAUSED)
            runCatching { worker.execute { closeScene("service_stopped") } }
            return
        }
        runCatching {
            scheduler.start(SystemClock.elapsedRealtime())
            scheduler.requestAuto(SystemClock.elapsedRealtime(), TaskKind.POLICY, "policy_changed", 0L)
        }
        scheduleWake()
    }

    override fun onDestroy() {
        shutdown("onDestroy")
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        shutdown("onUnbind")
        return super.onUnbind(intent)
    }

    private fun shutdown(reason: String) {
        handler.removeCallbacks(wakeRunnable)
        scheduler.stop()
        notifyManualFailures(scheduler.cancelQueued(reason), "服务已停止，未生成标注")
        closeScene("service_stopped")
        metrics.flush(this, force = true)
        runCatching { worker.shutdownNow() }
        runCatching { backfillExecutor.shutdownNow() }
        timelineLabelled.clear()
        adAnchor = null
        EntityStore.clearCaches()
        Jsonl.closeAll()
        instance = null
    }

    /**
     * 崩溃/服务重启恢复：当天仍标记为 open 的 Scene 无法确认窗口归属，
     * 关闭为 service_stopped，后续重建基线。不伪造任何 Snapshot。
     */
    private fun recoverStaleScenes() {
        runCatching {
            val day = Capture.dayStamp()
            val all = EntityStore.loadScenes(this, day)
            all.values.toList().forEach { obj ->
                if (obj.optString("status") == "open") {
                    val recovered = EntityStore.Scene(
                        id = obj.optString("id"),
                        pkg = obj.optString("pkg"),
                        startAt = obj.optLong("startAt"),
                        endAt = System.currentTimeMillis(),
                        snapshotCount = obj.optInt("snapshotCount", 0),
                        firstSeq = if (obj.has("firstSeq") && !obj.isNull("firstSeq")) obj.optLong("firstSeq") else null,
                        lastSeq = if (obj.has("lastSeq") && !obj.isNull("lastSeq")) obj.optLong("lastSeq") else null,
                        status = "closed",
                        endReason = "service_stopped",
                    )
                    EntityStore.putScene(this, recovered, day)
                }
            }
        }
    }

    /**
     * 手动标记广告：以当前手动快照为锚点，在前后时间窗内把同一 Scene、
     * 同 pkg、可见文本一致的自动快照追加为 ad（source=manual_timeline）。
     *
     * 不修改原始 Snapshot；只追加 Label，所以可追溯、可被 Dataset Builder 区分。
     * 流式读取当天 snapshots 文件，不把几百 MB 文件整份读进内存。
     */
    private fun backfillAdTimeline(
        scene: EntityStore.Scene,
        anchorSnap: Capture.Snapshot,
        anchorNodes: org.json.JSONArray,
    ) {
        val minutes = CollectorPolicy.backfillWindowMinutes(this)
        if (minutes <= 0) return
        val anchor = AdAnchor(
            snapshotId = anchorSnap.id,
            sceneId = scene.id,
            pkg = scene.pkg,
            anchorTs = anchorSnap.ts,
            windowMs = minutes * 60_000L,
            normalizedText = AdTimeline.normalizedVisibleText(anchorNodes),
        )
        // adAnchor 已在手动标注时同步登记；这里不要再写，避免连续手动标广告时
        // 后台旧任务覆盖新锚点。
        if (anchor.normalizedText.isEmpty()) return
        val alreadyAd = Labels.records(this)
            .filter { it.targetType == "snapshot" && it.label == Labels.AD && !it.targetId.isNullOrBlank() }
            .mapNotNull { it.targetId }
            .toHashSet()
        val connected = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        Jsonl.forEachLine(this, Capture.nodesFileFor(anchorSnap.ts)) { line ->
            val obj = runCatching { org.json.JSONObject(line) }.getOrNull() ?: return@forEachLine
            if (obj.optString("sceneId") != anchor.sceneId) return@forEachLine
            if (obj.optString("source") != "auto") return@forEachLine
            val id = obj.optString("id")
            if (id.isBlank() || id == anchor.snapshotId || id in alreadyAd) return@forEachLine
            val ts = obj.optLong("ts", 0L)
            val nodes = obj.optJSONArray("nodes") ?: return@forEachLine
            if (!AdTimeline.matches(anchor, anchor.sceneId, anchor.pkg, ts, "auto", nodes)) return@forEachLine
            if (!connected.add(id)) return@forEachLine
            if (!timelineLabelled.add(id)) return@forEachLine
            Labels.markPage(
                ctx = this,
                snapshotId = id,
                label = Labels.AD,
                source = Labels.SOURCE_MANUAL_TIMELINE,
                anchorSnapshotId = anchor.snapshotId,
                windowMinutes = minutes,
                at = ts,
            )
        }
        // 向前回填已写入；之后自动保存的同类快照由 applyRuleLabelAndTimeline 继承。
    }

    // ------------------------------------------------------------ scheduling

    /** 只从主线程调用：调度器状态机只由主线程推进，避免多线程同时 poll。 */
    private fun scheduleWake() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { scheduleWake() }
            return
        }
        dispatchQueued()
    }

    /** 把调度器可执行的任务交给单线程 worker；同一时刻最多一个。 */
    private fun dispatchQueued() {
        val now = SystemClock.elapsedRealtime()
        val rawTask = runCatching { scheduler.pollTask(now) }.getOrNull()
        if (rawTask == null) {
            scheduleNextWake()
            return
        }
        // 自动任务在派发时绑定当前 Scene 代次，执行前/后任一代次变化都丢弃结果；
        // 手动任务不绑定，因为它必须等用户点击后的当前前台重新校验。
        val task = if (rawTask.kind == TaskKind.MANUAL) rawTask else synchronized(stateLock) {
            val scene = runtime.scene
            if (scene != null && scene.status == "open") {
                rawTask.copy(pkg = scene.pkg, sceneId = scene.id, sceneGeneration = runtime.generation)
            } else rawTask
        }
        synchronized(wakeLock) {
            wakePosted = false
            handler.removeCallbacks(wakeRunnable)
        }
        runCatching {
            worker.execute {
                try {
                    executeTask(task)
                } catch (t: Throwable) {
                    metrics.checkFailed(0L, "task_exception")
                    Log.w("CaptureService", "task failed: ${t.javaClass.simpleName}")
                } finally {
                    runCatching { scheduler.finishTask(task.taskId) }
                    handler.post { dispatchQueued() }
                }
            }
        }.onFailure {
            runCatching { scheduler.finishTask(task.taskId) }
            handler.post { scheduleNextWake() }
        }
    }

    private fun scheduleNextWake() {
        val now = SystemClock.elapsedRealtime()
        val due = runCatching { scheduler.nextDueElapsedMs(now) }.getOrNull()
        if (due == null) return
        synchronized(wakeLock) {
            if (wakePosted) return
            wakePosted = true
        }
        handler.postDelayed(wakeRunnable, (due - now).coerceAtLeast(0L))
    }

    private fun executeTask(task: CollectionTask) {
        if (task.kind == TaskKind.MANUAL) executeManual(task) else executeAuto(task)
    }

    private fun executeAuto(task: CollectionTask) {
        val startedNs = System.nanoTime()
        val now = SystemClock.elapsedRealtime()
        if (task.cancelled) {
            scheduler.finishTask(task.taskId)
            return
        }
        if (now > task.deadlineElapsedMs) {
            metrics.taskExpired()
            scheduler.markExpired(task.taskId, "deadline")
            scheduler.finishTask(task.taskId)
            val next = nextIntervalForCurrentState(false)
            scheduler.schedulePoll(SystemClock.elapsedRealtime(), next)
            return
        }
        if (task.kind == TaskKind.POLL) metrics.pollTick()

        val decision = checkEligibility(task)
        metrics.eligibility(decision.result)
        if (decision.result != EligibilityResult.ELIGIBLE) {
            // 资格拒绝不是节点读取故障：不启动 checksStarted，不递增 checksFailed。
            if (decision.result != EligibilityResult.SCENE_CLOSED) {
                closeScene(decision.endReason ?: "permission_or_context_lost")
            }
            scheduler.finishTask(task.taskId)
            val interval = if (task.kind == TaskKind.POLL) IDLE_CHECK_MS else DefaultStrategy.BASE_INTERVAL_MS
            scheduler.schedulePoll(SystemClock.elapsedRealtime(), interval)
            metrics.flush(this)
            return
        }
        val pkg = decision.pkg!!
        val scene = ensureScene(pkg)
        val generation = synchronized(stateLock) { runtime.generation }
        scheduler.markEvaluating(task.taskId)
        metrics.checkStarted()

        var roots: WindowRoots? = null
        var draft: Capture.Draft? = null
        try {
            roots = collectRoots(pkg)
            if (!roots.evidence?.isUsableRootSet(pkg)!! || roots.roots.isEmpty()) {
                metrics.checkFailed(elapsedMs(startedNs), "no_root")
                closeScene(if (foregroundEvidence()?.active?.rootPackage == pkg) "permission_or_context_lost" else "app_switched")
                scheduler.finishTask(task.taskId)
                scheduler.backoff(SystemClock.elapsedRealtime(), POLL_AFTER_FAILURE_MS)
                scheduler.schedulePoll(SystemClock.elapsedRealtime(), POLL_AFTER_FAILURE_MS)
                scheduleWake()
                metrics.flush(this)
                return
            }
            // 读取前后双重资格/代次校验，避免窗口切换把旧结果写入新 Scene。
            if (!isContextStillValid(task, pkg, scene.id, generation)) {
                metrics.checkFailed(elapsedMs(startedNs), "stale_context")
                metrics.taskExpired()
                scheduler.finishTask(task.taskId)
                scheduler.schedulePoll(SystemClock.elapsedRealtime(), DefaultStrategy.BASE_INTERVAL_MS)
                scheduleWake()
                return
            }
            draft = Capture.buildDraft(
                this, roots.roots, pkg,
                cancelled = { task.cancelled || scheduler.currentTask()?.taskId != task.taskId },
                deadlineElapsedMs = task.deadlineElapsedMs,
            )
            if (draft == null) {
                if (task.cancelled) {
                    // 被手动标注优先抢占或被停止：不写快照、不记读取故障。
                    scheduler.finishTask(task.taskId)
                    return
                }
                val reason = if (SystemClock.elapsedRealtime() > task.deadlineElapsedMs) "read_timeout" else "draft_unavailable"
                metrics.checkFailed(elapsedMs(startedNs), reason)
                scheduler.finishTask(task.taskId)
                scheduler.backoff(SystemClock.elapsedRealtime(), POLL_AFTER_FAILURE_MS)
                scheduler.schedulePoll(SystemClock.elapsedRealtime(), POLL_AFTER_FAILURE_MS)
                scheduleWake()
                metrics.flush(this)
                return
            }
            if (!isContextStillValid(task, pkg, scene.id, generation)) {
                metrics.checkFailed(elapsedMs(startedNs), "stale_after_read")
                metrics.taskExpired()
                scheduler.finishTask(task.taskId)
                scheduler.schedulePoll(SystemClock.elapsedRealtime(), DefaultStrategy.BASE_INTERVAL_MS)
                scheduleWake()
                return
            }
            val finishedElapsed = SystemClock.elapsedRealtime()
            val current = synchronized(stateLock) { runtime }
            val baseline = current.baseline
            val change = ChangeDetector.compare(baseline, draft.view)
            val isFirst = scene.snapshotCount == 0
            val decisionPolicy = SnapshotPolicy.decide(
                SnapshotPolicy.Input(
                    source = "auto",
                    isFirstBaseline = isFirst,
                    change = change,
                    nowElapsedMs = finishedElapsed,
                    lastSavedElapsedMs = current.lastSavedElapsedMs,
                    heartbeatIntervalMs = HEARTBEAT_MS,
                    autoSavesInWindow = current.autoSaveElapsedMs.count { finishedElapsed - it < 60_000L },
                )
            )
            metrics.autoCandidate()
            val changeType = ChangeDetector.primaryChangeType(change.flags)
            if (decisionPolicy.action == SnapshotPolicy.Action.SAVE) {
                scheduler.markWriting(task.taskId)
                val saved = synchronized(stateLock) {
                    val liveScene = runtime.scene
                    if (liveScene == null || liveScene.id != scene.id || liveScene.status != "open" ||
                        runtime.generation != generation || !isContextStillValidLocked(task, pkg, scene.id, generation)
                    ) {
                        null
                    } else {
                        saveAutoSnapshot(pkg, roots, draft, scene, change, decisionPolicy.captureReason ?: "auto")
                    }
                }
                if (saved != null) {
                    metrics.saveDecision(changeType, decisionPolicy.captureReason ?: "auto")
                    val duration = elapsedMs(startedNs)
                    metrics.checkSucceeded(duration, draft.nodes.length(), roots.windows, draft.roots.length())
                    metrics.flush(this)
                    scheduler.clearBackoff()
                    scheduler.finishTask(task.taskId)
                    val next = DefaultStrategy.suggestNextInterval(
                        CollectionContext(
                            stableChecks = 0,
                            highChange = change.hasStructuralOrSemantic,
                            hasBaseline = true,
                        )
                    )
                    scheduler.schedulePoll(SystemClock.elapsedRealtime(), next)
                    scheduleWake()
                    return
                }
                metrics.snapshotFailed("auto")
                metrics.writeFailure()
                metrics.checkFailed(elapsedMs(startedNs), "snapshot_write_failed")
                scheduler.finishTask(task.taskId)
                scheduler.backoff(SystemClock.elapsedRealtime(), POLL_AFTER_FAILURE_MS)
                scheduler.schedulePoll(SystemClock.elapsedRealtime(), POLL_AFTER_FAILURE_MS)
                scheduleWake()
                metrics.flush(this)
                return
            }
            // 抑制保存：保留基线/状态，只在内存记录没有落盘的候选。
            val suppressReason = decisionPolicy.suppressReason ?: "suppressed"
            metrics.suppressed(suppressReason)
            metrics.saveDecision(changeType, "suppressed_$suppressReason")
            val duration = elapsedMs(startedNs)
            metrics.checkSucceeded(duration, draft.nodes.length(), roots.windows, draft.roots.length())
            metrics.flush(this)
            val stable = synchronized(stateLock) {
                runtime = runtime.copy(
                    lastValidCheckElapsedMs = SystemClock.elapsedRealtime(),
                    stableChecks = (runtime.stableChecks + 1).coerceAtMost(20),
                    highChange = change.hasStructuralOrSemantic,
                )
                runtime.stableChecks
            }
            scheduler.clearBackoff()
            scheduler.finishTask(task.taskId)
            val next = DefaultStrategy.suggestNextInterval(
                CollectionContext(stable, change.hasStructuralOrSemantic, baseline != null)
            )
            scheduler.schedulePoll(SystemClock.elapsedRealtime(), next)
            scheduleWake()
        } finally {
            roots?.roots?.forEach { runCatching { it.recycle() } }
            metrics.taskWork(elapsedMs(startedNs))
        }
    }

    private fun saveAutoSnapshot(
        pkg: String,
        roots: WindowRoots,
        draft: Capture.Draft,
        scene: EntityStore.Scene,
        change: ChangeResult,
        captureReason: String,
    ): String? {
        val nextSeq = (scene.lastSeq ?: 0L) + 1
        val assessment = DefaultStrategy.assessContentChange(
            runtime.baseline?.view?.stableTexts,
            draft.view.stableTexts,
        )
        val contentId = resolveContentSession(draft, assessment, nextSeq, scene)
        val metricsHolder = resources.displayMetrics
        val snap = Capture.save(
            ctx = this,
            draft = draft,
            fgPkg = pkg,
            frameW = metricsHolder.widthPixels,
            frameH = metricsHolder.heightPixels,
            sceneId = scene.id,
            seq = nextSeq,
            source = "auto",
            eventType = null,
            windowId = roots.activeWindowId,
            contentId = contentId,
            captureReason = captureReason,
            change = change,
        ) ?: return null
        scene.snapshotCount += 1
        if (scene.firstSeq == null) scene.firstSeq = nextSeq
        scene.lastSeq = nextSeq
        if (!EntityStore.putScene(this, scene)) metrics.writeFailure()
        val savedAt = SystemClock.elapsedRealtime()
        runtime = runtime.copy(
            baseline = Baseline(snap.id, draft.view),
            lastSavedElapsedMs = savedAt,
            lastValidCheckElapsedMs = savedAt,
            stableChecks = 0,
            highChange = true,
            autoSaveElapsedMs = (runtime.autoSaveElapsedMs.filter { savedAt - it < 60_000L } + savedAt),
        )
        applyContentSession(scene, contentId, nextSeq)
        count += 1
        lastPackage = pkg
        lastAt = System.currentTimeMillis()
        metrics.snapshotSaved("auto")
        applyRuleLabelAndTimeline(scene, snap, draft.nodes)
        return snap.id
    }

    /**
     * 快照写入后立即用共享规则引擎判断：命中广告规则就追加 ad 标签。
     * 标签来源是 rule，与人工标签分离；规则读不到或没命中时不写任何标签。
     */
    private fun applyRuleLabelAndTimeline(
        scene: EntityStore.Scene,
        snap: Capture.Snapshot,
        nodes: org.json.JSONArray,
    ) {
        val verdict = if (CollectorPolicy.ruleAdLabelingEnabled(this)) {
            runCatching {
                RuleAdJudge.judge(this, scene.pkg, nodes, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
            }.getOrNull()
        } else null
        if (verdict?.isAd == true) {
            Labels.markPage(
                ctx = this,
                snapshotId = snap.id,
                label = Labels.AD,
                source = Labels.SOURCE_RULE,
                ruleId = verdict.ruleId,
                ruleVersion = verdict.ruleVersion,
                rulePackage = verdict.rulePackage,
                at = snap.ts,
            )
        }
        val anchor = adAnchor ?: return
        if (anchor.sceneId != scene.id) return
        if (!AdTimeline.matches(anchor, scene.id, scene.pkg, snap.ts, "auto", nodes)) return
        // 已经由规则标过 ad 就不重复追加；人工/回填已有同一结论也不要重复。
        if (verdict?.isAd == true) return
        if (!timelineLabelled.add(snap.id)) return
        Labels.markPage(
            ctx = this,
            snapshotId = snap.id,
            label = Labels.AD,
            source = Labels.SOURCE_MANUAL_TIMELINE,
            anchorSnapshotId = anchor.snapshotId,
            windowMinutes = (anchor.windowMs / 60_000L).toInt(),
            at = snap.ts,
        )
    }

    // ------------------------------------------------------------ eligibility

    private fun foregroundEvidence(): ForegroundEvidence? {
        val wins = runCatching { windows }.getOrNull() ?: return null
        val activeWindow = wins.firstOrNull { it.isActive }
        val active = activeWindow?.let { win ->
            val root = runCatching { win.root }.getOrNull()
            val pkg = root?.packageName?.toString()
            runCatching { root?.recycle() }
            WindowEvidence(
                isApplication = win.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                rootPackage = pkg,
            )
        }
        val apps = wins.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.map { win ->
            val root = runCatching { win.root }.getOrNull()
            val pkg = root?.packageName?.toString()
            runCatching { root?.recycle() }
            WindowEvidence(true, pkg)
        }
        return ForegroundEvidence(active, apps)
    }

    private fun checkEligibility(task: CollectionTask): EligibilityDecision {
        val state = synchronized(stateLock) { runtime }
        val scene = state.scene
        val evidence = foregroundEvidence()
            ?: return EligibilityDecision(EligibilityResult.SERVICE_UNAVAILABLE, null, "permission_or_context_lost")
        val decision = EligibilityGate.evaluate(
            EligibilityInput(
                serviceAvailable = instance != null,
                collectorEnabled = CollectorPolicy.enabled(this),
                allowlist = CollectorPolicy.selected(this),
                selfPackage = packageName,
                foreground = evidence,
                sceneId = scene?.id,
                scenePkg = scene?.pkg,
                sceneStatus = scene?.status,
                sceneGeneration = state.generation,
                expectedSceneId = task.sceneId,
                expectedSceneGeneration = if (task.sceneId != null) task.sceneGeneration else null,
                expectedFg = task.pkg,
            )
        )
        if (decision.result == EligibilityResult.SCENE_CLOSED) {
            // 这是一个过期任务：不关闭新 Scene。
            metrics.taskExpired()
        }
        return decision
    }

    private fun isContextStillValid(task: CollectionTask, pkg: String, sceneId: String, generation: Long): Boolean {
        return synchronized(stateLock) { isContextStillValidLocked(task, pkg, sceneId, generation) }
    }

    private fun isContextStillValidLocked(task: CollectionTask, pkg: String, sceneId: String, generation: Long): Boolean {
        if (task.cancelled) return false
        if (scheduler.isStopped()) return false
        if (SystemClock.elapsedRealtime() > task.deadlineElapsedMs) return false
        if (task.sceneId != null && (task.sceneId != sceneId || task.sceneGeneration != generation)) return false
        if (!CollectorPolicy.enabled(this) || !CollectorPolicy.allows(this, pkg)) return false
        val scene = runtime.scene ?: return false
        if (scene.id != sceneId || scene.status != "open" || scene.pkg != pkg) return false
        if (runtime.generation != generation) return false
        val evidence = foregroundEvidence() ?: return false
        val active = evidence.active ?: return false
        if (!active.isApplication || active.rootPackage != pkg) return false
        if (evidence.applicationWindows.any { it.rootPackage.isNullOrBlank() }) return false
        return true
    }

    private fun ensureScene(pkg: String): EntityStore.Scene {
        synchronized(stateLock) {
            val existing = runtime.scene
            if (existing != null && existing.pkg == pkg && existing.status == "open") return existing
            if (existing != null) closeSceneLocked("app_switched")
            val created = EntityStore.Scene(
                id = UUID.randomUUID().toString(),
                pkg = pkg,
                startAt = System.currentTimeMillis(),
            )
            runtime = RuntimeState(scene = created, generation = runtime.generation + 1)
            if (!EntityStore.putScene(this, created)) metrics.writeFailure()
            return created
        }
    }

    private fun closeScene(reason: String) {
        synchronized(stateLock) { closeSceneLocked(reason) }
    }

    private fun closeSceneLocked(reason: String) {
        adAnchor = null
        val old = runtime.scene ?: return
        runtime = runtime.copy(scene = null, generation = runtime.generation + 1)
        val session = runtime.contentSession
        if (session != null && session.sceneId == old.id) {
            session.endSeq = old.lastSeq ?: 0L
            session.status = "closed"
            EntityStore.putSession(this, session, Capture.dayStamp(old.startAt))
        }
        old.endAt = System.currentTimeMillis()
        old.status = "closed"
        old.endReason = reason
        if (!EntityStore.putScene(this, old)) metrics.writeFailure()
        runtime = RuntimeState(generation = runtime.generation, lastValidCheckElapsedMs = 0L)
    }

    // ------------------------------------------------------------ content session

    private var pendingContent: EntityStore.ContentSession? = null

    /**
     * 只准备候选 ContentSession，不在此处写盘/关闭旧会话。
     * 真正持久化必须等新 Snapshot 成功写入之后。
     */
    private fun resolveContentSession(
        draft: Capture.Draft,
        assessment: ContentChangeAssessment,
        seq: Long,
        scene: EntityStore.Scene,
    ): String? {
        pendingContent = null
        val existing = runtime.contentSession?.takeIf { it.sceneId == scene.id }
        if (assessment.result == "uncertain" || draft.view.stableTexts.size < 2) return null
        if (existing == null || assessment.result == "changed") {
            val created = EntityStore.ContentSession(
                id = UUID.randomUUID().toString(),
                sceneId = scene.id,
                pkg = scene.pkg,
                contentType = DefaultStrategy.CONTENT_TYPE,
                fingerprint = "stable-text-v1:" + Capture.contentFingerprint(draft.view.stableTexts),
                identityConfidence = assessment.confidence.coerceIn(0.0, 1.0),
                startSeq = seq,
                endSeq = null,
                status = "active",
                detectionSource = "generic",
                detectorVersion = DefaultStrategy.DETECTOR_VERSION,
            )
            pendingContent = created
            return created.id
        }
        return existing.id
    }

    /** Snapshot 成功后应用 ContentSession 变更；新会话替换旧会话时关闭旧会话。 */
    private fun applyContentSession(scene: EntityStore.Scene, contentId: String?, seq: Long) {
        val pending = pendingContent
        pendingContent = null
        val old = runtime.contentSession
        if (pending != null && pending.id == contentId) {
            if (old != null && old.id != pending.id && old.sceneId == scene.id) {
                old.endSeq = (pending.startSeq - 1).coerceAtLeast(1L)
                old.status = "closed"
                EntityStore.putSession(this, old, Capture.dayStamp(scene.startAt))
            }
            pending.endSeq = seq
            runtime = runtime.copy(contentSession = pending)
            EntityStore.putSession(this, pending, Capture.dayStamp(scene.startAt))
            return
        }
        if (old != null && old.sceneId == scene.id && contentId != null) {
            old.endSeq = seq
            runtime = runtime.copy(contentSession = old)
            EntityStore.putSession(this, old, Capture.dayStamp(scene.startAt))
        }
    }

    // ------------------------------------------------------------ manual mark

    /**
     * 悬浮窗“标记当前页面”时调用。
     * 手动立即采集任务进入同一调度队列，具有优先级但不绕过资格校验。
     * 成功以 Snapshot 与 Label 两步都写入为准；失败、取消、队列满都明确反馈。
     */
    fun captureAndMark(callback: (MarkResult) -> Unit) = captureAndMark(Labels.AD, callback)

    /** 只抓当前节点树并复制到剪贴板，不落盘、不写标签。 */
    fun captureAndCopyNodes(callback: (MarkResult) -> Unit) {
        val token: Long
        synchronized(manualLock) {
            token = nextManualToken++
            waiters[token] = ManualWaiter(token, COPY_NODES_LABEL, callback)
        }
        val now = SystemClock.elapsedRealtime()
        val accepted = runCatching {
            scheduler.enqueueManual(now, COPY_NODES_LABEL, token, pkg = null, sceneId = null, generation = 0L)
        }.getOrDefault(false)
        if (!accepted) {
            synchronized(manualLock) { waiters.remove(token) }
            callback(MarkResult(false, 0, "复制请求过多，请稍后重试"))
            return
        }
        scheduleWake()
    }

    fun captureAndMark(label: String, callback: (MarkResult) -> Unit) {
        if (label !in setOf(Labels.AD, Labels.NOT_AD, Labels.UNCERTAIN)) {
            callback(MarkResult(false, 0, "未知的标注结果"))
            return
        }
        if (!CollectorPolicy.enabled(this)) {
            callback(MarkResult(false, 0, "采集总开关已关闭"))
            return
        }
        val token: Long
        synchronized(manualLock) {
            token = nextManualToken++
            waiters[token] = ManualWaiter(token, label, callback)
        }
        val now = SystemClock.elapsedRealtime()
        val accepted = runCatching {
            scheduler.enqueueManual(now, label, token, pkg = null, sceneId = null, generation = 0L)
        }.getOrDefault(false)
        if (!accepted) {
            synchronized(manualLock) { waiters.remove(token) }
            callback(MarkResult(false, 0, "标注请求过多，请稍后重试"))
            return
        }
        scheduleWake()
    }

    private fun executeManual(task: CollectionTask) {
        val waiter = synchronized(manualLock) { waiters.remove(task.manualToken ?: -1L) }
        if (waiter == null) {
            scheduler.finishTask(task.taskId)
            return
        }
        if (waiter.label == COPY_NODES_LABEL) {
            executeCopyNodes(task, waiter)
            return
        }
        val decision = try {
            checkEligibility(task)
        } catch (t: Throwable) {
            EligibilityDecision(EligibilityResult.SERVICE_UNAVAILABLE, null, "permission_or_context_lost")
        }
        metrics.eligibility(decision.result)
        if (decision.result != EligibilityResult.ELIGIBLE) {
            if (decision.result != EligibilityResult.SCENE_CLOSED) {
                closeScene(decision.endReason ?: "permission_or_context_lost")
            }
            metrics.manualCandidate()
            metrics.snapshotFailed("manual")
            waiter.callback(MarkResult(false, 0, manualRejectDetail(decision.result)))
            scheduler.finishTask(task.taskId)
            return
        }
        val pkg = decision.pkg!!
        val scene = ensureScene(pkg)
        val generation = synchronized(stateLock) { runtime.generation }
        if (SystemClock.elapsedRealtime() > task.deadlineElapsedMs) {
            metrics.taskExpired()
            metrics.manualCandidate()
            metrics.snapshotFailed("manual")
            waiter.callback(MarkResult(false, 0, "标注超时，请重试"))
            scheduler.finishTask(task.taskId)
            return
        }
        scheduler.markEvaluating(task.taskId)
        metrics.checkStarted()
        val startedNs = System.nanoTime()
        var roots: WindowRoots? = null
        try {
            roots = collectRoots(pkg)
            if (!roots.evidence?.isUsableRootSet(pkg)!! || roots.roots.isEmpty()) {
                metrics.checkFailed(elapsedMs(startedNs), "no_root")
                metrics.manualCandidate()
                metrics.snapshotFailed("manual")
                closeScene(if (foregroundEvidence()?.active?.rootPackage == pkg) "permission_or_context_lost" else "app_switched")
                waiter.callback(MarkResult(false, 0, "未读取到可确认的节点，未生成标注"))
                scheduler.finishTask(task.taskId)
                return
            }
            val draft = Capture.buildDraft(
                this, roots.roots, pkg,
                cancelled = { task.cancelled || scheduler.currentTask()?.taskId != task.taskId },
                deadlineElapsedMs = task.deadlineElapsedMs,
            )
            if (draft == null) {
                val timedOut = SystemClock.elapsedRealtime() > task.deadlineElapsedMs
                metrics.checkFailed(elapsedMs(startedNs), if (timedOut) "manual_read_timeout" else "draft_unavailable")
                if (timedOut) metrics.taskExpired()
                metrics.manualCandidate()
                metrics.snapshotFailed("manual")
                waiter.callback(
                    MarkResult(false, 0, if (timedOut) "读取节点超时，请重试" else "读取节点失败，请重试")
                )
                scheduler.finishTask(task.taskId)
                return
            }
            if (!isContextStillValid(task, pkg, scene.id, generation)) {
                metrics.checkFailed(elapsedMs(startedNs), "stale_manual")
                metrics.manualCandidate()
                metrics.snapshotFailed("manual")
                waiter.callback(MarkResult(false, 0, "采集上下文已变化，请重试"))
                scheduler.finishTask(task.taskId)
                return
            }
            scheduler.markWriting(task.taskId)
            metrics.manualCandidate()
            val saved = synchronized(stateLock) {
                if (!isContextStillValidLocked(task, pkg, scene.id, generation)) null else {
                    val nextSeq = (scene.lastSeq ?: 0L) + 1
                    val metricsHolder = resources.displayMetrics
                    val snap = Capture.save(
                        ctx = this,
                        draft = draft,
                        fgPkg = pkg,
                        frameW = metricsHolder.widthPixels,
                        frameH = metricsHolder.heightPixels,
                        sceneId = scene.id,
                        seq = nextSeq,
                        source = "manual",
                        eventType = "manual_${waiter.label}",
                        windowId = roots.activeWindowId,
                        contentId = runtime.contentSession?.takeIf { it.sceneId == scene.id }?.id,
                        captureReason = "manual",
                        change = ChangeDetector.compare(runtime.baseline, draft.view),
                    )
                    if (snap != null) {
                        scene.snapshotCount += 1
                        if (scene.firstSeq == null) scene.firstSeq = nextSeq
                        scene.lastSeq = nextSeq
                        if (!EntityStore.putScene(this, scene)) metrics.writeFailure()
                        runtime.contentSession?.takeIf { it.sceneId == scene.id }?.let { session ->
                            session.endSeq = nextSeq
                            EntityStore.putSession(this, session, Capture.dayStamp(scene.startAt))
                        }
                        runtime = runtime.copy(
                            baseline = Baseline(snap.id, draft.view),
                            lastSavedElapsedMs = SystemClock.elapsedRealtime(),
                            lastValidCheckElapsedMs = SystemClock.elapsedRealtime(),
                            stableChecks = 0,
                            highChange = true,
                        )
                    }
                    snap
                }
            }
            if (saved == null) {
                metrics.checkFailed(elapsedMs(startedNs), "manual_snapshot_write_failed")
                metrics.snapshotFailed("manual")
                metrics.writeFailure()
                waiter.callback(MarkResult(false, 0, "Snapshot 写入失败，未生成标注"))
                scheduler.finishTask(task.taskId)
                return
            }
            if (!isContextStillValid(task, pkg, scene.id, generation)) {
                // Snapshot 已落盘但上下文过期，Label 绝不能引用旧/错 Snapshot。
                metrics.snapshotFailed("manual")
                waiter.callback(MarkResult(false, saved.nodes, "采集期间上下文已变化，未生成标注"))
                scheduler.finishTask(task.taskId)
                return
            }
            val labelled = Labels.markPage(this, saved.id, waiter.label, source = Labels.SOURCE_MANUAL)
            if (labelled && waiter.label == Labels.AD) {
                val minutes = CollectorPolicy.backfillWindowMinutes(this)
                if (minutes > 0) {
                    // 先同步登记锚点，再后台扫描当天文件：扫描期间新保存的自动快照
                    // 由 applyRuleLabelAndTimeline 继承，不会漏掉。
                    adAnchor = AdAnchor(
                        snapshotId = saved.id,
                        sceneId = scene.id,
                        pkg = scene.pkg,
                        anchorTs = saved.ts,
                        windowMs = minutes * 60_000L,
                        normalizedText = AdTimeline.normalizedVisibleText(draft.nodes),
                    )
                }
                val sceneCopy = scene
                val snapCopy = saved
                val nodesCopy = draft.nodes
                runCatching { backfillExecutor.execute { runCatching { backfillAdTimeline(sceneCopy, snapCopy, nodesCopy) } } }
            }
            metrics.checkSucceeded(elapsedMs(startedNs), draft.nodes.length(), roots.windows, draft.roots.length())
            if (!labelled) {
                metrics.writeFailure()
                metrics.snapshotFailed("manual")
                waiter.callback(MarkResult(false, saved.nodes, "标注写入失败，请重试"))
            } else {
                metrics.snapshotSaved("manual")
                metrics.saveDecision(
                    ChangeDetector.primaryChangeType(ChangeDetector.compare(runtime.baseline, draft.view).flags),
                    "manual",
                )
                count += 1
                lastPackage = pkg
                lastAt = System.currentTimeMillis()
                waiter.callback(MarkResult(true, saved.nodes, "已标记 ${labelLabel(waiter.label)} · ${saved.nodes} 节点"))
            }
            metrics.flush(this)
            scheduler.finishTask(task.taskId)
        } catch (t: Throwable) {
            metrics.checkFailed(elapsedMs(startedNs), "manual_exception")
            metrics.manualCandidate()
            metrics.snapshotFailed("manual")
            waiter.callback(MarkResult(false, 0, "抓取失败：${t.javaClass.simpleName}"))
            scheduler.finishTask(task.taskId)
        } finally {
            roots?.roots?.forEach { runCatching { it.recycle() } }
        }
    }

    private fun notifyManualFailures(tasks: List<CollectionTask>, detail: String) {
        tasks.filter { it.kind == TaskKind.MANUAL }.forEach { task ->
            val waiter = synchronized(manualLock) { waiters.remove(task.manualToken ?: -1L) } ?: return@forEach
            runCatching { waiter.callback(MarkResult(false, 0, detail)) }
        }
    }

    /** 复制全部节点 JSON 到剪贴板：走同一套抓树，但不保存快照、不写标签。 */
    private fun executeCopyNodes(task: CollectionTask, waiter: ManualWaiter) {
        val decision = try {
            checkEligibility(task)
        } catch (t: Throwable) {
            EligibilityDecision(EligibilityResult.SERVICE_UNAVAILABLE, null, "permission_or_context_lost")
        }
        if (decision.result != EligibilityResult.ELIGIBLE) {
            waiter.callback(MarkResult(false, 0, manualRejectDetail(decision.result)))
            scheduler.finishTask(task.taskId)
            return
        }
        val pkg = decision.pkg!!
        val generation = synchronized(stateLock) { runtime.generation }
        if (SystemClock.elapsedRealtime() > task.deadlineElapsedMs) {
            waiter.callback(MarkResult(false, 0, "读取超时，请重试"))
            scheduler.finishTask(task.taskId)
            return
        }
        scheduler.markEvaluating(task.taskId)
        var roots: WindowRoots? = null
        try {
            roots = collectRoots(pkg)
            if (roots.evidence?.isUsableRootSet(pkg) != true || roots.roots.isEmpty()) {
                waiter.callback(MarkResult(false, 0, "未读取到节点"))
                scheduler.finishTask(task.taskId)
                return
            }
            val draft = Capture.buildDraft(
                this, roots.roots, pkg,
                cancelled = { task.cancelled || scheduler.currentTask()?.taskId != task.taskId },
                deadlineElapsedMs = task.deadlineElapsedMs,
            )
            if (draft == null) {
                waiter.callback(MarkResult(false, 0, "读取节点失败，请重试"))
                scheduler.finishTask(task.taskId)
                return
            }
            val sceneIdNow = synchronized(stateLock) { runtime.scene?.id }
            val valid = if (sceneIdNow != null) {
                isContextStillValid(task, pkg, sceneIdNow, generation)
            } else {
                !task.cancelled && !scheduler.isStopped() &&
                    foregroundEvidence()?.active?.rootPackage == pkg
            }
            if (!valid) {
                waiter.callback(MarkResult(false, draft.nodes.length(), "采集期间上下文已变化，请重试"))
                scheduler.finishTask(task.taskId)
                return
            }
            val json = draft.nodes.toString(2)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm == null) {
                waiter.callback(MarkResult(false, draft.nodes.length(), "剪贴板不可用"))
            } else {
                cm.setPrimaryClip(ClipData.newPlainText("skipflow-nodes", json))
                waiter.callback(MarkResult(true, draft.nodes.length(), "已复制 ${draft.nodes.length()} 节点"))
            }
            scheduler.finishTask(task.taskId)
        } catch (t: Throwable) {
            waiter.callback(MarkResult(false, 0, "抓取失败：${t.javaClass.simpleName}"))
            scheduler.finishTask(task.taskId)
        } finally {
            roots?.roots?.forEach { runCatching { it.recycle() } }
        }
    }

    private fun manualRejectDetail(result: EligibilityResult): String = when (result) {
        EligibilityResult.NOT_IN_ALLOWLIST -> "当前应用不在采集白名单"
        EligibilityResult.USER_PAUSED -> "采集总开关已关闭"
        EligibilityResult.NO_ACTIVE_WINDOW -> "当前没有可确认的目标窗口"
        EligibilityResult.PACKAGE_UNCONFIRMED -> "无法确认前台应用，未生成标注"
        EligibilityResult.WINDOW_PACKAGE_MISMATCH -> "窗口归属不一致，未生成标注"
        EligibilityResult.SCENE_CLOSED -> "采集上下文已变化，请重试"
        else -> "采集服务暂不可用"
    }

    private fun labelLabel(label: String): String = when (label) {
        Labels.AD -> "广告"
        Labels.NOT_AD -> "非广告"
        else -> "不确定"
    }

    // ------------------------------------------------------------ node collection

    private fun collectRoots(fgPkg: String): WindowRoots {
        val out = ArrayList<AccessibilityNodeInfo>(4)
        val wins = runCatching { windows }.getOrNull() ?: emptyList()
        var activeWindowId: Int? = null
        var appWindowCount = 0
        val appEvidence = ArrayList<WindowEvidence>()
        for (win in wins) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            appWindowCount += 1
            val root = runCatching { win.root }.getOrNull()
            val pkg = root?.packageName?.toString()
            appEvidence.add(WindowEvidence(true, pkg))
            if (root == null || pkg.isNullOrBlank()) {
                // 任一应用窗口根节点归属无法确认：fail-closed。
                runCatching { root?.recycle() }
                out.forEach { runCatching { it.recycle() } }
                return WindowRoots(emptyList(), null, appWindowCount,
                    ForegroundEvidence(WindowEvidence(true, pkg), emptyList())
                )
            }
            if (pkg == packageName) {
                runCatching { root.recycle() }
                continue
            }
            if (pkg != fgPkg) {
                runCatching { root.recycle() }
                continue
            }
            out.add(root)
            if (win.isActive) activeWindowId = win.id
        }
        val activeWin = wins.firstOrNull { it.isActive }
        val activeEvidence = activeWin?.let { win ->
            val root = runCatching { win.root }.getOrNull()
            val pkg = root?.packageName?.toString()
            runCatching { root?.recycle() }
            WindowEvidence(win.type == AccessibilityWindowInfo.TYPE_APPLICATION, pkg)
        }
        val evidence = ForegroundEvidence(activeEvidence, appEvidence)
        if (out.isEmpty()) return WindowRoots(emptyList(), null, appWindowCount, evidence)
        return WindowRoots(out, activeWindowId, appWindowCount, evidence)
    }



    private fun nextIntervalForCurrentState(highChange: Boolean): Long {
        val stable = synchronized(stateLock) { runtime.stableChecks }
        return runCatching {
            DefaultStrategy.suggestNextInterval(CollectionContext(stable, highChange, true))
        }.getOrDefault(DefaultStrategy.BASE_INTERVAL_MS)
    }

    private fun elapsedMs(startedNs: Long): Long = (System.nanoTime() - startedNs) / 1_000_000

}

private fun ForegroundEvidence.isUsableRootSet(pkg: String): Boolean {
    val active = active ?: return false
    if (!active.isApplication || active.rootPackage != pkg) return false
    if (applicationWindows.any { it.rootPackage.isNullOrBlank() }) return false
    return applicationWindows.any { it.rootPackage == pkg }
}
