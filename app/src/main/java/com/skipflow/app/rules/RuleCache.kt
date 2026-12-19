package com.skipflow.app.rules

import java.io.File
import java.io.IOException

/**
 * 规则包磁盘缓存：`rules/<subId>.json` + `.meta`（抓取时间）+ `.sha`（内容前 16 位校验）。
 *
 * 只做文件读写与安全文件名，不做网络、不持有 Context，离线可测。
 */
internal class RuleCache(
    private val dir: File,
    private val parse: (String) -> RulePackage? = RuleParser::parse,
) {
    fun cached(subId: String): RulePackage? = runCatching {
        val file = cacheFile(subId)
        if (!file.isFile) {
            null
        } else {
            val raw = file.readText()
            val (fetchedAt, trust) = readMeta(subId)
            parse(raw)?.copy(fetchedAt = fetchedAt, trust = trust,
                // signed 是 trust 的兼容派生字段
                signed = trust == RuleTrust.VERIFIED_OFFICIAL)
        }
    }.getOrNull()

    fun clear(subId: String) {
        // delete() 对不存在的文件返回 false，本来就不需要额外判断。
        runCatching { cacheFile(subId).delete() }
        runCatching { checksumFile(subId).delete() }
        runCatching { metaFile(subId).delete() }
    }

    fun cachedChecksum(subId: String): String? = runCatching {
        checksumFile(subId).takeIf { it.exists() }?.readText()?.trim()?.ifBlank { null }
    }.getOrNull()

    fun write(subId: String, raw: String, at: Long, trust: RuleTrust = RuleTrust.UNVERIFIED) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("缓存目录不可写")
        cacheFile(subId).writeText(raw)
        metaFile(subId).writeText("$at|${trust.name}")
        runCatching { checksumFile(subId).writeText(checksumOf(raw)) }
    }

    private fun cacheFile(subId: String): File = File(dir, safeName(subId) + ".json")

    private fun metaFile(subId: String): File = File(dir, safeName(subId) + META_SUFFIX)

    private fun checksumFile(subId: String): File = File(dir, safeName(subId) + ".sha")

    /** 读 meta：兼容旧格式（纯时间戳 = UNVERIFIED）。返回 (fetchedAt, trust)。 */
    private fun readMeta(subId: String): Pair<Long, RuleTrust> = runCatching {
        val text = metaFile(subId).takeIf { it.isFile }?.readText()?.trim()
        if (text.isNullOrBlank()) return@runCatching 0L to RuleTrust.UNVERIFIED
        val parts = text.split('|', limit = 2)
        val at = parts[0].toLongOrNull() ?: 0L
        val trust = parts.getOrNull(1)?.let { runCatching { RuleTrust.valueOf(it) }.getOrNull() }
            ?: RuleTrust.UNVERIFIED
        at to trust
    }.getOrDefault(0L to RuleTrust.UNVERIFIED)

    companion object {
        const val CACHE_DIR = "rules"
        private const val META_SUFFIX = ".meta"

        /**
         * 订阅 id 拼进文件名前先洗一遍。
         * id 可能来自导入的订阅文件，带 `../` 会写到缓存目录外面 —— 只保留安全字符最省心。
         */
        fun safeName(id: String): String {
            val cleaned = id.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
            return if (cleaned.isEmpty()) "_" else cleaned.take(64)
        }

        /** 内容哈希（SHA-256 前 16 位十六进制）：版本号相同时用来判断内容是否真的变了。 */
        fun checksumOf(text: String): String = runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            md.digest(text.toByteArray(Charsets.UTF_8))
                .take(8)
                .joinToString("") { "%02x".format(it) }
        }.getOrDefault("")
    }
}
