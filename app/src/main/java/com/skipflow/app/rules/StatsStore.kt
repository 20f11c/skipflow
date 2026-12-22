package com.skipflow.app.rules

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 触发次数统计（最近 7 天）。
 *
 * 存储形状（同一个 SharedPreferences，键都是扁平的）：
 * - `d:<yyyy-MM-dd>:<pkg>` → 当天次数（Int）
 * - `l:<pkg>` → 包名对应的显示名
 * - `last` → 最近一次触发的毫秒时间戳
 *
 * 为什么按「日期 + 包名」散着存：只要读一次 `all` 就能算出今日总数和周内排行，
 * 不必维护嵌套结构，也就不存在跨天时把整个对象的日期挪一遍的问题。
 */
object StatsStore {

    private const val PREFS = "sd_stats"
    private const val KEY_LAST = "last"
    private const val DAY_PREFIX = "d:"
    private const val LABEL_PREFIX = "l:"
    private const val WINDOW_DAYS = 7

    /** 响应耗时累计：总和(ms) 与样本数，分开存才能算平均。 */
    private const val LAT_SUM = "lat_sum"
    private const val LAT_N = "lat_n"

    /** 上次 prune 的日期：只在跨天时清理过期键，避免每次动作全表拷贝（Kimi优化方案 B5）。 */
    @Volatile private var lastPruneDay: String = ""

    data class Row(val packageName: String, val label: String, val count: Int)

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 记一次触发。静默失败：统计丢一条也比让无障碍服务崩掉好。 */
    fun bump(ctx: Context, packageName: String, label: String) {
        runCatching {
            val p = prefs(ctx)
            val day = dayKey(System.currentTimeMillis())
            val key = DAY_PREFIX + day + ":" + packageName
            val next = p.getInt(key, 0) + 1
            val editor = p.edit()
                .putInt(key, next)
                .putLong(KEY_LAST, System.currentTimeMillis())
            if (label.isNotBlank()) editor.putString(LABEL_PREFIX + packageName, label)
            editor.apply()
            // 只在跨天时 prune：原来每次动作都全表拷贝过滤，动作频繁时不必要。
            if (day != lastPruneDay) {
                lastPruneDay = day
                prune(p)
            }
        }
    }

    /**
     * 记一次「从识别到广告，到动作真正发出」的耗时。
     *
     * 为什么记这个：用户想知道自动化到底有多快。这个数字是**真实可测的**
     * （起止都在本进程里），不像「节省时间」那样需要广告原本时长，
     * 那个数据我们根本拿不到。
     *
     * 只统计执行成功的动作，失败的不该拉低平均值。
     */
    fun recordLatency(ctx: Context, ms: Long) {
        if (ms <= 0 || ms > 60_000) return   // 异常值不记，避免拉偏平均
        runCatching {
            val p = prefs(ctx)
            val sum = p.getLong(LAT_SUM, 0L) + ms
            val n = p.getInt(LAT_N, 0) + 1
            p.edit().putLong(LAT_SUM, sum).putInt(LAT_N, n).apply()
        }
    }

    /** 平均响应耗时（毫秒）；没有样本时返回 -1。 */
    fun averageLatencyMs(ctx: Context): Long = runCatching {
        val p = prefs(ctx)
        val n = p.getInt(LAT_N, 0)
        if (n <= 0) -1L else p.getLong(LAT_SUM, 0L) / n
    }.getOrDefault(-1L)

    /** 最近 7 天（含今天），按次数降序；同名次数相同时按包名排序，避免每次刷新顺序抖动。 */
    fun rows(ctx: Context): List<Row> = runCatching {
        val p = prefs(ctx)
        val valid = orderedDayKeys(WINDOW_DAYS).toSet()
        val counts = HashMap<String, Int>()
        for ((key, value) in p.all) {
            val (day, pkg) = splitDayKey(key) ?: continue
            if (day in valid) counts[pkg] = (counts[pkg] ?: 0) + ((value as? Number)?.toInt() ?: 0)
        }
        counts.entries
            .map { (pkg, count) -> Row(pkg, p.getString(LABEL_PREFIX + pkg, null) ?: pkg, count) }
            .sortedWith(compareByDescending<Row> { it.count }.thenBy { it.packageName })
    }.getOrDefault(emptyList())

    /**
     * 今天各 App 的触发次数。
     *
     * 应用列表沿用最近 7 天出现过的包（今日 0 次也保留，避免某天没用就整张卡消失），
     * 但显示的 count 只统计今天；排序按今日次数优先，其次近 7 天总量。
     */
    fun todayRows(ctx: Context): List<Row> = runCatching {
        val p = prefs(ctx)
        val valid = orderedDayKeys(WINDOW_DAYS).toSet()
        val today = dayKey(System.currentTimeMillis())
        val weekCounts = HashMap<String, Int>()
        val todayCounts = HashMap<String, Int>()
        for ((key, value) in p.all) {
            val (day, pkg) = splitDayKey(key) ?: continue
            if (day !in valid) continue
            val n = (value as? Number)?.toInt() ?: 0
            weekCounts[pkg] = (weekCounts[pkg] ?: 0) + n
            if (day == today) todayCounts[pkg] = (todayCounts[pkg] ?: 0) + n
        }
        weekCounts.keys
            .map { pkg ->
                Row(
                    packageName = pkg,
                    label = p.getString(LABEL_PREFIX + pkg, null) ?: pkg,
                    count = todayCounts[pkg] ?: 0,
                )
            }
            .sortedWith(
                compareByDescending<Row> { it.count }
                    .thenByDescending { weekCounts[it.packageName] ?: 0 }
                    .thenBy { it.packageName },
            )
    }.getOrDefault(emptyList())

    fun totalToday(ctx: Context): Int = dailyTotals(ctx).lastOrNull() ?: 0

    fun lastAt(ctx: Context): Long = runCatching {
        prefs(ctx).getLong(KEY_LAST, 0L)
    }.getOrDefault(0L)

    /** 最近 7 天（含今天）每天的触发次数，按时间从早到晚排列。 */
    fun dailyTotals(ctx: Context): List<Int> = runCatching {
        val byDay = HashMap<String, Int>()
        for ((key, value) in prefs(ctx).all) {
            val (day, _) = splitDayKey(key) ?: continue
            byDay[day] = (byDay[day] ?: 0) + ((value as? Number)?.toInt() ?: 0)
        }
        orderedDayKeys(WINDOW_DAYS).map { byDay[it] ?: 0 }
    }.getOrDefault(List(WINDOW_DAYS) { 0 })

    /** `d:<yyyy-MM-dd>:<pkg>` → (日期, 包名)；非计数键返回 null。 */
    private fun splitDayKey(key: String): Pair<String, String>? {
        if (!key.startsWith(DAY_PREFIX)) return null
        val rest = key.removePrefix(DAY_PREFIX)
        val pkg = rest.substringAfter(':', missingDelimiterValue = "")
        if (pkg.isEmpty()) return null
        return rest.substringBefore(':') to pkg
    }

    // -------------------------------------------------------------- 时间键

    /** 最近 [days] 天的日期键，从最早到最新（最后一个是今天）。 */
    private fun orderedDayKeys(days: Int): List<String> {
        val cal = Calendar.getInstance()
        return List(days) {
            dayKey(cal.timeInMillis).also { cal.add(Calendar.DAY_OF_YEAR, -1) }
        }.reversed()
    }

    /** 本地日期。SimpleDateFormat 非线程安全，用 ThreadLocal 复用，避免高频分配。 */
    private val dayFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
    }

    private fun dayKey(at: Long): String = dayFormat.get()!!.format(Date(at))

    /**
     * 清掉过期的计数键。
     *
     * 不清的话 prefs 会随使用天数无限增长 —— 每周统计只读 7 天，
     * 更早的键除了占地方没有任何用处。
     */
    private fun prune(p: SharedPreferences) {
        val valid = orderedDayKeys(WINDOW_DAYS).toSet()
        val stale = p.all.keys.filter { key ->
            splitDayKey(key)?.first?.let { it !in valid } == true
        }
        if (stale.isEmpty()) return
        val editor = p.edit()
        stale.forEach { editor.remove(it) }
        editor.apply()
    }
}
