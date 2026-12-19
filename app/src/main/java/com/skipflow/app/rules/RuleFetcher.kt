package com.skipflow.app.rules

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * 规则包的网络传输：候选源推导、GitHub API content 解码、限长下载。
 *
 * 并发与版本择优由 RuleStore 编排；这里只负责「一个 URL -> 文本」，
 * 任何异常向上抛，由调用方按源丢弃。
 */
internal object RuleFetcher {
    const val MAX_BYTES = 256 * 1024
    const val TIMEOUT_MS = 10_000
    /** 单源超时：并发拉取时用，超时立即丢弃这条源，不拖累其它源。 */
    const val SOURCE_TIMEOUT_MS = 8_000
    /** 受控重定向最大跳数。 */
    private const val MAX_REDIRECTS = 3

    /**
     * 一个订阅地址对应的候选源，按优先级排列。
     * jsDelivr 与 raw 是同一份文件的镜像，API 是最后的保障。
     */
    fun candidateUrls(url: String): List<String> {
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
        val u = URI(url)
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

    private data class GithubPath(
        val owner: String,
        val repo: String,
        val ref: String,
        val path: String,
    )

    /**
     * 是否 GitHub API 源（contents 接口返回 base64 包装，需要 [apiText] 解码）。
     * 官方源没有 sidecar，客户端会跳过 API 源；仅第三方 GitHub 链接会用到。
     */
    fun isApiSource(url: String): Boolean = url.contains("api.github.com")

    /** GitHub API 的 contents 响应是 base64 包着的；普通规则包原样返回。 */
    fun apiText(raw: String): String =
        if (raw.trimStart().startsWith("{") && raw.contains("\"content\"")) {
            decodeApiContent(raw)
        } else {
            raw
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

    fun download(url: String, timeoutMs: Int = TIMEOUT_MS): String {
        var current = url
        // 受控重定向：关闭自动跟随，逐跳校验 HTTPS 与跳数，避免被重定向到内网/明文（Kimi优化方案 §3.6）。
        for (hop in 0..MAX_REDIRECTS) {
            val conn = URL(current).openConnection() as? HttpURLConnection
                ?: throw IOException("非 HTTP(S) 地址")
            requireHttps(current)
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = false
            // 规则包只有几 KB，不压缩省掉解压逻辑，也避开个别 CDN 无视 Accept-Encoding 回 gzip。
            conn.setRequestProperty("Accept-Encoding", "identity")
            try {
                val code = conn.responseCode
                if (code in 300..399 && code != 304) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IOException("重定向缺少 Location")
                    if (hop >= MAX_REDIRECTS) throw IOException("重定向次数超过 $MAX_REDIRECTS")
                    current = resolveLocation(current, location)
                    continue
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                // 声明了长度就先拒收，省得为超大响应白下载 256KB 以上。
                if (conn.contentLengthLong > MAX_BYTES) throw IOException("规则包超过 256KB")
                return String(readLimited(conn.inputStream), Charsets.UTF_8)
            } finally {
                runCatching { conn.disconnect() }
            }
        }
        throw IOException("重定向次数超过 $MAX_REDIRECTS")
    }

    /** 只接受 https://，明文与 file/content 等协议一律拒绝。 */
    private fun requireHttps(url: String) {
        val scheme = runCatching { URI(url).scheme?.lowercase() }.getOrNull()
        if (scheme != "https") throw IOException("仅允许 https 规则源，实际为 $scheme")
    }

    /** 解析相对重定向地址；结果仍必须是绝对路径且由下一次循环校验 HTTPS。 */
    private fun resolveLocation(base: String, location: String): String =
        URI(base).resolve(location).toString()

    /** 分块读并计数：chunked 响应没有 Content-Length，只能边读边拦。 */
    private fun readLimited(input: InputStream): ByteArray {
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
}
