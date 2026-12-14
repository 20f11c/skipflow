// 横屏橙色按钮探测（截图路径）—— 从 DramaDetector 分离。
// 注意：本文件使用 AccessibilityService.takeScreenshot + Bitmap 做颜色统计，
// 属于任务书中「不得引入截图/视觉识别」约束需要评审的既有实现；本次只做职责分离，
// 未改变算法与阈值。是否移除需用户拍板（见交付说明中的问题清单）。
package com.skipflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Display
import java.util.concurrent.Executors

/**
 * 横屏「橙色按钮」广告探测：截图 + 颜色网格统计。
 *
 * 与原实现逐行等价：同样的采样步长、同样的阈值、同样的连通块判定。
 * 调用方只需 [request] 发起探测，之后读取 [seq] / [isButton] / [info] / [at]。
 * 探测在独立单线程 executor 上执行，不占主线程。
 */
class OrangeProbe(private val service: AccessibilityService) {

    companion object {
        private const val TAG = "OrangeProbe"

        const val ORANGE_SAMPLE_STEP = 4
        const val ORANGE_FILL_MIN = 0.80f
        const val ORANGE_MIN_WIDTH_FRAC = 0.25f
        const val ORANGE_MIN_HEIGHT_PX = 20
        const val ORANGE_MAX_HEIGHT_FRAC = 0.30f
        const val ORANGE_MIN_ASPECT = 2.5f
        const val ORANGE_MIN_CENTER_Y_FRAC = 0.30f
        const val ORANGE_CTA_FILL_MIN = 0.75f
        const val ORANGE_CTA_MIN_WIDTH_FRAC = 0.05f
        const val ORANGE_CTA_MAX_WIDTH_FRAC = 0.20f
        const val ORANGE_CTA_MIN_HEIGHT_FRAC = 0.03f
        const val ORANGE_CTA_MAX_HEIGHT_FRAC = 0.15f
        const val ORANGE_CTA_MIN_CENTER_X_FRAC = 0.75f
        const val ORANGE_CTA_MIN_CENTER_Y_FRAC = 0.80f
        const val ORANGE_MIN_CELLS = 4
        const val ORANGE_PROBE_INTERVAL_MS = 1_200L
    }

    private val probeExecutor = Executors.newSingleThreadExecutor()
    @Volatile var seq = 0L
        private set
    @Volatile var isButton = false
        private set
    @Volatile var info = ""
        private set
    @Volatile var at = 0L
        private set
    @Volatile private var probeInFlight = false
    private var lastProbeAt = 0L

    /** 新窗口切换时复位结果，避免沿用上一页的探测。 */
    fun reset() {
        at = 0L
    }

    fun request() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = SystemClock.uptimeMillis()
        if (probeInFlight || now - lastProbeAt < ORANGE_PROBE_INTERVAL_MS) return
        probeInFlight = true
        lastProbeAt = now
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                probeExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        var button = false
                        var description = "截图解析失败"
                        try {
                            val hw = result.hardwareBuffer
                            val bmp = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                            if (bmp != null) {
                                val r = computeOrangeBar(bmp)
                                button = r.first
                                description = r.second
                            }
                            try { hw.close() } catch (_: Throwable) {}
                        } catch (t: Throwable) {
                            Log.w(TAG, "橙色探测解析失败: $t")
                        } finally {
                            onResult(button, description)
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

    private fun onResult(isBtn: Boolean, message: String) {
        isButton = isBtn
        info = message
        seq++
        at = SystemClock.uptimeMillis()
        probeInFlight = false
    }

    private fun computeOrangeBar(src: Bitmap): Pair<Boolean, String> {
        val sw = try {
            val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
            Canvas(out).drawBitmap(src, 0f, 0f, null)
            out
        } catch (t: Throwable) {
            try { src.copy(Bitmap.Config.ARGB_8888, false) } catch (_: Throwable) { null }
        } ?: return false to "copy bitmap 失败"
        
        try {
            val w = sw.width
            val h = sw.height
            if (w <= 0 || h <= 0) return false to "截图尺寸异常"
            
            val step = ORANGE_SAMPLE_STEP
            val gw = (w + step - 1) / step
            val gh = (h + step - 1) / step
            val totalCells = gw * gh
            val grid = IntArray(totalCells)
            val row = IntArray(w)
            val accR = IntArray(gw)
            val accG = IntArray(gw)
            val accB = IntArray(gw)
            val accN = IntArray(gw)
            var orangeCells = 0
            var gy = 0
            
            for (y in 0 until h) {
                sw.getPixels(row, 0, w, 0, y, w, 1)
                for (gx in 0 until gw) {
                    val xs = gx * step
                    val xe = if (xs + step < w) xs + step else w
                    var sr = 0; var sg = 0; var sb = 0
                    for (x in xs until xe) {
                        val c = row[x]
                        sr += (c shr 16) and 0xFF
                        sg += (c shr 8) and 0xFF
                        sb += c and 0xFF
                    }
                    accR[gx] += sr; accG[gx] += sg; accB[gx] += sb; accN[gx] += xe - xs
                }
                if ((y + 1) % step == 0 || y == h - 1) {
                    val base = gy * gw
                    for (gx in 0 until gw) {
                        val n = accN[gx]
                        if (n > 0) {
                            val r = accR[gx] / n; val g = accG[gx] / n; val b = accB[gx] / n
                            if (r >= 140 && g in 40..200 && b <= 110 && r - b >= 70 && r >= g && g >= b) {
                                grid[base + gx] = (r shl 16) or (g shl 8) or b
                                orangeCells++
                            }
                        }
                        accR[gx] = 0; accG[gx] = 0; accB[gx] = 0; accN[gx] = 0
                    }
                    gy++
                }
            }
            
            if (orangeCells == 0) return false to "无橙色像素"
            
            // 连通块分析（简化版）
            val visited = BooleanArray(totalCells)
            // 复用同一个栈，避免每个连通块都新建大数组
            val stack = IntArray(orangeCells.coerceAtLeast(1))
            var bestSize = 0
            var barHit = false
            var ctaHit = false

            for (start in 0 until totalCells) {
                if (grid[start] == 0 || visited[start]) continue
                var sp = 0
                stack[sp++] = start
                visited[start] = true
                var size = 0
                var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE
                var x1 = -1; var y1 = -1
                
                while (sp > 0) {
                    val idx = stack[--sp]
                    size++
                    val cx = idx % gw; val cy = idx / gw
                    if (cx < x0) x0 = cx; if (cx > x1) x1 = cx
                    if (cy < y0) y0 = cy; if (cy > y1) y1 = cy
                    for (d in intArrayOf(-1, 1, -gw, gw)) {
                        val n = idx + d
                        if (n in 0 until totalCells && grid[n] != 0 && !visited[n]) {
                            if (d == -1 && cx == 0) continue
                            if (d == 1 && cx == gw - 1) continue
                            visited[n] = true
                            stack[sp++] = n
                        }
                    }
                }
                
                if (size < ORANGE_MIN_CELLS) continue
                if (size > bestSize) bestSize = size
                
                val bw = (x1 - x0 + 1) * step
                val bh = (y1 - y0 + 1) * step
                val fill = size.toFloat() / ((x1 - x0 + 1) * (y1 - y0 + 1))
                val aspect = bw.toFloat() / bh.toFloat().coerceAtLeast(1f)
                val centerYFrac = ((y0 + y1) / 2f * step) / h
                val centerXFrac = ((x0 + x1) / 2f * step) / w
                
                val isBarShape = fill >= ORANGE_FILL_MIN &&
                    bw >= w * ORANGE_MIN_WIDTH_FRAC &&
                    bh >= ORANGE_MIN_HEIGHT_PX &&
                    bh <= h * ORANGE_MAX_HEIGHT_FRAC &&
                    aspect >= ORANGE_MIN_ASPECT &&
                    centerYFrac >= ORANGE_MIN_CENTER_Y_FRAC
                    
                val isCtaShape = fill >= ORANGE_CTA_FILL_MIN &&
                    bw >= w * ORANGE_CTA_MIN_WIDTH_FRAC &&
                    bw <= w * ORANGE_CTA_MAX_WIDTH_FRAC &&
                    bh >= h * ORANGE_CTA_MIN_HEIGHT_FRAC &&
                    bh <= h * ORANGE_CTA_MAX_HEIGHT_FRAC &&
                    centerXFrac >= ORANGE_CTA_MIN_CENTER_X_FRAC &&
                    centerYFrac >= ORANGE_CTA_MIN_CENTER_Y_FRAC
                
                if (isBarShape) barHit = true
                if (isCtaShape) ctaHit = true
            }
            
            val info = "橙色块 $bestSize 格"
            return (barHit || ctaHit) to info
        } finally {
            sw.recycle()
        }
    }
}
