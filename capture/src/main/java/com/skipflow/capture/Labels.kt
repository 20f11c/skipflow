package com.skipflow.capture

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 人工标注 V3。
 *
 * 页面标签锚定 Snapshot；节点标签锚定 Snapshot + nodeIndex；Segment 标签锚定 Scene 内
 * 的闭区间 seq。修订只追加新记录并通过 supersedesLabelId 关联旧标签，绝不覆盖原始快照。
 */
object Labels {
    const val SCHEMA_VERSION = 3
    const val AD = "ad"
    const val NOT_AD = "not_ad"
    const val UNCERTAIN = "uncertain"
    const val AD_RELATED = "ad_related"
    const val NOT_AD_RELATED = "not_ad_related"
    const val UNKNOWN = "unknown"
    const val SOURCE_MANUAL = "manual"
    const val SOURCE_RULE = "rule"
    const val SOURCE_MANUAL_TIMELINE = "manual_timeline"

    fun fileName(at: Long = System.currentTimeMillis()): String =
        "labels-v3-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(at))}.jsonl"

    /**
     * 同一 Snapshot 上的人工结论优先于派生标签：
     * manual > manual_timeline（回填）> rule（规则自动）。
     */
    fun sourcePriority(source: String): Int = when (source) {
        SOURCE_MANUAL -> 3
        SOURCE_MANUAL_TIMELINE -> 2
        else -> 1
    }

    /**
     * 当天页面级标签的“当前有效结论”：同一 Snapshot 按来源优先级，
     * 同来源按时间取最新。规则标签不会覆盖人工结论。
     */
    fun effectivePageLabels(ctx: Context): Map<String, Record> {
        val bySnapshot = records(ctx)
            .filter { it.targetType == "snapshot" && !it.targetId.isNullOrBlank() }
            .groupBy { it.targetId!! }
        val out = HashMap<String, Record>()
        for ((id, list) in bySnapshot) {
            out[id] = list.maxWithOrNull(
                compareBy<Record>(
                    { sourcePriority(it.source) },
                    { it.at },
                    { it.id },
                )
            ) ?: continue
        }
        return out
    }

    /**
     * 页面级当前标注：对同一 Snapshot 追加一条新 Label。写入失败返回 false。
     *
     * source 区分人工（manual）、规则自动（rule）和手动广告时间线回填
     * （manual_timeline）。自动标签不是人工监督，Dataset Builder 可按 source 区分。
     * 规则标签额外记录 ruleId / ruleVersion / rulePackage，回填标签记录 anchorSnapshotId。
     */
    fun markPage(
        ctx: Context,
        snapshotId: String,
        label: String,
        supersedesLabelId: String? = null,
        source: String = SOURCE_MANUAL,
        ruleId: String? = null,
        ruleVersion: String? = null,
        rulePackage: String? = null,
        anchorSnapshotId: String? = null,
        windowMinutes: Int? = null,
        at: Long = System.currentTimeMillis(),
    ): Boolean {
        require(label in setOf(AD, NOT_AD, UNCERTAIN))
        val obj = JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("id", UUID.randomUUID().toString())
            put("targetType", "snapshot")
            put("targetId", snapshotId)
            put("label", label)
            put("source", source)
            put("at", at)
            put("supersedesLabelId", supersedesLabelId ?: JSONObject.NULL)
            ruleId?.takeIf { it.isNotBlank() }?.let { put("ruleId", it) }
            ruleVersion?.takeIf { it.isNotBlank() }?.let { put("ruleVersion", it) }
            rulePackage?.takeIf { it.isNotBlank() }?.let { put("rulePackage", it) }
            anchorSnapshotId?.takeIf { it.isNotBlank() }?.let { put("anchorSnapshotId", it) }
            windowMinutes?.let { put("windowMinutes", it) }
        }
        return Jsonl.append(ctx, fileName(at), obj.toString())
    }

    fun markSegment(
        ctx: Context,
        sceneId: String,
        startSeq: Long,
        endSeq: Long,
        label: String,
        supersedesLabelId: String? = null,
    ): Boolean {
        require(label in setOf(AD, NOT_AD, UNCERTAIN))
        require(startSeq <= endSeq)
        val obj = JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("id", UUID.randomUUID().toString())
            put("targetType", "segment")
            put("sceneId", sceneId)
            put("startSeq", startSeq)
            put("endSeq", endSeq)
            put("label", label)
            put("source", "manual")
            put("at", System.currentTimeMillis())
            put("supersedesLabelId", supersedesLabelId ?: JSONObject.NULL)
        }
        return Jsonl.append(ctx, fileName(), obj.toString())
    }

    fun markNode(
        ctx: Context,
        snapshotId: String,
        nodeIndex: Int,
        label: String,
        supersedesLabelId: String? = null,
    ): Boolean {
        require(label in setOf(AD_RELATED, NOT_AD_RELATED, UNKNOWN))
        val obj = JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("id", UUID.randomUUID().toString())
            put("targetType", "node")
            put("targetId", snapshotId)
            put("nodeIndex", nodeIndex)
            put("label", label)
            put("source", "manual")
            put("at", System.currentTimeMillis())
            put("supersedesLabelId", supersedesLabelId ?: JSONObject.NULL)
        }
        return Jsonl.append(ctx, fileName(), obj.toString())
    }

    /** 场景级人工备注只表示会话元信息（例如“本 Scene 曾出现广告”），不映射 pageTarget。 */
    fun markSceneRemark(
        ctx: Context,
        sceneId: String,
        label: String,
        note: String = "",
    ): Boolean {
        val obj = JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("id", UUID.randomUUID().toString())
            put("targetType", "scene")
            put("targetId", sceneId)
            put("label", label)
            put("source", "manual")
            put("at", System.currentTimeMillis())
            put("supersedesLabelId", JSONObject.NULL)
            if (note.isNotBlank()) put("note", note)
        }
        return Jsonl.append(ctx, fileName(), obj.toString())
    }

    /** 追加兼容：旧悬浮条的“标记广告”等价于页面级 ad。 */
    fun mark(ctx: Context, snapshotId: String, label: String, sceneId: String, note: String = ""): Boolean {
        @Suppress("UNUSED_VARIABLE") val unused = sceneId
        if (label == UNKNOWN) return markPage(ctx, snapshotId, UNCERTAIN)
        return markPage(ctx, snapshotId, label)
    }

    data class Stats(val ad: Int, val notAd: Int, val uncertain: Int, val total: Int)

    data class Record(
        val id: String,
        val targetType: String,
        val targetId: String?,
        val sceneId: String?,
        val nodeIndex: Int?,
        val startSeq: Long?,
        val endSeq: Long?,
        val label: String,
        val at: Long,
        val supersedesLabelId: String?,
        val source: String = SOURCE_MANUAL,
        val ruleId: String? = null,
        val ruleVersion: String? = null,
        val anchorSnapshotId: String? = null,
    )

    /** 读取当天标注记录；损坏行跳过，不因一行损坏让整份文件不可用。 */
    fun records(ctx: Context): List<Record> {
        val out = ArrayList<Record>()
        Jsonl.readAll(ctx, fileName()).lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            runCatching {
                val o = JSONObject(line)
                val targetTypeRaw = o.optString("targetType")
                val targetType = targetTypeRaw.ifBlank {
                    // 兼容 V2 没有 targetType 的记录：只用于展示/待复核，不当作 V3 页面标签。
                    if (o.optInt("schemaVersion", 3) < 3) "legacy_scene" else ""
                }
                val id = o.optString("id")
                val label = o.optString("label")
                if (targetType.isBlank() || id.isBlank() || label.isBlank()) return@forEach
                out.add(
                    Record(
                        id = id,
                        targetType = targetType,
                        targetId = if (o.has("targetId")) o.optString("targetId") else o.optString("snapshotId"),
                        sceneId = if (o.has("sceneId")) o.optString("sceneId") else null,
                        nodeIndex = if (o.has("nodeIndex")) o.optInt("nodeIndex") else null,
                        startSeq = if (o.has("startSeq")) o.optLong("startSeq") else null,
                        endSeq = if (o.has("endSeq")) o.optLong("endSeq") else null,
                        label = label,
                        at = o.optLong("at"),
                        supersedesLabelId = if (o.has("supersedesLabelId") && !o.isNull("supersedesLabelId")) {
                            o.optString("supersedesLabelId")
                        } else {
                            null
                        },
                        source = o.optString("source").ifBlank { SOURCE_MANUAL },
                        ruleId = o.optString("ruleId").takeIf { it.isNotBlank() },
                        ruleVersion = o.optString("ruleVersion").takeIf { it.isNotBlank() },
                        anchorSnapshotId = o.optString("anchorSnapshotId").takeIf { it.isNotBlank() },
                    )
                )
            }
        }
        return out
    }

    /** 读取当天全部页面级标注：Snapshot ID → 当前有效标签。 */
    fun load(ctx: Context): Map<String, String> =
        effectivePageLabels(ctx).mapValues { it.value.label }

    /**
     * 页面级统计（采集器主界面用）。同一 Snapshot 有多条标签时：
     * 人工（manual）优先于时间线回填，时间线回填优先于规则标签；
     * 同来源按时间取最新。规则、时间线回填和人工分别计数，避免重复统计。
     */
    data class Summary(
        val manualAd: Int = 0,
        val manualNotAd: Int = 0,
        val manualUncertain: Int = 0,
        val ruleAd: Int = 0,
        val timelineAd: Int = 0,
        val timelineNotAd: Int = 0,
        val adSnapshots: Int = 0,
        val labelledSnapshots: Int = 0,
    )

    fun summary(ctx: Context): Summary {
        val bySnapshot = records(ctx)
            .filter { it.targetType == "snapshot" && !it.targetId.isNullOrBlank() }
            .groupBy { it.targetId!! }
        var manualAd = 0
        var manualNotAd = 0
        var manualUncertain = 0
        var ruleAd = 0
        var timelineAd = 0
        var timelineNotAd = 0
        var adSnapshots = 0
        for ((_, list) in bySnapshot) {
            val effective = list.maxWithOrNull(
                compareBy<Record>(
                    { sourcePriority(it.source) },
                    { it.at },
                    { it.id },
                )
            ) ?: continue
            if (effective.label == AD) adSnapshots++
            when {
                effective.label == AD && effective.source == SOURCE_MANUAL -> manualAd++
                effective.label == AD && effective.source == SOURCE_RULE -> ruleAd++
                effective.label == AD && effective.source == SOURCE_MANUAL_TIMELINE -> timelineAd++
                effective.label == NOT_AD && effective.source == SOURCE_MANUAL_TIMELINE -> timelineNotAd++
                effective.label == NOT_AD && effective.source == SOURCE_MANUAL -> manualNotAd++
                effective.label == UNCERTAIN && effective.source == SOURCE_MANUAL -> manualUncertain++
            }
        }
        return Summary(
            manualAd = manualAd,
            manualNotAd = manualNotAd,
            manualUncertain = manualUncertain,
            ruleAd = ruleAd,
            timelineAd = timelineAd,
            timelineNotAd = timelineNotAd,
            adSnapshots = adSnapshots,
            labelledSnapshots = bySnapshot.size,
        )
    }

    fun stats(ctx: Context): Triple<Int, Int, Int> {
        // 兼容旧调用：只统计人工页面标注，不把规则/回填标签算成人工操作。
        val all = records(ctx).filter {
            it.targetType == "snapshot" && !it.targetId.isNullOrBlank() && it.source == SOURCE_MANUAL
        }
            .groupBy { it.targetId }
            .mapValues { (_, list) -> list.maxByOrNull { it.at }!!.label }
        val ad = all.count { it.value == AD }
        val notAd = all.count { it.value == NOT_AD }
        return Triple(ad, notAd, all.size)
    }

    fun clear(ctx: Context) {
        Jsonl.deleteAll(ctx, fileName())
    }

    /**
     * 旧数据兼容的“撤销”不再删除历史（V3 要求修订保留历史）。
     * 仅当最后一条是页面标签时追加 supersedes 关系把该标签标成 uncertain。
     */
    fun undoLast(ctx: Context): String? {
        val last = records(ctx).lastOrNull { it.targetType == "snapshot" && it.source == SOURCE_MANUAL } ?: return null
        if (last.targetType != "snapshot") return null
        val snapshotId = last.targetId ?: return null
        if (!markPage(ctx, snapshotId, UNCERTAIN, supersedesLabelId = last.id)) return null
        return snapshotId
    }
}
