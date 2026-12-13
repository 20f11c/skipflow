package com.skipflow.app.rules

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 用户对规则包的本地覆盖。
 *
 * 只存「被改过的规则」：key = 订阅 id，value = ruleId → 覆盖后的判据。
 * 引擎编译规则时会套用这里的判据，原始缓存不动 —— 这样源更新后，
 * 没被用户改过的规则照常升级，改过的保留用户的选择。
 *
 * 与订阅配置一起存在 SharedPreferences，卸载 App 才会丢。
 */
object RuleOverrideStore {

    private const val PREFS = "sd_rule_overrides"
    private const val KEY = "overrides"

    /** 被覆盖的判据字段：只开放关键词，避免用户改坏动作类型。 */
    data class Override(
        val any: List<String> = emptyList(),
        val regex: List<String> = emptyList(),
        val note: String = "",
    )

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 取某订阅的全部覆盖：ruleId → Override。 */
    fun load(ctx: Context, subId: String): Map<String, Override> {
        val root = runCatching { JSONObject(prefs(ctx).getString(KEY, "{}")!!) }
            .getOrElse { return emptyMap() }
        val obj = root.optJSONObject(subId) ?: return emptyMap()
        val out = mutableMapOf<String, Override>()
        for (key in obj.keys()) {
            val item = obj.optJSONObject(key) ?: continue
            out[key] = Override(
                any = stringList(item.optJSONArray("any")),
                regex = stringList(item.optJSONArray("regex")),
                note = item.optString("note", ""),
            )
        }
        return out
    }

    fun save(ctx: Context, subId: String, overrides: Map<String, Override>) {
        val root = runCatching { JSONObject(prefs(ctx).getString(KEY, "{}")!!) }
            .getOrElse { JSONObject() }
        if (overrides.isEmpty()) {
            root.remove(subId)
        } else {
            val obj = JSONObject()
            for ((ruleId, o) in overrides) {
                obj.put(
                    ruleId,
                    JSONObject().apply {
                        put("any", JSONArray(o.any))
                        put("regex", JSONArray(o.regex))
                        put("note", o.note)
                    },
                )
            }
            root.put(subId, obj)
        }
        prefs(ctx).edit().putString(KEY, root.toString()).apply()
    }

    /** 删除某订阅的全部覆盖（源更新后想恢复原规则时用）。 */
    fun clear(ctx: Context, subId: String) = save(ctx, subId, emptyMap())

    private fun stringList(arr: JSONArray?): List<String> = buildList {
        arr ?: return@buildList
        for (i in 0 until arr.length()) {
            arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }
}
