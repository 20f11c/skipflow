package com.skipflow.capture

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * 采集器的应用内更新。
 *
 * 和主 App 的更新器同一套路子，但少一层：采集器只有调试版，
 * 固定从 GitHub Release 的 `debug` tag 里取 `capture-debug.apk`。
 *
 * 为什么加它：采集器以前只能手动装包，改完 bug 得让用户自己找链接下载。
 * 现在打开就能检查更新、带进度下载、下完自动拉起安装。
 */
object Updater {

    private const val API = "https://api.github.com/repos/20f11c/skipflow/releases/tags/debug"
    private const val ASSET_NAME = "capture-debug.apk"
    private const val PREFS = "capture_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    /** Release API 响应远小于 1MB；限长读取防止异常响应吃内存（Kimi优化方案 B5）。 */
    private const val MAX_CHECK_RESPONSE_BYTES = 1024 * 1024

    /** 两次自动检查的最短间隔；吸收切后台/旋转屏幕这类重复触发。 */
    private const val AUTO_CHECK_INTERVAL_MS = 10L * 60 * 1000

    /** 下载进度回调。 */
    sealed class Result {
        data class Progress(val downloaded: Long, val total: Long) : Result()
        data class Done(val uri: Uri) : Result()
        data class Failed(val reason: String) : Result()
    }

    /** 远端版本信息。 */
    data class Release(val versionName: String, val versionCode: Int, val url: String)

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    /**
     * 检查是否有新版；返回 null 表示已是最新或检查失败。
     *
     * 采集器和主 App 共用同一个 `debug` release，但版本是独立的，
     * 所以 CI 在 release body 里额外写了 `capture-version` / `capture-code` 两行。
     * 这里只认这两行，绝不拿主 App 的 code 来比 —— 那是两个不同的计数体系。
     */
    /** 启动时是否该自动检查更新。每次打开都查，10 分钟内重复启动跳过。 */
    fun shouldAutoCheck(ctx: Context): Boolean {
        val last = ctx.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK, 0L)
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS
    }

    /** 记录已检查（自动检查用，手动检查不写）。 */
    fun markChecked(ctx: Context) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
    }

    fun check(ctx: Context): Release? = runCatching {
        val conn = URL(API).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "skipflow-capture")
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        val body = readLimited(conn.inputStream)
        val root = JSONObject(body)

        val assets = root.optJSONArray("assets") ?: return null
        var url = ""
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("name") == ASSET_NAME) {
                url = a.optString("browser_download_url", "")
                break
            }
        }
        if (url.isBlank()) return null

        val notes = root.optString("body", "")
        val name = Regex("capture-version:\\s*([\\w.]+)").find(notes)?.groupValues?.get(1)
        val code = Regex("capture-code:\\s*(\\d+)").find(notes)?.groupValues?.get(1)?.toIntOrNull()
        if (name == null || code == null) return null
        // 只比 versionCode：整数没有解析歧义
        if (code <= currentVersionCode(ctx)) return null
        Release(versionName = name, versionCode = code, url = url)
    }.getOrNull()

    /** 限长读取检查响应，超出上限抛异常，被 check 的 runCatching 吞成 null（检查失败）。 */
    private fun readLimited(input: java.io.InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        input.use {
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_CHECK_RESPONSE_BYTES) {
                    throw java.io.IOException("检查响应超过 ${MAX_CHECK_RESPONSE_BYTES / 1024}KB")
                }
                out.write(buf, 0, n)
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun currentVersionCode(ctx: Context): Int = runCatching {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) p.longVersionCode.toInt()
        else {
            @Suppress("DEPRECATION")
            p.versionCode
        }
    }.getOrDefault(0)

    /** 应用内下载，进度实时回传。调用方需自行放到后台线程。 */
    fun download(ctx: Context, release: Release, onResult: (Result) -> Unit) {
        cancelled = false
        val url = release.url
        val dir = File(ctx.applicationContext.filesDir, "updates").apply { mkdirs() }
        val capFile = File(dir, "capture-update.apk")
        val partFile = File(dir, "capture-update.apk.part")
        runCatching { if (partFile.exists()) partFile.delete() }

        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "skipflow-capture")
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = true
            if (conn.responseCode !in 200..299) {
                onResult(Result.Failed("服务器返回 ${conn.responseCode}"))
                return
            }
            val total = conn.contentLengthLong
            var done = 0L
            var lastPct = -1
            FileOutputStream(partFile).use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        if (cancelled) {
                            onResult(Result.Failed("已取消"))
                            runCatching { partFile.delete() }
                            return
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != lastPct) {
                            lastPct = pct
                            onResult(Result.Progress(done, total))
                        }
                    }
                    out.flush()
                }
            }
            onResult(Result.Progress(done, total))

            if (!partFile.exists() || partFile.length() < 100_000L) {
                onResult(Result.Failed("文件不完整"))
                runCatching { partFile.delete() }
                return
            }
            val valid = runCatching {
                ZipFile(partFile).use { it.getEntry("AndroidManifest.xml") != null }
            }.getOrDefault(false)
            if (!valid) {
                onResult(Result.Failed("安装包校验失败"))
                runCatching { partFile.delete() }
                return
            }
            val identityError = verifyArchiveIdentity(ctx, partFile, release.versionCode)
            if (identityError != null) {
                onResult(Result.Failed(identityError))
                runCatching { partFile.delete() }
                return
            }
            if (!commitDownloadedApk(partFile, capFile)) {
                runCatching { partFile.delete() }
                onResult(Result.Failed("保存失败"))
                return
            }
            onResult(Result.Done(uriOf(ctx, capFile)))
        } catch (e: Exception) {
            onResult(Result.Failed(e.message ?: "下载失败"))
            runCatching { partFile.delete() }
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * 校验下载包身份：包名、versionCode、签名指纹必须与当前采集器一致（Kimi优化方案 §3.2）。
     * 返回 null 表示通过，否则返回失败原因。
     */
    private fun verifyArchiveIdentity(ctx: Context, file: File, expectedCode: Int): String? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            android.content.pm.PackageManager.GET_SIGNATURES
        }
        val archiveInfo = try {
            ctx.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
        } catch (_: Throwable) {
            return "无法解析安装包"
        } ?: return "无法解析安装包"
        if (archiveInfo.packageName != ctx.packageName) return "安装包包名不匹配"
        @Suppress("DEPRECATION")
        val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode.toInt()
        } else {
            archiveInfo.versionCode
        }
        if (archiveCode != expectedCode) return "安装包版本不匹配"
        if (archiveCode <= currentVersionCode(ctx)) return "安装包不是更新版本"

        val archiveCerts = signingCertDigests(archiveInfo)
        val installedCerts = try {
            @Suppress("DEPRECATION")
            signingCertDigests(ctx.packageManager.getPackageInfo(ctx.packageName, flags))
        } catch (_: Throwable) {
            emptyList()
        }
        if (archiveCerts.isEmpty()) return "安装包缺少签名"
        if (installedCerts.isEmpty()) return "无法读取当前签名"
        if (archiveCerts != installedCerts) return "安装包签名与当前版本不一致"
        return null
    }

    private fun signingCertDigests(info: android.content.pm.PackageInfo): List<String> {
        val digests = mutableListOf<String>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners.orEmpty().forEach { sig ->
                    MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                        .joinToString("") { "%02x".format(it) }.let { digests += it }
                }
            } else {
                @Suppress("DEPRECATION")
                info.signatures?.forEach { sig ->
                    MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                        .joinToString("") { "%02x".format(it) }.let { digests += it }
                }
            }
        } catch (_: Throwable) {
            return emptyList()
        }
        return digests.sorted()
    }

    private fun uriOf(ctx: Context, file: File): Uri =
        FileProvider.getUriForFile(ctx.applicationContext, "${ctx.packageName}.fileprovider", file)

    /** 拉起系统安装界面。 */
    fun install(ctx: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            ctx.grantUriPermission(
                ctx.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        if (intent.resolveActivity(ctx.packageManager) == null) {
            Toast.makeText(ctx, "没有可用的安装器", Toast.LENGTH_SHORT).show()
            return
        }
        ctx.startActivity(intent)
    }
}

/** Commit a verified download only when replacement and rename both succeed. */
internal fun commitDownloadedApk(partFile: File, finalFile: File): Boolean {
    if (!partFile.isFile) return false
    val expectedLength = partFile.length()
    if (expectedLength <= 0L) return false
    if (finalFile.exists() && !finalFile.delete()) return false
    if (!partFile.renameTo(finalFile)) return false

    val committed = finalFile.isFile && finalFile.length() == expectedLength && !partFile.exists()
    if (!committed) runCatching { finalFile.delete() }
    return committed
}
