package com.skipflow.app.rules

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 订阅列表的持久化（SharedPreferences，一个 JSON 数组）。
 *
 * 为什么不用文件：订阅最多几条，改动频繁（开关、改名、删源），
 * SharedPreferences 的原子写入足够，也省掉自己处理半截文件的问题。
 */
object SubscriptionStore {

    private const val PREFS = "sd_rules"
    private const val KEY_SUBS = "subscriptions"
    private const val KEY_SEEDED = "seeded"

    /** 早期版本官方源的 id；只在读取旧数据时用于迁移。 */
    private const val LEGACY_OFFICIAL_ID = "official"
    /** 官方源 id -> 当前应使用的地址。 */
    private val OFFICIAL_PRIMARY_URLS = mapOf(
        RuleStore.OFFICIAL_ID to RuleStore.OFFICIAL_URL_PRIMARY,
        RuleStore.OFFICIAL_ID_DOUYIN to RuleStore.DOUYIN_URL_PRIMARY,
    )
    /**
     * 1.1.15/1.1.16 调试包曾短暂迁移到 777.ga，回滚后这些地址已失效。
     * 读取旧订阅时把官方源修回 jsDelivr，否则用户会一直拿着失效地址。
     */
    private const val STALE_OFFICIAL_HOST_PREFIX = "https://skipflow.777.ga/"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 读取订阅列表。存储损坏时退回「只有官方源」，用户至少还有一份可用的规则。 */
    fun load(ctx: Context): List<RuleSubscription> = runCatching {
        val raw = prefs(ctx).getString(KEY_SUBS, null) ?: return@runCatching defaults()
        val arr = JSONArray(raw)
        val list = ArrayList<RuleSubscription>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { obj -> toSubscription(obj)?.let { list += it } }
        }
        // 老版本官方源 id 是 "official"，升级后统一成包名，否则同一条规则会变成两条。
        // 同时修复曾短暂写入的 777.ga 无效地址。
        val migrated = list.map {
            when {
                it.id == LEGACY_OFFICIAL_ID -> it.copy(
                    id = RuleStore.OFFICIAL_ID,
                    url = RuleStore.OFFICIAL_URL_PRIMARY,
                    name = "红果免费短剧",
                )
                it.id in OFFICIAL_PRIMARY_URLS && it.url.startsWith(STALE_OFFICIAL_HOST_PREFIX) ->
                    it.copy(
                        url = OFFICIAL_PRIMARY_URLS.getValue(it.id),
                        lastError = null,
                    )
                else -> it
            }
        }
        // 数组里有东西但一条都解不出来 = 数据被写坏了，同样退回默认值。
        if (migrated.isEmpty() && arr.length() > 0) {
            defaults()
        } else {
            // 迁移结果立刻落盘，否则每次启动都要重新迁一遍、且旧地址一直留在存储里。
            if (migrated != list) save(ctx, migrated)
            migrated
        }
    }.getOrElse { defaults() }

    fun save(ctx: Context, list: List<RuleSubscription>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        runCatching {
            prefs(ctx).edit().putString(KEY_SUBS, arr.toString()).apply()
        }
    }

    /** 两条官方源。id 用包名，与规则文件名一致；UI 靠 [RuleStore.OFFICIAL_IDS] 认「这条是内置的」。 */
    fun defaults(): List<RuleSubscription> = listOf(
        RuleSubscription(
            id = RuleStore.OFFICIAL_ID,
            url = RuleStore.OFFICIAL_URL_PRIMARY,
            name = "红果免费短剧",
            enabled = true,
            autoUpdate = true,
        ),
        RuleSubscription(
            id = RuleStore.OFFICIAL_ID_DOUYIN,
            url = RuleStore.DOUYIN_URL_PRIMARY,
            name = "抖音",
            enabled = true,
            autoUpdate = true,
        ),
    )

    /**
     * 首次启动写入官方源。
     *
     * 用单独的 `seeded` 标记而不是「列表为空」，因为用户删光订阅是一个合法状态，
     * 不能每次启动都把它塞回来。
     */
    fun ensureSeeded(ctx: Context): List<RuleSubscription> {
        val p = prefs(ctx)
        val seededBefore = p.getBoolean(KEY_SEEDED, false)
        val existing = if (seededBefore) load(ctx) else emptyList()
        // 老用户（seeded 已为 true）订阅里只有红果，补种抖音官方源。
        // 用 id 去重，且只在没有这条时加 —— 用户主动删掉的第三方源不会被塞回来，
        // 但官方源是产品内置能力，升级后应该恢复。
        val haveIds = existing.map { it.id }.toSet()
        val missing = defaults().filterNot { it.id in haveIds }
        val result = if (missing.isEmpty()) {
            existing
        } else {
            val next = existing + missing
            save(ctx, next)
            next
        }
        if (!seededBefore) runCatching { p.edit().putBoolean(KEY_SEEDED, true).apply() }
        return result
    }

    /** 按 id 覆盖或追加，保持原有顺序（顺序就是规则优先级）。 */
    fun upsert(ctx: Context, sub: RuleSubscription): List<RuleSubscription> {
        val list = load(ctx)
        val index = list.indexOfFirst { it.id == sub.id }
        val next = if (index >= 0) {
            list.toMutableList().also { it[index] = sub }
        } else {
            list + sub
        }
        save(ctx, next)
        return next
    }

    fun remove(ctx: Context, id: String): List<RuleSubscription> {
        val next = load(ctx).filterNot { it.id == id }
        save(ctx, next)
        return next
    }

    // --------------------------------------------------------------- json

    /**
     * 逐字段写出。null 用 [JSONObject.NULL] 占位 —— 直接 put(key, null)
     * 在 org.json 里是「删除该键」，读回来分不清「没写过」和「写了空」。
     */
    private fun toJson(s: RuleSubscription): JSONObject = JSONObject().apply {
        put("id", s.id)
        put("url", s.url)
        put("name", s.name)
        put("enabled", s.enabled)
        put("autoUpdate", s.autoUpdate)
        put("version", s.version ?: JSONObject.NULL)
        put("ruleCount", s.ruleCount)
        put("minAppVersion", s.minAppVersion ?: JSONObject.NULL)
        put("signed", s.signed)
        put("trust", s.trust.name)
        put("lastCheckedAt", s.lastCheckedAt)
        put("lastError", s.lastError ?: JSONObject.NULL)
    }

    private fun toSubscription(obj: JSONObject): RuleSubscription? {
        val id = obj.textOrNull("id") ?: return null
        val url = obj.textOrNull("url") ?: return null
        val trust = resolveStoredTrust(obj.optString("trust", ""))
        return RuleSubscription(
            id = id,
            url = url,
            // 名字只是展示用，丢了就用 id 兜底，不值得为此丢弃整条订阅。
            name = obj.textOrNull("name") ?: id,
            enabled = obj.optBoolean("enabled", true),
            autoUpdate = obj.optBoolean("autoUpdate", true),
            version = obj.textOrNull("version"),
            ruleCount = obj.optInt("ruleCount", 0),
            minAppVersion = obj.textOrNull("minAppVersion"),
            signed = trust == RuleTrust.VERIFIED_OFFICIAL,
            trust = trust,
            lastCheckedAt = obj.optLong("lastCheckedAt", 0L),
            lastError = obj.textOrNull("lastError"),
        )
    }

    private fun JSONObject.textOrNull(key: String): String? {
        val v = opt(key) as? String
        return if (v.isNullOrBlank()) null else v
    }
}

/**
 * Resolve persisted trust state without ever upgrading the legacy spoofable `signed` flag.
 * Missing or unrecognized values fail closed to [RuleTrust.UNVERIFIED].
 */
internal fun resolveStoredTrust(rawTrust: String?): RuleTrust =
    rawTrust?.let { raw -> runCatching { RuleTrust.valueOf(raw) }.getOrNull() }
        ?: RuleTrust.UNVERIFIED

/**
 * Trust displayed in subscription details must come from a loaded package.
 * When no package is loaded, never fall back to stored metadata as verified official.
 */
internal fun resolveDisplayedTrust(loadedTrust: RuleTrust?): RuleTrust =
    loadedTrust ?: RuleTrust.UNVERIFIED
