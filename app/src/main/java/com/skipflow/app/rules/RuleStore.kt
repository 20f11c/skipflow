package com.skipflow.app.rules

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 规则包门面：串起解析（[RuleParser]）、磁盘缓存（[RuleCache]）与网络拉取（[RuleFetcher]）。
 *
 * 这一层的铁律：**任何失败都不抛给调用方**。拉不到就用上一次的缓存，
 * 连缓存都没有就返回空规则 —— 最坏情况是「不自动操作」，不是「App 崩了」。
 * 因为要跑网络，[fetch] 是同步阻塞的，后台线程由调用方起。
 */
object RuleStore {

    /** 一个规则包只服务一个 App，所以 id 直接用包名，文件名也一样（rules/<包名>.json）。 */
    const val OFFICIAL_ID = "com.phoenix.read"
    /** 第二个内置官方源：抖音。两条都随 App 打包，开箱即用，无需用户手动加订阅。 */
    const val OFFICIAL_ID_DOUYIN = "com.ss.android.ugc.aweme"
    /** 官方源 id 集合：判断「这是内置源」用这个，别只认红果。 */
    val OFFICIAL_IDS = setOf(OFFICIAL_ID, OFFICIAL_ID_DOUYIN)
    const val OFFICIAL_URL_PRIMARY =
        "https://cdn.jsdelivr.net/gh/20f11c/skipflow@main/rules/com.phoenix.read.json"
    const val DOUYIN_URL_PRIMARY =
        "https://cdn.jsdelivr.net/gh/20f11c/skipflow@main/rules/com.ss.android.ugc.aweme.json"
    /** 官方源的 raw 镜像。实际取源时由 [RuleFetcher.candidateUrls] 自动推导，这里保留作对照说明。 */
    const val OFFICIAL_URL_FALLBACK =
        "https://raw.githubusercontent.com/20f11c/skipflow/main/rules/com.phoenix.read.json"

    private fun cache(ctx: Context): RuleCache =
        RuleCache(File(ctx.filesDir, RuleCache.CACHE_DIR))

    // ------------------------------------------------------------- public

    /**
     * 解析一段规则包 JSON。外部（UI、内置资产）需要自己拿到原始文本时用这个。
     * 解析失败返回 null，不抛异常。
     */
    fun parse(raw: String): RulePackage? = RuleParser.parse(raw)

    /**
     * 打包进 APK 的内置规则（`assets/rules/<包名>.json`）。
     *
     * 存在的意义是「第一次装上、还没联网」时也能立刻跑起来：没有它，
     * 首启拉不到规则就是完全静止，用户只会觉得这 App 坏了。
     */
    fun builtIn(ctx: Context, subId: String = OFFICIAL_ID): RulePackage? = runCatching {
        if (subId !in OFFICIAL_IDS) return null
        val raw = ctx.assets.open("rules/$subId.json").bufferedReader().use { it.readText() }
        RuleParser.parse(raw)
    }.getOrNull()

    /**
     * 读磁盘缓存。文件不存在、内容坏了、schema 不认识，一律返回 null。
     * [RulePackage.fetchedAt] 由同目录的 `.meta` 补齐。
     */
    fun cached(ctx: Context, subId: String): RulePackage? = cache(ctx).cached(subId)

    /**
     * 只检查远端版本，**不落盘**。
     *
     * 和 [fetch] 的区别：fetch 会直接把内容写进缓存（检查即更新），
     * 所以「有新版本」这个状态永远看不到 —— 检查完就已经是最新版了。
     * 这个方法只回报远端有什么，由调用方决定要不要更新。
     */
    suspend fun checkOnly(ctx: Context, sub: RuleSubscription): Result<RemoteVersion> = runCatching {
        val store = cache(ctx)
        val cachedVersion = runCatching { store.cached(sub.id)?.version }.getOrNull()
        val results = fetchCandidates(sub.url)
        if (results.isEmpty()) throw IOException("三个源都失败或超时")

        val best = results.reduce { a, b ->
            if (Version.compare(b.version, a.version) > 0) b else a
        }
        // 先比版本号；版本号相同时再比内容哈希 —— 同一天多次更新如果忘了加序号，
        // 版本号会一样，只比版本会漏掉更新。哈希兜住这种情况。
        val newer = cachedVersion == null || Version.compare(best.version, cachedVersion) > 0
        val changed = !newer &&
            store.cachedChecksum(sub.id)?.let { it != RuleCache.checksumOf(best.text) } == true
        RemoteVersion(
            version = best.version,
            hasUpdate = newer || changed,
        )
    }

    /** [checkOnly] 的结果：远端版本号 + 相对本地是否有更新。 */
    data class RemoteVersion(val version: String, val hasUpdate: Boolean)

    suspend fun fetch(ctx: Context, sub: RuleSubscription): Result<RulePackage> = runCatching {
        val store = cache(ctx)
        val cachedVersion = runCatching { store.cached(sub.id)?.version }.getOrNull()

        // 三条源并发拉取：jsDelivr / raw.githubusercontent / GitHub API。
        // 每个源独立计时，超时的那条直接丢弃；全部返回后按版本号取最新 ——
        // jsDelivr 缓存命中时也返回 200 + 旧内容，所以必须比版本号。
        val results = fetchCandidates(sub.url)
        if (results.isEmpty()) throw IOException("三个源都失败或超时")

        // 版本最新优先；版本相同时保留靠前的源（candidateUrls 已按优先级排序）
        val best = results.reduce { a, b ->
            if (Version.compare(b.version, a.version) > 0) b else a
        }
        val text = best.text
        val parsed = RuleParser.parse(text)
            ?: throw IOException("规则包不合法：schemaVersion、必填字段或规则数超限")
        val now = System.currentTimeMillis()
        // 落盘：只有不比缓存旧才覆盖，避免用旧内容把好缓存冲掉
        if (cachedVersion == null || Version.compare(parsed.version, cachedVersion) >= 0) {
            runCatching { store.write(sub.id, text, now) }
        }
        parsed.copy(fetchedAt = now)
    }

    /** 某个源成功返回的一份内容。 */
    private data class SourceHit(val text: String, val version: String)

    /** 并发拉取全部候选源，按源吞掉失败。 */
    private suspend fun fetchCandidates(url: String): List<SourceHit> =
        coroutineScope {
            RuleFetcher.candidateUrls(url)
                .map { candidate ->
                    async(Dispatchers.IO) {
                        runCatching {
                            val body = RuleFetcher.download(
                                candidate,
                                timeoutMs = RuleFetcher.SOURCE_TIMEOUT_MS,
                            )
                            val text = RuleFetcher.apiText(body)
                            RuleParser.parse(text)?.let { SourceHit(text, it.version) }
                        }.getOrNull()
                    }
                }
                .awaitAll()
                .filterNotNull()
        }

    /**
     * 当前生效的规则：按订阅顺序拼接，未启用或没有缓存的订阅直接跳过。
     * 顺序有意义 —— 引擎按数组顺序求值、第一条命中即停。
     */
    fun activeRules(ctx: Context, subs: List<RuleSubscription>): List<RuleSpec> = runCatching {
        val out = ArrayList<RuleSpec>()
        val store = cache(ctx)
        for (sub in subs) {
            if (!sub.enabled) continue
            val pkg = store.cached(sub.id) ?: continue
            out.addAll(pkg.rules)
        }
        out
    }.getOrDefault(emptyList())

    fun clearCache(ctx: Context, subId: String) = cache(ctx).clear(subId)
}
