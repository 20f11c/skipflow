package com.skipflow.app.rules

import android.content.Context
import com.skipflow.app.BuildConfig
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
        // 内置规则必须验签通过；签名文件随 APK 一起发布，防篡改（Kimi优化方案 §3.1）。
        val sig = runCatching {
            ctx.assets.open("rules/$subId.json.sig").bufferedReader().use { it.readText() }
        }.getOrNull()
        val trust = if (sig != null && RuleSignature.verifyOfficial(raw, sig)) {
            RuleTrust.VERIFIED_OFFICIAL
        } else {
            // 内置包验签失败属于严重异常（APK 被篡改或发布流程漏签），拒收。
            return null
        }
        RuleParser.parse(raw, trust = trust)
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
        val results = fetchCandidates(sub.url, sub.id in OFFICIAL_IDS)
        if (results.isEmpty()) throw IOException("没有可用源（官方源签名验证失败或全部超时）")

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
        // 官方源额外下载 .sig 验签，验签失败的源直接丢弃（Kimi优化方案 §3.1）。
        val results = fetchCandidates(sub.url, sub.id in OFFICIAL_IDS)
        if (results.isEmpty()) throw IOException("没有可用源（官方源签名验证失败或全部超时）")

        // 版本最新优先；版本相同时保留靠前的源（candidateUrls 已按优先级排序）
        val best = results.reduce { a, b ->
            if (Version.compare(b.version, a.version) > 0) b else a
        }
        val text = best.text
        val parsed = RuleParser.parse(text, trust = best.trust)
            ?: throw IOException("规则包不合法：schemaVersion、必填字段或规则数超限")
        // minAppVersion 不满足时明确失败，让 UI 显示原因；不要等编译期静默跳过整包（Kimi优化方案 C4）。
        if (!Version.atLeast(BuildConfig.VERSION_NAME, parsed.minAppVersion)) {
            throw IOException("规则包需要 App 版本 ≥ ${parsed.minAppVersion}")
        }
        val now = System.currentTimeMillis()
        // 落盘：只有不比缓存旧才覆盖，避免用旧内容把好缓存冲掉。
        // 写失败必须让调用方知道：更新没有真正持久化，不能报「更新成功」（Kimi优化方案 §3.5）。
        if (cachedVersion == null || Version.compare(parsed.version, cachedVersion) >= 0) {
            try {
                store.write(sub.id, text, now, trust = best.trust)
            } catch (e: java.io.IOException) {
                throw IOException("规则已下载但缓存写入失败：${e.message ?: "未知错误"}")
            }
        }
        parsed.copy(fetchedAt = now)
    }

    /** 某个源成功返回的一份内容及其信任状态。 */
    private data class SourceHit(val text: String, val version: String, val trust: RuleTrust)

    /**
     * 并发拉取全部候选源，按源吞掉失败。
     * [isOfficial] = true 时，每个源必须附 .sig 且验签通过，否则该源被丢弃。
     */
    private suspend fun fetchCandidates(url: String, isOfficial: Boolean): List<SourceHit> =
        coroutineScope {
            RuleFetcher.candidateUrls(url)
                .map { candidate ->
                    async(Dispatchers.IO) {
                        runCatching {
                            // 先拿原始下载字节：验签必须针对原始内容，不能先经 apiText 转换，
                            // 否则规则包里出现 "content" 字样会被误当 GitHub API 响应解码（Kimi优化方案 阶段C）。
                            val body = RuleFetcher.download(
                                candidate,
                                timeoutMs = RuleFetcher.SOURCE_TIMEOUT_MS,
                            )
                            val isApi = RuleFetcher.isApiSource(candidate)
                            // 只有 GitHub API 源需要 base64 解码；镜像/原始源直接用原文。
                            val text = if (isApi) RuleFetcher.apiText(body) else body

                            val trust = if (isOfficial) {
                                // 官方源强制验签：API 源无 sidecar 直接跳过；镜像源下载 .sig 并验原始字节。
                                if (isApi) return@runCatching null
                                val sig = RuleFetcher.download(
                                    "$candidate.sig",
                                    timeoutMs = RuleFetcher.SOURCE_TIMEOUT_MS,
                                )
                                if (!RuleSignature.verifyOfficial(body, sig)) {
                                    return@runCatching null
                                }
                                RuleTrust.VERIFIED_OFFICIAL
                            } else {
                                RuleTrust.UNVERIFIED
                            }
                            RuleParser.parse(text, trust = trust)?.let {
                                SourceHit(text, it.version, trust)
                            }
                        }.getOrNull()
                    }
                }
                .awaitAll()
                .filterNotNull()
        }

    fun clearCache(ctx: Context, subId: String) = cache(ctx).clear(subId)
}
