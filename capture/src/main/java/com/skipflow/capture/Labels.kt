package com.skipflow.capture

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 人工标注。
 *
 * 思路：先有标注，再找特征 —— 而不是猜特征再去验证。
 * 采集器抓快照，用户点「标记广告」标一条，标注文件按 id 关联到快照，
 * 分析时用标注数据反推「广告快照有哪些共同点」。
 *
 * 标注格式（`labels-YYYY-MM-DD.jsonl`，一行一条）：
 * `{"id":"s...","label":"ad"|"not_ad"|"unknown","at":1796988076585,"note":"可选"}`
 *
 * 单独存文件而不是改原快照：采集数据保持只读、可重复分析，
 * 标注错了删掉对应行即可，不影响原始数据。
 */
object Labels {

    const val AD = "ad"
    const val NOT_AD = "not_ad"
    const val UNKNOWN = "unknown"

    fun fileName(): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return "labels-$day.jsonl"
    }

    /** 写一条标注。同一 id 重复标记时，分析侧取最后一条。 */
    fun mark(ctx: Context, snapshotId: String, label: String, note: String = "") {
        val obj = JSONObject().apply {
            put("id", snapshotId)
            put("label", label)
            put("at", System.currentTimeMillis())
            if (note.isNotBlank()) put("note", note)
        }
        Jsonl.append(ctx, fileName(), obj.toString() + "\n")
    }

    /** 读取当天全部标注：id → label（同 id 取最后一条）。 */
    fun load(ctx: Context): Map<String, String> {
        val out = HashMap<String, String>()
        Jsonl.readAll(ctx, fileName()).lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            runCatching {
                val o = JSONObject(line)
                val id = o.optString("id", "")
                val label = o.optString("label", "")
                if (id.isNotBlank() && label.isNotBlank()) out[id] = label
            }
        }
        return out
    }

    fun stats(ctx: Context): Triple<Int, Int, Int> {
        val all = load(ctx)
        val ad = all.count { it.value == AD }
        val notAd = all.count { it.value == NOT_AD }
        return Triple(ad, notAd, all.size)
    }

    fun clear(ctx: Context) {
        Jsonl.deleteAll(ctx, fileName())
    }

    /**
     * 撤销最近一条标注（悬浮条长按用不到，留给 App 里的「撤销」）。
     * 做法：读全量、去掉最后一条、整份重写。
     */
    fun undoLast(ctx: Context): String? {
        val lines = Jsonl.readAll(ctx, fileName())
            .lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return null
        val lastId = runCatching { JSONObject(lines.last()).optString("id") }.getOrNull()
        Jsonl.deleteAll(ctx, fileName())
        lines.dropLast(1).forEach { Jsonl.append(ctx, fileName(), it + "\n") }
        return lastId
    }

    /** 前 [limit] 条标注的 id（最新在前），用于界面上的「撤销/核对」。 */
    fun recent(ctx: Context, limit: Int = 5): List<String> {
        return Jsonl.readAll(ctx, fileName())
            .lineSequence().filter { it.isNotBlank() }
            .mapNotNull { runCatching { JSONObject(it).optString("id").takeIf { id -> id.isNotBlank() } }.getOrNull() }
            .toList().takeLast(limit).reversed()
    }
}
