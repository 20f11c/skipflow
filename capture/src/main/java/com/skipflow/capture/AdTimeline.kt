package com.skipflow.capture

import org.json.JSONArray

/** 手动广告时间线：同 Scene + 同可见文本 + 前后时间窗内的自动快照继承 ad。 */
data class AdAnchor(
    val snapshotId: String,
    val sceneId: String,
    val pkg: String,
    val anchorTs: Long,
    val windowMs: Long,
    val normalizedText: String,
    /** 手动结论：ad / not_ad。用于同文本自动快照继承和抑制规则误标。 */
    val label: String = Labels.AD,
)

object AdTimeline {
    private val numberPattern = Regex("\\d+")
    private val spacePattern = Regex("\\s+")

    /** 只取当前真正可见节点的 t / cd，背景页（v=false）不参与。 */
    fun visibleText(nodes: JSONArray): String {
        val sb = StringBuilder()
        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            if (!node.optBoolean("v", false)) continue
            val t = node.optString("t", "")
            val cd = node.optString("cd", "")
            if (t.isNotEmpty()) sb.append(t).append(' ')
            if (cd.isNotEmpty()) sb.append(cd).append(' ')
        }
        return sb.toString()
    }

    /** 时间、倒计时、金额等数字都归一成 #，避免同一广告因数字走动被判成不同文本。 */
    fun normalize(text: String): String =
        text.replace(numberPattern, "#").replace(spacePattern, " ").trim()

    fun normalizedVisibleText(nodes: JSONArray): String = normalize(visibleText(nodes))

    fun matches(
        anchor: AdAnchor,
        sceneId: String,
        pkg: String,
        ts: Long,
        source: String,
        nodes: JSONArray,
    ): Boolean {
        if (source != "auto") return false
        if (sceneId != anchor.sceneId || pkg != anchor.pkg) return false
        if (anchor.normalizedText.isEmpty()) return false
        if (ts < anchor.anchorTs - anchor.windowMs || ts > anchor.anchorTs + anchor.windowMs) return false
        return normalizedVisibleText(nodes) == anchor.normalizedText
    }
}
