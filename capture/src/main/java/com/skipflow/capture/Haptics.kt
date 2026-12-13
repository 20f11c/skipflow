package com.skipflow.capture

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * 触感反馈。
 *
 * 悬浮条是「不用看屏幕就能用」的控件：手指按下去、抓取完成、成功还是失败，
 * 都应该有区别明显的一下震动。三种反馈刻意做成不同节奏，闭眼也能分辨：
 * - 按下：[tap] 极短一下（像键盘）
 * - 成功：[success] 两下快连击（“嗒-嗒”）
 * - 失败：[fail] 一下长震（“嗡”）
 */
object Haptics {

    private fun vibrator(ctx: Context): Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    private fun oneShot(ctx: Context, ms: Long, amplitude: Int) {
        val v = vibrator(ctx) ?: return
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(ms, amplitude.coerceIn(1, 255)))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ms)
            }
        }
    }

    private fun waveform(ctx: Context, timings: LongArray, amplitudes: IntArray) {
        val v = vibrator(ctx) ?: return
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(timings, -1)
            }
        }
    }

    /** 手指按下：最短的一下。 */
    fun tap(ctx: Context, anchor: View?) {
        // 优先走系统的 haptic feedback：它会遵守用户的「触感反馈」开关
        if (anchor != null && runCatching {
                anchor.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }.getOrDefault(false)
        ) return
        oneShot(ctx, 10L, 70)
    }

    /** 抓取成功：两下快连击。 */
    fun success(ctx: Context) {
        waveform(ctx, longArrayOf(0, 14, 26, 20), intArrayOf(0, 150, 0, 190))
    }

    /** 抓取失败：一下长一点的，和成功明显区分。 */
    fun fail(ctx: Context) {
        waveform(ctx, longArrayOf(0, 34, 40, 46), intArrayOf(0, 210, 0, 210))
    }
}
