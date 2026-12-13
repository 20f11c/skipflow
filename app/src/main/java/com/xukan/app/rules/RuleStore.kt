package com.xukan.app.rules

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 规则包的拉取、解析与磁盘缓存。
 *
 * 这一层的铁律：**任何失败都不抛给调用方**。拉不到就用上一次的缓存，
 * 连缓存都没有就返回空规则 —— 最坏情况是「不自动操作」，不是「App 崩了」。
 * 因为要跑网络，[fetch] 是同步阻塞的，后台线程由调用方起（项目没有 coroutines 依赖）。
 */
object RuleStore {

    /** 一个规则包只服务一个 App，所以 id 直接用包名，文件名也一样（rules/<包名>.json）。 */
    const val OFFICIAL_ID = "com.phoenix.read"
    /** 第二个内置官方源：抖音。两条都随 App 打包，开箱即用，无需用户手动加订阅。 */
    const val OFFICIAL_ID_DOUYIN = "com.ss.android.ugc.aweme"
    /** 官方源 id 集合：判断「这是内置源」用这个，别只认红果。 */
    val OFFICIAL_IDS = setOf(OFFICIAL_ID, OFFICIAL_ID_DOUYIN)
    const val OFFICIAL_URL_PRIMARY =
        "https://cdn.jsdelivr.net/gh/20f11c/xukan@main/rules/com.phoenix.read.json"
    const val DOUYIN_URL_PRIMARY =
        "https://cdn.jsdelivr.net/gh/20f11c/xukan@main/rules/com.ss.android.ugc.aweme.json"
    /** 官方源的 raw 镜像。实际取源时由 [candidateUrls] 自动推导，这里保留作对照说明。 */
    const val OFFICIAL_URL_FALLBACK =
        "https://raw.githubusercontent.com/20f11c/xukan/main/rules/com.phoenix.read.json"

    private const val CACHE_DIR = "rules"
    private const val META_SUFFIX = ".meta"
    private const val MAX_BYTES = 256 * 1024
    private const val MAX_RULES = 200
    private const val TIMEOUT_MS = 10_000
    /** 单源超时：并发拉取时用，超时立即丢弃这条源，不拖累其它源。 */
    private const val SOURCE_TIMEOUT_MS = 8_000
    private const val DEFAULT_COOLDOWN_MS = 1500L

    private val TYPES = setOf(
        "pageText", "viewId", "className", "clickText", "sparse", "adBadge", "nodeState",
    )
    /** nodeState 支持的节点状态名，来自 AccessibilityNodeInfo 的布尔属性。 */
    private val NODE_STATES = setOf(
        "editable", "clickable", "scrollable", "checkable", "selected", "focused",
    )
    private val ACTIONS = setOf("swipeUp", "swipeDown", "click", "back", "wait", "none")
    private val REGIONS = setOf("any", "topRight", "topLeft")

    // ------------------------------------------------------------- public

    /**
     * 解析一段规则包 JSON。外部（UI、内置资产）需要自己拿到原始文本时用这个。
     * 解析失败返回 null，不抛异常。
     */
    fun parse(raw: String): RulePackage? = parsePackage(raw)

    /**
     * 打包进 APK 的内置规则（`assets/rules/<包名>.json`）。
     *
     * 存在的意义是「第一次装上、还没联网」时也能立刻跑起来：没有它，
     * 首启拉不到规则就是完全静止，用户只会觉得这 App 坏了。
     * 两条官方规则（红果、抖音）都打包了，按 id 读取对应那条。
     */
    fun builtIn(ctx: Context, subId: String = OFFICIAL_ID): RulePackage? = runCatching {
        if (subId !in OFFICIAL_IDS) return null
        val raw = ctx.assets.open("rules/$subId.json").bufferedReader().use { it.readText() }
        parsePackage(raw)
    }.getOrNull()

    /**
     * 读磁盘缓存。文件不存在、内容坏了、schema 不认识，一律返回 null。
     *
     * [RulePackage.fetchedAt] 由同目录的 `.meta` 补齐：原始文本保持可读，
     * 时间戳单独存，避免为了加个字段去重写整份 JSON。
     */
    fun cached(ctx: Context, subId: String): RulePackage? = runCatching {
        val file = cacheFile(ctx, subId)
        if (!file.isFile) {
            null
        } else {
            parsePackage(file.readText())?.copy(fetchedAt = readFetchedAt(ctx, subId))
        }
    }.getOrNull()

    /**
     * 拉取并解析，成功时写入缓存。
     *
     * 失败用 [Result] 表达而不是异常，调用方据此更新 `lastError` 并继续用旧缓存。
     */
    /**
     * 只检查远端版本，**不落盘**。
     *
     * 和 [fetch] 的区别：fetch 会直接把内容写进缓存（检查即更新），
     * 所以「有新版本」这个状态永远看不到 —— 检查完就已经是最新版了。
     * 这个方法只回报远端有什么，由调用方决定要不要更新。
     */
    suspend fun checkOnly(ctx: Context, sub: RuleSubscription): Result<RemoteVersion> = runCatching {
        val cachedVersion = runCatching { cached(ctx, sub.id)?.version }.getOrNull()
        val candidates = candidateUrls(sub.url)
        val results = coroutineScope {
            candidates.map { url ->
                async(Dispatchers.IO) {
                    runCatching {
                        val body = download(url, timeoutMs = SOURCE_TIMEOUT_MS)
                        val text = apiText(body)
                        parsePackage(text)?.let { SourceHit(text, it.version) }
                    }.getOrNull()
                }
            }.awaitAll().filterNotNull()
        }
        if (results.isEmpty()) throw IOException("三个源都失败或超时")

        val best = results.reduce { a, b ->
            if (compareVersion(b.version, a.version) > 0) b else a
        }
        // 先比版本号；版本号相同时再比内容哈希 —— 同一天多次更新如果忘了加序号，
        // 版本号会一样，只比版本会漏掉更新。哈希兜住这种情况。
        val newer = cachedVersion == null || compareVersion(best.version, cachedVersion) > 0
        val changed = !newer && cachedChecksum(ctx, sub.id)?.let { it != checksumOf(best.text) } == true
        RemoteVersion(
            version = best.version,
            hasUpdate = newer || changed,
        )
    }

    /** [checkOnly] 的结果：远端版本号 + 相对本地是否有更新。 */
    data class RemoteVersion(val version: String, val hasUpdate: Boolean)

    suspend fun fetch(ctx: Context, sub: RuleSubscription): Result<RulePackage> = runCatching {
        val cachedVersion = runCatching { cached(ctx, sub.id)?.version }.getOrNull()

        // 三条源并发拉取：jsDelivr / raw.githubusercontent / GitHub API。
        // 并发的原因：串行时只要第一条（jsDelivr）卡住或返回旧内容，整体就被拖慢；
        // 并发后每个源独立计时，超时的那条直接丢弃，谁先拿到有效内容都不影响其它源。
        // 全部返回后按版本号取最新 —— jsDelivr 缓存命中时也返回 200 + 旧内容，
        // 所以「HTTP 成功」不等于「内容最新」，必须比版本号。
        val candidates = candidateUrls(sub.url)
        val results = coroutineScope {
            candidates
                .map { url ->
                    async(Dispatchers.IO) {
                        runCatching {
                            val body = download(url, timeoutMs = SOURCE_TIMEOUT_MS)
                            val text = apiText(body)
                            val pkg = parsePackage(text)
                            if (pkg == null) null else SourceHit(text, pkg.version)
                        }.getOrNull()
                    }
                }
                .awaitAll()
                .filterNotNull()
        }

        if (results.isEmpty()) throw IOException("三个源都失败或超时")

        // 版本最新优先；版本相同时保留靠前的源（candidateUrls 已按优先级排序）
        val best = results.reduce { a, b ->
            if (compareVersion(b.version, a.version) > 0) b else a
        }
        val text = best.text
        val parsed = parsePackage(text)
            ?: throw IOException("规则包不合法：schemaVersion、必填字段或规则数超限")
        val now = System.currentTimeMillis()
        // 落盘：只有比缓存新才覆盖，避免用旧内容把好缓存冲掉
        if (cachedVersion == null || compareVersion(parsed.version, cachedVersion) >= 0) {
            runCatching { writeCache(ctx, sub.id, text, now) }
        }
        parsed.copy(fetchedAt = now)
    }

    /**
     * 一个订阅地址对应的候选源，按优先级排列。
     *
     * jsDelivr 与 raw 是同一份文件的镜像，API 是最后的保障 —— 三者都指向同一个仓库路径，
     * 所以内容应当一致；不一致时说明前者缓存了旧版，由 [fetch] 按版本号择优。
     */
    private fun candidateUrls(url: String): List<String> {
        val out = ArrayList<String>()
        out.add(url)
        val gh = githubPathOf(url) ?: return out
        val (owner, repo, ref, path) = gh
        val rawUrl = "https://raw.githubusercontent.com/$owner/$repo/$ref/$path"
        if (rawUrl != url) out.add(rawUrl)
        val apiUrl = "https://api.github.com/repos/$owner/$repo/contents/$path?ref=$ref"
        if (apiUrl != url) out.add(apiUrl)
        return out
    }

    /** 从 jsDelivr / raw 地址解析出 (owner, repo, ref, path)；非 GitHub 地址返回 null。 */
    private fun githubPathOf(url: String): GithubPath? = try {
        val u = java.net.URI(url)
        val host = u.host.orEmpty()
        val segs = u.path.trim('/').split('/')
        when {
            host.endsWith("jsdelivr.net") && segs.size >= 4 && segs[0] == "gh" -> {
                val repoRef = segs[2]
                val at = repoRef.indexOf('@')
                GithubPath(
                    owner = segs[1],
                    repo = if (at >= 0) repoRef.substring(0, at) else repoRef,
                    ref = if (at >= 0) repoRef.substring(at + 1) else "main",
                    path = segs.drop(3).joinToString("/"),
                )
            }
            host == "raw.githubusercontent.com" && segs.size >= 4 -> GithubPath(
                owner = segs[0],
                repo = segs[1],
                ref = segs[2],
                path = segs.drop(3).joinToString("/"),
            )
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    /** 某个源成功返回的一份内容。 */
    private data class SourceHit(val text: String, val version: String)

    private data class GithubPath(
        val owner: String,
        val repo: String,
        val ref: String,
        val path: String,
    )

    /** GitHub API 的 contents 响应是 base64 包着的；普通规则包原样返回。 */
    private fun apiText(raw: String): String =
        if (raw.trimStart().startsWith("{") && raw.contains("\"content\"")) {
            decodeApiContent(raw)
        } else {
            raw
        }

    /**
     * 当前生效的规则：按订阅顺序拼接，未启用或没有缓存的订阅直接跳过。
     *
     * 顺序有意义 —— 引擎按数组顺序求值、第一条命中即停，所以订阅列表的先后
     * 就是规则优先级。
     */
    fun activeRules(ctx: Context, subs: List<RuleSubscription>): List<RuleSpec> = runCatching {
        val out = ArrayList<RuleSpec>()
        for (sub in subs) {
            if (!sub.enabled) continue
            val pkg = cached(ctx, sub.id) ?: continue
            out.addAll(pkg.rules)
        }
        out
    }.getOrDefault(emptyList())

    fun clearCache(ctx: Context, subId: String) {
        // delete() 对不存在的文件返回 false，本来就不需要额外判断。
        runCatching { cacheFile(ctx, subId).delete() }
        runCatching { checksumFile(ctx, subId).delete() }
        runCatching { metaFile(ctx, subId).delete() }
    }

    // ---------------------------------------------------------- transport

    /** 版本号按段比较：1.10.0 > 1.9.0。非数字段按 0 处理。 */
    private fun compareVersion(a: String, b: String): Int {
        val va = a.split('.').mapNotNull { it.toIntOrNull() }
        val vb = b.split('.').mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(va.size, vb.size)) {
            val x = va.getOrElse(i) { 0 }
            val y = vb.getOrElse(i) { 0 }
            if (x != y) return x - y
        }
        return 0
    }

    private fun decodeApiContent(raw: String): String {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
        val content = obj.optString("content", "")
        if (content.isBlank()) return raw
        return runCatching {
            String(
                android.util.Base64.decode(content.replace("\n", ""), android.util.Base64.DEFAULT),
                Charsets.UTF_8,
            )
        }.getOrElse { raw }
    }

    private fun download(url: String, timeoutMs: Int = TIMEOUT_MS): String {
        val conn = URL(url).openConnection() as? HttpURLConnection
            ?: throw IOException("非 HTTP(S) 地址")
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "GET"
        conn.instanceFollowRedirects = true
        // 规则包只有几 KB，不压缩省掉解压逻辑，也避开个别 CDN 无视 Accept-Encoding 回 gzip。
        conn.setRequestProperty("Accept-Encoding", "identity")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            // 声明了长度就先拒收，省得为超大响应白下载 256KB 以上。
            if (conn.contentLengthLong > MAX_BYTES) throw IOException("规则包超过 256KB")
            return String(readLimited(conn.inputStream), Charsets.UTF_8)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /** 分块读并计数：chunked 响应没有 Content-Length，只能边读边拦。 */
    private fun readLimited(input: java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        input.use {
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_BYTES) throw IOException("规则包超过 256KB")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------------- cache

    private fun cacheDir(ctx: Context): File = File(ctx.filesDir, CACHE_DIR)

    private fun cacheFile(ctx: Context, subId: String): File =
        File(cacheDir(ctx), safeName(subId) + ".json")

    private fun metaFile(ctx: Context, subId: String): File =
        File(cacheDir(ctx), safeName(subId) + META_SUFFIX)

    /**
     * 订阅 id 拼进文件名前先洗一遍。
     *
     * id 可能来自导入的订阅文件，带 `../` 会写到缓存目录外面 —— 只保留安全字符最省心。
     */
    private fun safeName(id: String): String {
        val cleaned = id.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
        return if (cleaned.isEmpty()) "_" else cleaned.take(64)
    }

    /** 内容哈希（SHA-256 前 16 位十六进制）：版本号相同时用来判断内容是否真的变了。 */
    private fun checksumOf(text: String): String = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        md.digest(text.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    private fun checksumFile(ctx: Context, subId: String): File =
        File(cacheDir(ctx), safeName(subId) + ".sha")

    private fun cachedChecksum(ctx: Context, subId: String): String? = runCatching {
        checksumFile(ctx, subId).takeIf { it.exists() }?.readText()?.trim()?.ifBlank { null }
    }.getOrNull()

    private fun writeCache(ctx: Context, subId: String, raw: String, at: Long) {
        val dir = cacheDir(ctx)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("缓存目录不可写")
        cacheFile(ctx, subId).writeText(raw)
        metaFile(ctx, subId).writeText(at.toString())
        runCatching { checksumFile(ctx, subId).writeText(checksumOf(raw)) }
    }

    private fun readFetchedAt(ctx: Context, subId: String): Long = runCatching {
        val file = metaFile(ctx, subId)
        if (!file.isFile) 0L else file.readText().trim().toLongOrNull() ?: 0L
    }.getOrDefault(0L)

    // ------------------------------------------------------------ parsing

    /**
     * 解析整包。顶层任何一项不合规都返回 null（整包拒收），
     * 单条规则不合规只丢那条并记 warning。
     */
    private fun parsePackage(raw: String): RulePackage? {
        // 静态托管常给 UTF-8 BOM，org.json 会把它当成非法字符。
        val root = runCatching { JSONObject(raw.removePrefix("\uFEFF")) }.getOrNull() ?: return null

        // 不认识的 schemaVersion 一律拒收：新格式可能有本版 App 理解不了的语义。
        if (root.optInt("schemaVersion", -1) != 1) return null
        val name = root.textOrNull("name") ?: return null
        val packageName = root.textOrNull("package") ?: return null
        val version = root.textOrNull("version") ?: return null
        // 版本号约定用点分数字（推荐日期形式 2026.12.11）。
        // 不合规只记警告、不拒收整包 —— 第三方源写 v1.0 之类的很常见，
        // 为此让整个规则包失效太严格；比较时按数字段处理即可。
        val versionOk = version.matches(Regex("""\d+(\.\d+)*"""))
        val rules = root.optJSONArray("rules") ?: return null
        if (rules.length() > MAX_RULES) return null

        // 规则包声明的开关：UI 据此渲染，用户切换后实时生效
        val switchList = ArrayList<RuleSwitch>()
        root.optJSONArray("switches")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.textOrNull("id") ?: continue
                switchList += RuleSwitch(
                    id = id,
                    label = obj.textOrNull("label") ?: id,
                    description = obj.textOrNull("description").orEmpty(),
                    defaultOn = obj.optBoolean("defaultOn", false),
                )
            }
        }

        val warnings = ArrayList<String>()
        if (!versionOk) warnings += "version \"$version\" 不是点分数字，建议用 2026.12.11 这类格式"
        val specs = ArrayList<RuleSpec>(rules.length())
        for (i in 0 until rules.length()) {
            val obj = rules.optJSONObject(i)
            if (obj == null) {
                warnings += "rules[$i]: 不是对象，已丢弃"
                continue
            }
            parseRule(obj, warnings)?.let { specs += it }
        }

        // 规则引用了未声明的开关 → 该规则永远匹配不到，记警告并清空 switch
        val declared = switchList.map { it.id }.toSet()
        val fixed = specs.map { spec ->
            if (spec.switch.isNotEmpty() && spec.switch !in declared) {
                warnings += "${spec.id}: 引用了未声明的开关 \"${spec.switch}\"，已忽略"
                spec.copy(switch = "")
            } else {
                spec
            }
        }

        return RulePackage(
            schemaVersion = 1,
            name = name,
            packageName = packageName,
            version = version,
            minAppVersion = root.textOrNull("minAppVersion"),
            rules = fixed,
            switches = switchList,
            // 签名只作来源标识：规则源对第三方开放，真正的信任是「用户信任他填的 URL」，
            // 所以这里不做密码学校验，有 signature 字段就认为它标了来源。
            signed = !root.isNull("signature"),
            warnings = warnings,
            fetchedAt = 0L,
            homepage = root.textOrNull("homepage"),
        )
    }

    /** 解析单条规则，非法返回 null 并把原因（含 id）追加到 [warnings]。 */
    private fun parseRule(obj: JSONObject, warnings: MutableList<String>): RuleSpec? {
        val id = obj.textOrNull("id")
        if (id == null) {
            warnings += "存在缺少 id 的规则，已丢弃"
            return null
        }
        val type = obj.textOrNull("type")
        if (type == null || type !in TYPES) {
            warnings += "$id: type「${type ?: "缺失"}」不支持，已丢弃"
            return null
        }
        val action = obj.textOrNull("action")
        if (action == null || action !in ACTIONS) {
            warnings += "$id: action「${action ?: "缺失"}」不支持，已丢弃"
            return null
        }
        // clickText 的语义就是「点这个节点」，配别的动作没有意义，宁可丢弃也不要替用户猜。
        if (type == "clickText" && action != "click") {
            warnings += "$id: clickText 只能配 click，已丢弃"
            return null
        }

        val anchor = obj.optJSONObject("anchor")
        if (anchor == null) {
            warnings += "$id: 缺少 anchor，已丢弃"
            return null
        }
        // 兜底规则没有阈值就等于「任何页面都像广告」，比不生效危险得多。
        if (type == "sparse" && (!anchor.has("maxNodes") || !anchor.has("maxPageTextLen"))) {
            warnings += "$id: sparse 需要 maxNodes 与 maxPageTextLen，已丢弃"
            return null
        }

        val regexes = anchor.textList("regex")
        // 这里先试编译：坏正则会静默地让规则永不命中，不如丢掉并告诉用户是哪条。
        for (r in regexes) {
            if (runCatching { Regex(r) }.isFailure) {
                warnings += "$id: 正则「$r」编译失败，整条已丢弃"
                return null
            }
        }

        val region = anchor.textOrNull("region") ?: "any"
        val regionOk = region in REGIONS
        if (!regionOk) warnings += "$id: region「$region」不支持，按 any 处理"

        return RuleSpec(
            id = id,
            type = type,
            action = action,
            any = anchor.textList("any"),
            regex = regexes,
            contains = anchor.textList("contains"),
            exclude = anchor.textList("exclude"),
            require = anchor.textList("require"),
            requireState = anchor.textOrNull("requireState") ?: "",
            minPageTextLen = anchor.optInt("minPageTextLen", -1),
            minNodes = anchor.optInt("minNodes", -1),
            state = anchor.textOrNull("state") ?: "",
            excludeState = anchor.textOrNull("excludeState") ?: "",
            maxPageTextLen = anchor.optInt("maxPageTextLen", -1),
            maxNodes = anchor.optInt("maxNodes", -1),
            maxWidthRatio = anchor.optDouble("maxWidthRatio", -1.0).toFloat(),
            maxHeightRatio = anchor.optDouble("maxHeightRatio", -1.0).toFloat(),
            region = if (regionOk) region else "any",
            immediate = obj.optBoolean("immediate", false),
            // 负的冷却/确认时长没有语义，夹到 0，免得引擎那边再判一次。
            cooldownMs = obj.optLong("cooldownMs", DEFAULT_COOLDOWN_MS).coerceAtLeast(0L),
            confirmMs = obj.optLong("confirmMs", 0L).coerceAtLeast(0L),
            skipGuardrails = obj.optBoolean("skipGuardrails", false),
            switch = obj.optString("switch", ""),
            note = obj.textOrNull("note") ?: "",
        )
    }

    /** 只接受字符串：数字/对象一律当作缺失，避免 `1.0` / `"1.0"` 之类的歧义。 */
    private fun JSONObject.textOrNull(key: String): String? {
        val v = opt(key) as? String
        return if (v.isNullOrBlank()) null else v.trim()
    }

    /** 字符串数组；非字符串元素静默跳过（数组本身坏了不算整条规则坏）。 */
    private fun JSONObject.textList(key: String): List<String> {
        val arr: JSONArray = optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.opt(i) as? String
            if (!v.isNullOrBlank()) out += v.trim()
        }
        return out
    }
}
