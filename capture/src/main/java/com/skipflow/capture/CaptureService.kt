package com.skipflow.capture

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一次复制的结果，交给悬浮条显示。 */
data class MarkResult(
    val ok: Boolean,
    val nodes: Int,
    val detail: String,
)

/**
 * 极简节点复制服务。
 *
 * 悬浮窗点「复制全部节点」时，抓当前前台应用的完整无障碍节点树并写入
 * `Download/DSH-Go/capture/nodes-<时间>.json`，再把**文件路径**放进剪贴板
 * （完整 JSON 往往几十 KB，粘不进对话输入框；路径很短）。
 * 不自动采集、不调度、不写标签、不回填。
 */
class CaptureService : AccessibilityService() {

    companion object {
        @Volatile var instance: CaptureService? = null
        // Environment.DIRECTORY_DOWNLOADS 是 Java 常量，Kotlin const 不认，用 val
        private val REL_DIR = "${Environment.DIRECTORY_DOWNLOADS}/DSH-Go/capture"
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

    /** 抓当前前台应用节点树，保存 JSON 文件并把路径复制到剪贴板，回调在主线程执行。 */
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
                val ts = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
                val saved = runCatching { saveNodesJson(json, "nodes-$ts.json") }
                    .getOrElse { e ->
                        mainHandler.post {
                            callback(MarkResult(false, draft.nodes.length(), "保存失败：${e.javaClass.simpleName}"))
                        }
                        return@Thread
                    }
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (cm == null) {
                    mainHandler.post { callback(MarkResult(false, draft.nodes.length(), "剪贴板不可用")) }
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("skipflow-nodes-path", saved.path))
                    mainHandler.post {
                        callback(MarkResult(true, draft.nodes.length(), "已保存 ${saved.name}（路径已复制）"))
                    }
                }
            } catch (t: Throwable) {
                mainHandler.post { callback(MarkResult(false, 0, "抓取失败：${t.javaClass.simpleName}")) }
            } finally {
                roots.forEach { runCatching { it.recycle() } }
            }
        }.apply { isDaemon = true }.start()
    }

    private data class SavedFile(val name: String, val path: String)

    /** 写入公共下载目录 `Download/DSH-Go/capture/<name>`，返回文件名与可读路径。 */
    private fun saveNodesJson(json: String, displayName: String): SavedFile {
        val bytes = json.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                // octet-stream 没有对应扩展名，MediaStore 不会改写 .json 后缀
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, "$REL_DIR/")
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore 拒绝创建")
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("openOutputStream 返回空")
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "DSH-Go/capture",
            )
            dir.mkdirs()
            File(dir, displayName).writeBytes(bytes)
        }
        return SavedFile(displayName, "/sdcard/$REL_DIR/$displayName")
    }
}
