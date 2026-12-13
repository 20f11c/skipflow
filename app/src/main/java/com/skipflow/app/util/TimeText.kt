package com.skipflow.app.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把时间戳说成人话。
 *
 * 统一放在这里，是因为「上次检查」在列表、详情、脚注三处出现，
 * 各自写一份的话早晚会出现「刚刚」和「0 分钟前」两种说法。
 */
fun relativeTime(at: Long, now: Long = System.currentTimeMillis()): String {
    if (at <= 0L) return "从未"
    val delta = (now - at).coerceAtLeast(0L)
    return when {
        delta < 60_000L -> "刚刚"
        delta < 3_600_000L -> "${delta / 60_000} 分钟前"
        delta < 86_400_000L -> "${delta / 3_600_000} 小时前"
        else -> SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(at))
    }
}
