package com.skipflow.capture

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** 一次复制的结果，交给悬浮条显示。 */
data class MarkResult(
    val ok: Boolean,
    val nodes: Int,
    val detail: String,
)

/**
 * 极简节点复制服务。
 *
 * 只做一件事：悬浮窗点「复制全部节点」时，抓当前前台应用的完整无障碍节点树，
 * 以 JSON 写入系统剪贴板。不自动采集、不调度、不落盘、不写标签、不回填。
 */
class CaptureService : AccessibilityService() {

    companion object {
        @Volatile var instance: CaptureService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** 抓当前前台应用节点树并写入剪贴板，回调在主线程执行。 */
    fun captureAndCopyNodes(callback: (MarkResult) -> Unit) {
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val roots = ArrayList<AccessibilityNodeInfo>(4)
            var fgPkg: String? = null
            try {
                val wins = runCatching { windows }.getOrNull().orEmpty()
                val activeWin = wins.firstOrNull { it.isActive }
                if (activeWin == null) {
                    mainHandler.post { callback(MarkResult(false, 0, "没有活动窗口")) }
                    return@Thread
                }
                val activeRoot = runCatching { activeWin.root }.getOrNull()
                fgPkg = activeRoot?.packageName?.toString()
                runCatching { activeRoot?.recycle() }
                if (fgPkg.isNullOrBlank()) {
                    mainHandler.post { callback(MarkResult(false, 0, "无法确定前台应用")) }
                    return@Thread
                }
                for (win in wins) {
                    if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val root = runCatching { win.root }.getOrNull() ?: continue
                    val pkg = runCatching { root.packageName?.toString() }.getOrNull()
                    if (pkg == fgPkg) {
                        roots.add(root)
                    } else {
                        runCatching { root.recycle() }
                    }
                }
                if (roots.isEmpty()) {
                    mainHandler.post { callback(MarkResult(false, 0, "未读取到前台节点")) }
                    return@Thread
                }
                val draft = Capture.buildDraft(
                    roots = roots,
                    deadlineElapsedMs = SystemClock.elapsedRealtime() + 20_000L,
                )
                if (draft == null) {
                    mainHandler.post { callback(MarkResult(false, 0, "读取节点失败，请重试")) }
                    return@Thread
                }
                val json = draft.nodes.toString(2)
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (cm == null) {
                    mainHandler.post { callback(MarkResult(false, draft.nodes.length(), "剪贴板不可用")) }
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("skipflow-nodes", json))
                    mainHandler.post { callback(MarkResult(true, draft.nodes.length(), "已复制 ${draft.nodes.length()} 节点")) }
                }
            } catch (t: Throwable) {
                mainHandler.post { callback(MarkResult(false, 0, "抓取失败：${t.javaClass.simpleName}")) }
            } finally {
                roots.forEach { runCatching { it.recycle() } }
            }
        }.apply { isDaemon = true }.start()
    }
}
