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

        /** 手动标记读不到树时，允许沿用多久以内的自动快照。 */
        private const val FALLBACK_AGE_MS = 6_000L

        /** 手动标记读不到树时，隔多久重试一次。 */
        private const val RETRY_DELAY_MS = 160L

        /** 抓取开关。关闭后仍保持服务连接，只是不写文件。 */
        @Volatile
        var enabled: Boolean = true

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

    /** 最近一次成功抓取的快照，手动标记读不到树时兜底用。 */
    private data class Good(val id: String, val pkg: String, val nodes: Int, val at: Long)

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

    @Volatile
    private var lastGood: Good? = null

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

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        // 关掉 worker：线程池不显式 shutdown 会一直挂着，服务被反复重启时越积越多。
        runCatching { worker.shutdownNow() }
        // busy 可能停在 true（上一次任务被中断，回调没机会复位），
        // 不清掉的话下次连上后所有采集都会被判成「上次还没抓完」。
        busy.set(false)
        Jsonl.closeAll()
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
        if (!enabled) return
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
        if (!enabled) return
        val fg = runCatching { foregroundPackage() }.getOrNull() ?: return
        // 自己 App 的界面（含悬浮条）不采
        if (fg == packageName) return
        val roots = runCatching { collectRoots(fg) }.getOrDefault(emptyList())
        if (roots.isEmpty()) return
        try {
            val metrics = resources.displayMetrics
            val snap = Capture.snapshot(
                ctx = this,
                roots = roots,
                fgPkg = fg,
                frameW = metrics.widthPixels,
                frameH = metrics.heightPixels,
                note = reason,
            )
            if (snap != null) {
                lastCaptureAt = System.currentTimeMillis()
                count += 1
                lastPackage = fg
                lastAt = System.currentTimeMillis()
                lastGood = Good(snap.id, fg, snap.nodes, lastAt)
            }
        } finally {
            roots.forEach { runCatching { it.recycle() } }
        }
    }

    // ------------------------------------------------------------ 手动标记

    /**
     * 悬浮条点「标记广告」时调用：抓当前前台节点树 + 立刻写标注。
     *
     * 和定时采集的区别：不受节流限制（用户点的这一下一定落盘），
     * 而且读不到树时有三级兜底，绝不静默丢掉用户这一次操作：
     * 1. 现在抓 → 2. 160ms 后重抓一次 → 3. 沿用 6 秒内的自动快照
     * 4. 全都拿不到：写一条 n=0 的空快照 + 诊断，标注照样落盘
     */
    fun captureAndMark(callback: (MarkResult) -> Unit) {
        if (!busy.compareAndSet(false, true)) {
            callback(MarkResult(false, 0, "上次还没抓完"))
            return
        }
        // 同样把重活扔到后台线程；回调再切回主线程给悬浮条更新 UI。
        runCatching {
            worker.execute {
                runCatching { attemptMark(0, callback) }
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

    private fun attemptMark(attempt: Int, callback: (MarkResult) -> Unit) {
        val fg = runCatching { foregroundPackage() }.getOrNull()
        val roots = if (fg.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching { collectRoots(fg) }.getOrDefault(emptyList())
        }
        val metrics = resources.displayMetrics
        val snap = if (roots.isEmpty()) {
            null
        } else {
            runCatching {
                Capture.snapshot(
                    ctx = this,
                    roots = roots,
                    fgPkg = fg ?: "",
                    frameW = metrics.widthPixels,
                    frameH = metrics.heightPixels,
                    note = "mark",
                )
            }.getOrNull()
        }
        roots.forEach { runCatching { it.recycle() } }

        if (snap != null && snap.nodes > 0) {
            finishMark(snap.id, snap.nodes, callback)
            return
        }

        // 读不到：窗口切换的那一拍常常是空的，重试一次。
        // 注意用 sleep 而不是 handler.postDelayed：后者会把重试拉回主线程，
        // 又变成主线程遍历节点树（就是这次 ANR 的成因）。
        if (attempt < 1) {
            runCatching { Thread.sleep(RETRY_DELAY_MS) }
            attemptMark(attempt + 1, callback)
            return
        }

        // 还是空：用刚抓到的自动快照（同一前台应用，几秒内）
        val good = lastGood
        val age = if (good != null) System.currentTimeMillis() - good.at else Long.MAX_VALUE
        if (good != null && age <= FALLBACK_AGE_MS && (fg.isNullOrBlank() || good.pkg == fg)) {
            finishMark(good.id, good.nodes, callback, staleMs = age)
            return
        }

        // 彻底读不到：空快照 + 标注 + 诊断，这次操作照样记下来
        val diag = diagnostics(fg, roots.size)
        val empty = runCatching {
            Capture.emptySnapshot(
                ctx = this,
                fgPkg = fg ?: "?",
                frameW = metrics.widthPixels,
                frameH = metrics.heightPixels,
                note = diag,
            )
        }.getOrNull()
        runCatching { Labels.mark(this, empty?.id ?: "", Labels.AD, "empty=$diag") }
        runCatching {
            recordMiss(this, JSONObject().apply {
                put("at", System.currentTimeMillis())
                put("pkg", fg ?: "?")
                put("diag", diag)
                put("snapshot", empty?.id ?: "")
                put("enabled", enabled)
            })
        }
        lastAt = System.currentTimeMillis()
        busy.set(false)
        val msg = if (empty != null) "没有节点，已记日志" else "没有节点"
        handler.post { callback(MarkResult(false, 0, msg)) }
    }

    private fun finishMark(id: String, nodes: Int, callback: (MarkResult) -> Unit, staleMs: Long = 0L) {
        runCatching {
            Labels.mark(
                this, id, Labels.AD,
                if (staleMs > 0) "fallback_age=${staleMs}ms" else "",
            )
        }
        count += 1
        lastAt = System.currentTimeMillis()
        busy.set(false)
        val detail = if (staleMs > 0) {
            "$nodes 节点 · 沿用 ${staleMs / 100 / 10.0}s 前"
        } else {
            "$nodes 节点"
        }
        // 当前在 worker 线程，悬浮条更新 UI 必须切回主线程
        handler.post { callback(MarkResult(true, nodes, detail)) }
    }

    // ------------------------------------------------------------ 节点收集

    /**
     * 取所有窗口的根节点。
     *
     * 不能只用 rootInActiveWindow：广告浮层常在自己的窗口里，
     * 只看活动窗口会漏掉。这和主 App 的做法一致。
     */
    private fun collectRoots(fgPkg: String): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(4)
        val windows = runCatching { windows }.getOrNull() ?: emptyList()
        for (win in windows) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                win.type != AccessibilityWindowInfo.TYPE_SYSTEM
            ) continue
            val root = runCatching { win.root }.getOrNull() ?: continue
            val pkg = root.packageName?.toString()
            if (pkg == packageName) {
                runCatching { root.recycle() }
                continue
            }
            // 非活动窗口只收当前前台应用的，避免把后台窗口也抓进来
            if (!win.isActive && pkg != fgPkg) {
                runCatching { root.recycle() }
                continue
            }
            out.add(root)
        }
        if (out.isEmpty()) {
            // 最后再试活动窗口。注意排除自己：悬浮条本身也是窗口，
            // 点到悬浮条的瞬间活动窗口可能就是它。
            val active = runCatching { rootInActiveWindow }.getOrNull()
            if (active != null) {
                if (active.packageName?.toString() == packageName) {
                    runCatching { active.recycle() }
                } else {
                    out.add(active)
                }
            }
        }
        return out
    }

    private fun foregroundPackage(): String? {
        val wins = runCatching { windows }.getOrNull() ?: emptyList()
        val active = wins.firstOrNull { it.isActive }
        if (active != null) {
            val root = runCatching { active.root }.getOrNull()
            val pkg = root?.packageName?.toString()
            runCatching { root?.recycle() }
            if (!pkg.isNullOrBlank()) return pkg
        }
        return runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
    }

    /**
     * 失败诊断：窗口构成 + 类型 + 是不是活动的 + 根节点有几个子节点。
     *
     * 加 childCount 是因为「读不到节点」有两种完全不同的原因：
     * 根节点有子节点但全被过滤掉（页面真的没有可读文字），
     * 和根节点本来就 0 个子节点（窗口没暴露内容 / 被系统挡了）。
     * 只有这一位能区分，所以一定得记下来。
     */
    private fun diagnostics(fg: String?, rootCount: Int): String {
        val wins = runCatching { windows }.getOrNull() ?: emptyList()
        val desc = wins.joinToString(",") { w ->
            val t = when (w.type) {
                AccessibilityWindowInfo.TYPE_APPLICATION -> "app"
                AccessibilityWindowInfo.TYPE_SYSTEM -> "sys"
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "ime"
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "ovl"
                else -> w.type.toString()
            }
            val meta = runCatching {
                val r = w.root
                val pkg = r?.packageName?.toString()?.substringAfterLast('.') ?: "?"
                val kids = r?.childCount ?: -1
                runCatching { r?.recycle() }
                ":$pkg:$kids"
            }.getOrDefault("")
            "$t${if (w.isActive) "*" else ""}$meta"
        }
        return "fg=${fg ?: "-"} roots=$rootCount win=${wins.size}[$desc]"
    }
}
