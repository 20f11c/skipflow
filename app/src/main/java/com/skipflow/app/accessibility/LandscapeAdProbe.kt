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
    private var lastProbeAt = 0L

    fun clearFreshness() {
        at = 0L
    }

    fun request() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = SystemClock.uptimeMillis()
        if (inFlight || now - lastProbeAt < PROBE_INTERVAL_MS) return
        inFlight = true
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
                            val hw = result.hardwareBuffer
                            val bmp = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                            if (bmp != null) {
                                val r = LandscapeAdClassifier.classify(bmp)
                                button = r.first
                                text = r.second
                            }
                            try { hw.close() } catch (_: Throwable) {}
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
        isButton = button
        info = text
        seq++
        at = SystemClock.uptimeMillis()
        inFlight = false
    }

    /** 服务销毁时关闭执行器；之后不会再有回调线程存活。 */
    fun close() {
        executor.shutdownNow()
    }

    companion object {
        const val PROBE_INTERVAL_MS = 1_200L
    }
}
