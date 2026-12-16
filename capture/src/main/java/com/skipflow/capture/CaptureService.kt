package com.skipflow.capture

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.util.Log
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** 一次「标记广告」的结果，交给悬浮条显示。 */
data class MarkResult(
    val ok: Boolean,
    /** 抓到的节点数。 */
    val nodes: Int,
    /** 一句话说明，直接显示。 */
    val detail: String,
)

/**
 * 采集服务：界面变化时自动抓节点树，也是悬浮条点「标记」时的执行者。
 *
 * 触发策略（三层，避免漏抓也避免刷爆）：
 * 1. 事件驱动：窗口状态变化 / 内容变化 / 点击 / 滚动时抓
 * 2. 节流：两次抓取至少间隔 [MIN_GAP_MS]，滚动时尤其容易连续触发
 * 3. 兜底：完全静止的页面不产生事件，靠定时轮询补（和主 App 的看门狗同一思路）
 *
 * 关键：必须带 flagIncludeNotImportantViews（见 accessibility_service_config.xml），
 * 否则广告浮层在节点树里不存在，采到的数据会系统性缺失广告。
 */
class CaptureService : AccessibilityService() {

    companion object {
        /** 两次自动抓取的最小间隔。滚动时内容事件极密集，不节流会写出巨量重复快照。 */
        private const val MIN_GAP_MS = 600L

        /** 静止页面的兜底轮询间隔。 */
        private const val POLL_MS = 2_000L

        /** UI 状态镜像；实际策略始终以 CollectorPolicy 持久化值为准。 */
        @Volatile
        var enabled: Boolean = false

        /** 已抓取的快照数，供界面显示。 */
        @Volatile
        var count: Int = 0

        @Volatile
        var lastPackage: String = ""

        @Volatile
        var lastAt: Long = 0L

        @Volatile
        var instance: CaptureService? = null

        /** 写一条失败诊断，事后可分析「哪类页面读不到节点树」。 */
        internal fun recordMiss(ctx: android.content.Context, obj: JSONObject) {
            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(java.util.Date())
            Jsonl.append(ctx, "miss-$day.jsonl", obj.toString() + "\n")
        }
    }

    private data class Scene(val id: String, val pkg: String, val startAt: Long, var seq: Long = 0, var count: Int = 0)
    private var scene: Scene? = null

    private var lastCaptureAt = 0L
    private val busy = AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())

    /**
     * 采集用的后台线程（单线程）。
     *
     * **为什么必须有它**：遍历节点树的每一次 `getChild()` 都是一次跨进程 IPC，
     * 抖音那种 160+ 节点、深度 30+ 的树光遍历就要几百毫秒到几秒；再叠上
     * 构造大 JSON 和写 MediaStore，全放在主线程必然 ANR（"等待应用响应"弹窗）。
     * 单线程而不是线程池：采集本身要串行，多线程只会互相抢 IPC。
     */
    private var worker: java.util.concurrent.ExecutorService = newWorker()

    private fun newWorker(): java.util.concurrent.ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "capture-worker").apply { isDaemon = true }
        }


    private val poll = object : Runnable {
        override fun run() {
            // 先排下一次，再干活：这次抓取就算抛异常，轮询链也不会断。
            // 1.3.0 是在抓完才 postDelayed，一次异常就永久停摆 —— 实测过。
            handler.postDelayed(this, POLL_MS)
            runCatching { capture("poll") }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        CollectorPolicy.pruneUninstalled(this)
        enabled = CollectorPolicy.enabled(this)
        // 服务被系统杀掉再拉起时，busy 可能还停在 true（上一次的中途回调已丢失），
        // 不清掉的话所有后续标记都会报「上次还没抓完」。
        busy.set(false)
        // worker 可能在上次解绑时被 shutdown，这里重建一个可用的。
        if (worker.isShutdown) worker = newWorker()
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, POLL_MS)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // 自己 App 的界面不采：会和目标应用的数据混在一起
        if (event.packageName?.toString() == packageName) return
        runCatching { capture("event:${event.eventType}") }
    }

    override fun onInterrupt() = Unit

    /** Called immediately after allowlist or master switch changes. */
    fun refreshPolicy() {
        enabled = CollectorPolicy.enabled(this)
        worker.execute {
            val fg = foregroundPackage()
            if (!CollectorPolicy.allows(this, fg) || (scene != null && scene?.pkg != fg)) closeScene(
                when { !enabled -> "service_stopped"; fg.isNullOrBlank() -> "permission_or_context_lost"; else -> "left_allowlist" },
            )
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        // 关掉 worker：线程池不显式 shutdown 会一直挂着，服务被反复重启时越积越多。
        runCatching { worker.shutdownNow() }
        // busy 可能停在 true（上一次任务被中断，回调没机会复位），
        // 不清掉的话下次连上后所有采集都会被判成「上次还没抓完」。
        busy.set(false)
        Jsonl.closeAll()
        closeScene("service_stopped")
        instance = null
        super.onDestroy()
    }

    /**
     * 用户主动关闭无障碍服务时的清理。
     *
     * 系统在这里之后可能不再调用 onDestroy（取决于解绑方式），
     * 所以资源释放也挂一份在这里。
     */
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        closeScene("service_stopped")
        runCatching { worker.shutdownNow() }
        busy.set(false)
        Jsonl.closeAll()
        return super.onUnbind(intent)
    }

    // ------------------------------------------------------------ 自动采集

    /**
     * 自动采集入口。**只做节流判断，真正的遍历与写盘都扔到 [worker]**。
     *
     * 这里在 `onAccessibilityEvent` 的调用栈里，绝对不能做重活 ——
     * 无障碍事件是串行分发的，主线程卡住会连带把系统的事件分发也拖住。
     */
    private fun capture(reason: String) {
        if (!CollectorPolicy.enabled(this)) return
        // 当天数据到上限就停自动采集。手动标记不受影响 —— 那是用户主动操作。
        if (Capture.overDailyLimit(this)) {
            if (BuildConfig.DEBUG) Log.w("CaptureService", "当天采集量已达上限，暂停自动采集")
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastCaptureAt < MIN_GAP_MS) return
        // busy 在进入后台线程前就想占住，避免事件风暴时排出一堆任务
        if (!busy.compareAndSet(false, true)) return
        runCatching {
            worker.execute { runCatching { captureOnWorker(reason) }.also { busy.set(false) } }
        }.onFailure { busy.set(false) }
    }

    /** 真正抓一次快照。**只在 [worker] 线程上跑**。 */
    private fun captureOnWorker(reason: String) {
        val fg = runCatching { foregroundPackage() }.getOrNull()
        if (!CollectorPolicy.allows(this, fg)) {
            closeScene(if (fg.isNullOrBlank()) "permission_or_context_lost" else "left_allowlist")
            return
        }
        val pkg = fg ?: return
        val activeScene = ensureScene(pkg)
        val roots = runCatching { collectRoots(pkg) }.getOrDefault(emptyList())
        if (roots.isEmpty()) { closeScene("permission_or_context_lost"); return }
        if (foregroundPackage() != pkg || !CollectorPolicy.allows(this, pkg)) {
            roots.forEach { runCatching { it.recycle() } }
            closeScene("permission_or_context_lost")
            return
        }
        try {
            val metrics = resources.displayMetrics
            val snap = Capture.snapshot(
                ctx = this,
                roots = roots,
                fgPkg = pkg,
                frameW = metrics.widthPixels,
                frameH = metrics.heightPixels,
                sceneId = activeScene.id,
                seq = activeScene.seq + 1,
                source = "auto",
                eventType = reason,
            )
            if (snap != null) {
                lastCaptureAt = System.currentTimeMillis()
                count += 1
                lastPackage = fg
                lastAt = System.currentTimeMillis()
                activeScene.seq += 1
                activeScene.count += 1
                writeScene(activeScene, open = true)
            }
        } finally {
            roots.forEach { runCatching { it.recycle() } }
        }
    }

    // ------------------------------------------------------------ 手动标记

    /**
     * 悬浮条点「标记广告」时调用：抓当前前台节点树 + 立刻写标注。
     *
     * 手动标记也必须通过白名单和窗口归属校验；上下文不明确时不写快照或标签。
     */
    fun captureAndMark(callback: (MarkResult) -> Unit) {
        if (!CollectorPolicy.enabled(this)) { callback(MarkResult(false, 0, "采集总开关已关闭")); return }
        if (!busy.compareAndSet(false, true)) {
            callback(MarkResult(false, 0, "上次还没抓完"))
            return
        }
        // 同样把重活扔到后台线程；回调再切回主线程给悬浮条更新 UI。
        runCatching {
            worker.execute {
                runCatching { attemptMark(callback) }
                    .onFailure {
                        busy.set(false)
                        handler.post { callback(MarkResult(false, 0, it.message ?: "抓取失败")) }
                    }
            }
        }.onFailure {
            busy.set(false)
            callback(MarkResult(false, 0, "任务队列已满"))
        }
    }

    private fun attemptMark(callback: (MarkResult) -> Unit) {
        val fg = runCatching { foregroundPackage() }.getOrNull()
        if (!CollectorPolicy.allows(this, fg)) {
            closeScene(if (fg.isNullOrBlank()) "permission_or_context_lost" else "left_allowlist")
            busy.set(false)
            handler.post { callback(MarkResult(false, 0, "当前应用不在采集白名单")) }
            return
        }
        val pkg = fg ?: run { busy.set(false); handler.post { callback(MarkResult(false, 0, "无法确认前台应用")) }; return }
        val activeScene = ensureScene(pkg)
        val roots = runCatching { collectRoots(pkg) }.getOrDefault(emptyList())
        if (foregroundPackage() != pkg || !CollectorPolicy.allows(this, pkg)) {
            roots.forEach { runCatching { it.recycle() } }
            closeScene("permission_or_context_lost")
            busy.set(false)
            handler.post { callback(MarkResult(false, 0, "采集上下文已变化")) }
            return
        }
        val metrics = resources.displayMetrics
        val snap = if (roots.isEmpty()) {
            null
        } else {
            runCatching {
                Capture.snapshot(
                    ctx = this,
                    roots = roots,
                    fgPkg = pkg,
                    frameW = metrics.widthPixels,
                    frameH = metrics.heightPixels,
                    sceneId = activeScene.id,
                    seq = activeScene.seq + 1,
                    source = "manual",
                    eventType = "manual_mark",
                )
            }.getOrNull()
        }
        roots.forEach { runCatching { it.recycle() } }

        if (snap != null && snap.nodes > 0) {
            activeScene.seq += 1
            activeScene.count += 1
            writeScene(activeScene, open = true)
            finishMark(snap.id, snap.nodes, activeScene.id, callback)
            return
        }
        if (roots.isEmpty()) closeScene("permission_or_context_lost")
        busy.set(false)
        handler.post { callback(MarkResult(false, 0, "未读取到可确认的节点，未生成标注")) }
    }

    private fun finishMark(id: String, nodes: Int, sceneId: String, callback: (MarkResult) -> Unit) {
        runCatching { Labels.mark(this, id, Labels.AD, sceneId) }
        count += 1
        lastAt = System.currentTimeMillis()
        busy.set(false)
        val detail = "$nodes 节点"
        // 当前在 worker 线程，悬浮条更新 UI 必须切回主线程
        handler.post { callback(MarkResult(true, nodes, detail)) }
    }

    // ------------------------------------------------------------ 节点收集

    /**
     * 取所有窗口的根节点。
     *
     * 只收应用窗口，并逐根校验包名；系统弹窗、输入法和无障碍悬浮窗不会进入快照。
     */
    private fun collectRoots(fgPkg: String): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(4)
        val windows = runCatching { windows }.getOrNull() ?: emptyList()
        for (win in windows) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = runCatching { win.root }.getOrNull() ?: continue
            val pkg = root.packageName?.toString()
            if (pkg == packageName) {
                runCatching { root.recycle() }
                continue
            }
            if (pkg != fgPkg) {
                runCatching { root.recycle() }
                continue
            }
            out.add(root)
        }
        return out
    }

    private fun foregroundPackage(): String? {
        val wins = runCatching { windows }.getOrNull() ?: emptyList()
        val active = wins.firstOrNull { it.isActive }
        if (active != null) {
            if (active.type != AccessibilityWindowInfo.TYPE_APPLICATION) return null
            val root = runCatching { active.root }.getOrNull()
            val pkg = root?.packageName?.toString()
            runCatching { root?.recycle() }
            if (!pkg.isNullOrBlank()) return pkg
        }
        return null
    }

    private fun ensureScene(pkg: String): Scene {
        scene?.takeIf { it.pkg == pkg }?.let { return it }
        closeScene("app_switched")
        val created = Scene(java.util.UUID.randomUUID().toString(), pkg, System.currentTimeMillis())
        scene = created
        writeScene(created, open = true)
        return created
    }

    private fun closeScene(reason: String) {
        val old = scene ?: return
        writeScene(old, open = false, reason = reason)
        scene = null
    }

    private fun writeScene(value: Scene, open: Boolean, reason: String? = null) {
        val now = System.currentTimeMillis()
        val obj = JSONObject().apply {
            put("schemaVersion", 2); put("id", value.id); put("pkg", value.pkg)
            put("startAt", value.startAt); put("endAt", if (open) JSONObject.NULL else now)
            put("snapshotCount", value.count); put("firstSeq", if (value.count > 0) 1 else JSONObject.NULL)
            put("lastSeq", if (value.count > 0) value.seq else JSONObject.NULL)
            put("status", if (open) "open" else "closed"); put("endReason", reason ?: JSONObject.NULL)
        }
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        Jsonl.append(this, "scenes-$day.jsonl", obj.toString() + "\n")
    }

}
