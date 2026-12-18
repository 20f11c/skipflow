package com.skipflow.app.accessibility

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace

/**
 * 横屏橙色按钮截图分类器（纯 Bitmap 像素分析，不依赖 AccessibilityService）。
 *
 * 逻辑与原 DramaDetector.computeOrangeBar 逐行一致：降采样网格 -> 橙色连通块 ->
 * 横条 / 右下角 CTA 形状判定。返回 (是否近似广告按钮, 诊断信息)。
 */
internal object LandscapeAdClassifier {
    private const val SAMPLE_STEP = 4
    private const val FILL_MIN = 0.80f
    private const val MIN_WIDTH_FRAC = 0.25f
    private const val MIN_HEIGHT_PX = 20
    private const val MAX_HEIGHT_FRAC = 0.30f
    private const val MIN_ASPECT = 2.5f
    private const val MIN_CENTER_Y_FRAC = 0.30f
    private const val CTA_FILL_MIN = 0.75f
    private const val CTA_MIN_WIDTH_FRAC = 0.05f
    private const val CTA_MAX_WIDTH_FRAC = 0.20f
    private const val CTA_MIN_HEIGHT_FRAC = 0.03f
    private const val CTA_MAX_HEIGHT_FRAC = 0.15f
    private const val CTA_MIN_CENTER_X_FRAC = 0.75f
    private const val CTA_MIN_CENTER_Y_FRAC = 0.80f
    private const val MIN_CELLS = 4

    fun classify(src: Bitmap): Pair<Boolean, String> {
        val sw = try {
            val out = Bitmap.createBitmap(
                src.width,
                src.height,
                Bitmap.Config.ARGB_8888,
                false,
                ColorSpace.get(ColorSpace.Named.SRGB),
            )
            Canvas(out).drawBitmap(src, 0f, 0f, null)
            out
        } catch (t: Throwable) {
            try { src.copy(Bitmap.Config.ARGB_8888, false) } catch (_: Throwable) { null }
        } ?: return false to "copy bitmap 失败"

        try {
            val w = sw.width
            val h = sw.height
            if (w <= 0 || h <= 0) return false to "截图尺寸异常"

            val step = SAMPLE_STEP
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

                if (size < MIN_CELLS) continue
                if (size > bestSize) bestSize = size

                val bw = (x1 - x0 + 1) * step
                val bh = (y1 - y0 + 1) * step
                val fill = size.toFloat() / ((x1 - x0 + 1) * (y1 - y0 + 1))
                val aspect = bw.toFloat() / bh.toFloat().coerceAtLeast(1f)
                val centerYFrac = ((y0 + y1) / 2f * step) / h
                val centerXFrac = ((x0 + x1) / 2f * step) / w

                val isBarShape = fill >= FILL_MIN &&
                    bw >= w * MIN_WIDTH_FRAC &&
                    bh >= MIN_HEIGHT_PX &&
                    bh <= h * MAX_HEIGHT_FRAC &&
                    aspect >= MIN_ASPECT &&
                    centerYFrac >= MIN_CENTER_Y_FRAC

                val isCtaShape = fill >= CTA_FILL_MIN &&
                    bw >= w * CTA_MIN_WIDTH_FRAC &&
                    bw <= w * CTA_MAX_WIDTH_FRAC &&
                    bh >= h * CTA_MIN_HEIGHT_FRAC &&
                    bh <= h * CTA_MAX_HEIGHT_FRAC &&
                    centerXFrac >= CTA_MIN_CENTER_X_FRAC &&
                    centerYFrac >= CTA_MIN_CENTER_Y_FRAC

                if (isBarShape) barHit = true
                if (isCtaShape) ctaHit = true
            }

            return (barHit || ctaHit) to "橙色块 $bestSize 格"
        } finally {
            sw.recycle()
        }
    }
}
