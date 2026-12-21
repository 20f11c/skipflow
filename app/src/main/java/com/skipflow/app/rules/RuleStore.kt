package com.skipflow.app.rules

import android.content.Context
import com.skipflow.app.BuildConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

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

    /**
     * 选择本地生效的规则：官方源可能同时存在磁盘缓存与 APK 内置包，取版本较新的那份。
     *
     * 新版 APK 内置了修复后的官方规则时，旧缓存不能继续盖住内置版本（否则离线/远端不可用时
     * 修复永远生效不了）。版本相同时保留缓存（沿用其 fetchedAt 等状态），版本较旧的内置包不覆盖缓存。
     */
    internal fun preferNewerLocal(cached: RulePackage?, builtIn: RulePackage?): RulePackage? = when {
        cached == null -> builtIn
        builtIn == null -> cached
        Version.compare(builtIn.version, cached.version) > 0 -> builtIn
        else -> cached
    }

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
        // 缓存/校验和/回退文件读取全部放到 IO 线程：调用方（SubscriptionController）
        // 在 Main scope 直接调 checkOnly，不能把读盘带到主线程。
        val (cached, cachedChecksum) = withContext(Dispatchers.IO) {
            val store = cache(ctx)
            val local = runCatching { store.cached(sub.id) }.getOrNull()
            local to cachedChecksumOrCompute(ctx, store, sub.id)
        }
        val cachedVersion = cached?.version
        val results = fetchCandidates(sub.url, sub.id in OFFICIAL_IDS)
        if (results.isEmpty()) throw IOException("没有可用源（官方源签名验证失败或全部超时）")

        val best = results.reduce { a, b ->
            if (Version.compare(b.version, a.version) > 0) b else a
        }
        // 先比版本号；同类版本才比内容哈希；远端更旧绝不报更新。
        val remoteChecksum = withContext(Dispatchers.IO) { RuleCache.checksumOf(best.text) }
        val hasUpdate = shouldReportRemoteUpdate(
            remoteVersion = best.version,
            remoteChecksum = remoteChecksum,
            cachedVersion = cachedVersion,
            cachedChecksum = cachedChecksum,
        )
        RemoteVersion(
            version = best.version,
            hasUpdate = hasUpdate,
        )
    }

    /** [checkOnly] 的结果：远端版本号 + 相对本地是否有更新。 */
    data class RemoteVersion(val version: String, val hasUpdate: Boolean)

    /**
     * 拉取并落盘规则包。
     *
     * 普通拉取绝不把运行态/缓存降级到更旧的远端版本（远端更旧时保留并返回本地缓存）。
     * [forceReplace] 仅用于用户主动更换订阅地址：此时版本号失去可比性，验签/解析
     * 与写入全部成功才覆盖缓存；失败时旧缓存保持原样，绝不会先删后拉。
     */
    suspend fun fetch(
        ctx: Context,
        sub: RuleSubscription,
        forceReplace: Boolean = false,
    ): Result<RulePackage> = runCatching {
        val store = cache(ctx)
        val cached = withContext(Dispatchers.IO) {
            runCatching { store.cached(sub.id) }.getOrNull()
        }
        val cachedVersion = cached?.version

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
        // 远端比本地缓存旧：保留本地，不降级运行态，也不覆盖缓存。
        if (shouldKeepCachedPackage(parsed.version, cachedVersion, forceReplace)) {
            val local = cached ?: throw IOException(
                "远端版本较旧（${parsed.version} < ${cachedVersion.orEmpty()}），已保留本地缓存",
            )
            return@runCatching local
        }
        val now = System.currentTimeMillis()
        // 落盘：能走到这里时——forceReplace、首次缓存、同版本或更新版本——都可以写。
        // 写失败必须让调用方知道：更新没有真正持久化，不能报「更新成功」（Kimi优化方案 §3.5）。
        try {
            withContext(Dispatchers.IO) {
                store.write(sub.id, text, now, trust = best.trust)
            }
        } catch (e: java.io.IOException) {
            throw IOException("规则已下载但缓存写入失败：${e.message ?: "未知错误"}")
        }
        parsed.copy(fetchedAt = now)
    }

    /**
     * 本地内容哈希：优先读 `.sha`；缺失时直接按磁盘上的缓存 JSON 现算。
     * 这样旧版本遗留的缓存（没有 .sha）在同版本远端变更内容时仍能判定出差异；
     * 连缓存正文都读不到才返回 null（由上层按「无法证明相同 → 提示更新」保守处理）。
     */
    private fun cachedChecksumOrCompute(
        ctx: Context,
        store: RuleCache,
        subId: String,
    ): String? {
        store.cachedChecksum(subId)?.let { return it }
        return runCatching {
            val file = File(File(ctx.filesDir, RuleCache.CACHE_DIR), RuleCache.safeName(subId) + ".json")
            if (file.isFile) RuleCache.checksumOf(file.readText()).takeIf { it.isNotEmpty() } else null
        }.getOrNull()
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

/**
 * 远端相对本地缓存是否应提示更新：
 * - 远端更新 → true；
 * - 远端更旧 → false（绝不引导用户降级）；
 * - 同版本 → 比较内容哈希；本地哈希缺失视为「无法证明相同」，保守提示更新。
 */
internal fun shouldReportRemoteUpdate(
    remoteVersion: String,
    remoteChecksum: String,
    cachedVersion: String?,
    cachedChecksum: String?,
): Boolean {
    if (cachedVersion == null) return true
    val cmp = Version.compare(remoteVersion, cachedVersion)
    return when {
        cmp > 0 -> true
        cmp < 0 -> false
        else -> cachedChecksum == null || cachedChecksum != remoteChecksum
    }
}

/**
 * 拉取到的远端版本是否应被本地缓存挡下（返回 true = 保留旧缓存、忽略本次远端内容）。
 * 只有「非换源」且远端严格旧于本地缓存时才挡下；换源（forceReplace）版本号不可比。
 */
internal fun shouldKeepCachedPackage(
    remoteVersion: String,
    cachedVersion: String?,
    forceReplace: Boolean,
): Boolean {
    if (forceReplace || cachedVersion == null) return false
    return Version.compare(remoteVersion, cachedVersion) < 0
}
