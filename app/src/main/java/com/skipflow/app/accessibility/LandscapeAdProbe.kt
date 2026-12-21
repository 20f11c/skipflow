package com.skipflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Display
import java.util.concurrent.Executors

/**
 * 横屏橙色按钮的截图探测：独立单线程执行器 + 节流 + 结果新鲜度。
 *
 * 从 DramaDetector 抽离，避免检测主类持有执行器生命周期；[close] 在服务销毁时调用。
 */
internal class LandscapeAdProbe(
    private val service: AccessibilityService,
    private val tag: String,
) {
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile var seq: Long = 0L
        private set
    @Volatile var isButton: Boolean = false
        private set
    @Volatile var info: String = ""
        private set
    @Volatile var at: Long = 0L
        private set
    @Volatile private var inFlight = false
    /** 发起时刻；系统始终不回调时用于超时复位，避免 inFlight 永久卡死（Kimi优化方案 §3.3）。 */
    @Volatile private var inFlightSince = 0L
    /** 关闭标志：close 后到达的旧回调必须丢弃，不得再写状态（Kimi优化方案 §3.3）。 */
    @Volatile private var closed = false
    private var lastProbeAt = 0L

    fun clearFreshness() {
        at = 0L
    }

    fun request() {
        if (closed) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = SystemClock.uptimeMillis()
        // 超时复位：系统可能因权限/资源原因永不回调；超过预算后允许下一次请求重新开始。
        if (inFlight && now - inFlightSince >= PROBE_TIMEOUT_MS) {
            inFlight = false
            Log.w(tag, "截图探测超时复位（${PROBE_TIMEOUT_MS}ms 无回调）")
        }
        if (inFlight || now - lastProbeAt < PROBE_INTERVAL_MS) return
        inFlight = true
        inFlightSince = now
        lastProbeAt = now
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        var button = false
                        var text = "截图解析失败"
                        try {
                            val r = useScreenshotResources(
                                acquireBuffer = { result.hardwareBuffer },
                                wrap = { hw -> Bitmap.wrapHardwareBuffer(hw, result.colorSpace) },
                                classify = { bmp -> LandscapeAdClassifier.classify(bmp) },
                                recycleBitmap = { bmp -> bmp.recycle() },
                                closeBuffer = { hw -> hw.close() },
                            )
                            button = r.first
                            text = r.second
                        } catch (t: Throwable) {
                            Log.w(tag, "橙色探测解析失败: $t")
                        } finally {
                            onResult(button, text)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        onResult(false, "截图失败 code=$errorCode")
                    }
                },
            )
        } catch (t: Throwable) {
            onResult(false, "调用截图异常")
        }
    }

    private fun onResult(button: Boolean, text: String) {
        // close 之后到达的回调一概丢弃，避免已关闭的探测结果污染新会话状态。
        if (closed) return
        isButton = button
        info = text
        seq++
        at = SystemClock.uptimeMillis()
        inFlight = false
        inFlightSince = 0L
    }

    /** 服务销毁时关闭执行器；之后不会再有回调线程存活或写状态。 */
    fun close() {
        closed = true
        inFlight = false
        executor.shutdownNow()
    }

    companion object {
        const val PROBE_INTERVAL_MS = 1_200L
        /** 探测超时预算：远大于正常截图耗时，但能在系统"永不回调"时及时自恢复。 */
        private const val PROBE_TIMEOUT_MS = 8_000L
    }
}

/** Always recycle wrapped bitmap (if created) and close HardwareBuffer even when wrap/classify throws. */
internal fun <H, B> useScreenshotResources(
    acquireBuffer: () -> H,
    wrap: (H) -> B?,
    classify: (B) -> Pair<Boolean, String>,
    recycleBitmap: (B) -> Unit,
    closeBuffer: (H) -> Unit,
): Pair<Boolean, String> {
    val hw = acquireBuffer()
    var bmp: B? = null
    return try {
        bmp = wrap(hw)
        if (bmp != null) classify(bmp) else false to "截图解析失败"
    } finally {
        val bitmapToRecycle = bmp
        if (bitmapToRecycle != null) runCatching { recycleBitmap(bitmapToRecycle) }
        runCatching { closeBuffer(hw) }
    }
}
