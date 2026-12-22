package com.skipflow.app.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile

/**
 * 更新器：检查 GitHub Release → **应用内下载**（带进度）→ 拉起系统安装器。
 *
 * 边界说清楚：Android 不允许普通 App 静默安装，最后一下"确认安装"必须用户点，
 * 所以这里做到的是「提示 + 应用内下载 + 下载完成自动拉起安装界面」，不是无人值守更新。
 *
 * 为什么从系统 DownloadManager 换成应用内下载：
 * - DownloadManager 的进度在应用里读不到，用户点了「下载」之后只能干等通知栏；
 * - scoped storage 下 setDestinationUri 常被忽略，曾导致「下载完还是旧版本」的静默失败；
 * - 应用内下载能实时回传进度，完成后直接校验文件并拉起安装，链路全在掌控内。
 *
 * 正式版（com.skipflow.app）检查 latest release；
 * 调试版（com.skipflow.app.debug）检查 debug prerelease。
 */
object Updater {

    private const val OWNER = "20f11c"
    private const val REPO = "skipflow"
    private const val LATEST_PAGE = "https://github.com/$OWNER/$REPO/releases/latest"
    private const val DEBUG_PAGE = "https://github.com/$OWNER/$REPO/releases/tag/debug"
    private const val LATEST_APK = "https://github.com/$OWNER/$REPO/releases/latest/download/app-release.apk"
    private const val DEBUG_APK = "https://github.com/$OWNER/$REPO/releases/download/debug/app-debug.apk"
    private const val PREFS = "sd_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    /** Release 页面/正文远小于 1MB；限长读取防止异常响应吃内存（Kimi优化方案 B5）。 */
    private const val MAX_CHECK_RESPONSE_BYTES = 1024 * 1024

    /**
     * 两次**自动**检查之间的最短间隔。
     *
     * 设计要点：启动时每次都要检查（用户期望打开就知道有没有新版），
     * 但不能真的每次都打 API —— 切后台再切回来、旋转屏幕都会触发
     * LaunchedEffect，一小时内几十次请求会被 GitHub 限流。
     * 10 分钟足够盖住这些抖动，又不影响正常使用节奏。
     * 手动点「检查更新」不受这个限制。
     */
    private const val AUTO_CHECK_INTERVAL_MS = 10L * 60 * 1000

    /** 下载结果，交给 UI 决定怎么展示。 */
    sealed class DownloadResult {
        data class Progress(val downloaded: Long, val total: Long) : DownloadResult()
        data class Done(val uri: Uri) : DownloadResult()
        data class Failed(val reason: String) : DownloadResult()
        data object Cancelled : DownloadResult()
    }

    data class Release(
        val tag: String,
        val versionName: String,
        val versionCode: Int,
        val apkUrl: String,
        val notes: String,
    )

    /**
     * 检查结果。
     *
     * 原来 `check()` 只返回 `Release?`，null 同时表示「已是最新」和「网络失败」，
     * 调用方无法区分 —— 手动检查时就没法给用户正确反馈
     * （说「已是最新」其实可能是断网了）。这里把三种情况显式分开。
     */
    sealed class CheckResult {
        /** 有新版本。 */
        data class Update(val release: Release) : CheckResult()
        /** 已是最新（成功请求，但没有更高版本）。 */
        data object Latest : CheckResult()
        /** 检查失败（网络、解析、GitHub 限流等）。 */
        data class Failed(val reason: String) : CheckResult()
    }

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isDebug(ctx: Context): Boolean = ctx.packageName.endsWith(".debug")

    /**
     * 启动时是否该自动检查。
     *
     * 每次打开 App 都检查（这是用户期望），只有 10 分钟内的重复启动会被挡住，
     * 用来吸收「切后台再回来」「旋转屏幕」这类不产生新信息的重复触发。
     * 手动检查走 [check] 直接调用，不经过这里。
     */
    fun shouldAutoCheck(ctx: Context): Boolean {
        val last = prefs(ctx).getLong(KEY_LAST_CHECK, 0L)
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS
    }

    /**
     * 检查更新。**手动与自动都走这里**，区别只在调用方是否先过 [shouldAutoCheck]。
     *
     * 无论成功失败都会记录检查时间（自动检查那条），
     * 避免没有新版本时每次启动都重新打 API。
     */
    suspend fun check(ctx: Context): CheckResult = withContext(Dispatchers.IO) {
        val isDebug = isDebug(ctx)
        val page = if (isDebug) DEBUG_PAGE else LATEST_PAGE
        val apkUrl = if (isDebug) DEBUG_APK else LATEST_APK
        var conn: HttpURLConnection? = null
        try {
            // 直接读 release 网页而不是 api.github.com：匿名调用 API 每小时只有 60 次，
            // 很容易 403 rate limit；网页/固定下载地址不受这个限制。
            conn = URL(page).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 skipflow-updater")
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext CheckResult.Failed(
                    when (code) {
                        403 -> "请求过于频繁，请稍后再试"
                        404 -> "发布页不存在"
                        else -> "服务器返回 $code"
                    },
                )
            }
            val html = readLimited(conn.inputStream)
            val incoming = parseBodyVersion(html)
                ?: Regex("releases/tag/([^\"'?#]+)").find(html)
                    ?.groupValues?.get(1)?.let(::parseVersion)
                ?: return@withContext CheckResult.Failed("返回内容缺少版本标记")
            if (incoming.first <= 0) {
                return@withContext CheckResult.Failed("无法确定远端版本号")
            }
            prefs(ctx).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
            if (incoming.first <= currentVersionCode(ctx)) return@withContext CheckResult.Latest
            CheckResult.Update(Release(
                tag = if (isDebug) "debug" else incoming.second,
                versionName = incoming.second,
                versionCode = incoming.first,
                apkUrl = apkUrl,
                notes = "",
            ))
        } catch (e: Exception) {
            val msg = when {
                e is java.net.UnknownHostException -> "网络不可用"
                e is java.net.SocketTimeoutException -> "连接超时"
                e.message?.contains("403") == true -> "请求过于频繁，请稍后再试"
                e.message?.contains("404") == true -> "发布页不存在"
                else -> e.message ?: e.javaClass.simpleName
            }
            CheckResult.Failed(msg)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /** 当前安装包的 versionCode。只用来比新旧，不关心版本名。 */
    private fun currentVersionCode(ctx: Context): Int = try {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            p.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            p.versionCode
        }
    } catch (_: Exception) {
        0
    }

    /**
     * 限长读取检查响应：最多 [MAX_CHECK_RESPONSE_BYTES]，超出立即失败，避免异常响应吃满内存。
     * 用 UTF-8 解码，截断也不会产生半个字符导致崩溃。
     */
    private fun readLimited(input: java.io.InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        input.use {
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_CHECK_RESPONSE_BYTES) {
                    throw IOException("检查响应超过 ${MAX_CHECK_RESPONSE_BYTES / 1024}KB")
                }
                out.write(buf, 0, n)
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /**
     * 从 release body 解析 CI 写入的版本标记：
     * `skipflow-version: 1.0.8` / `skipflow-code: 9`。
     * 调试包的 tag 固定是 "debug"，只能靠这两行判断版本。
     */
    private fun parseBodyVersion(body: String): Pair<Int, String>? {
        val name = Regex("skipflow-version:\\s*([\\w.]+)").find(body)?.groupValues?.get(1)
        val code = Regex("skipflow-code:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull()
        if (name == null || code == null) return null
        return Pair(code, name)
    }

    /** 从 tag 解析：v1.0.2+3 → (3, 1.0.2)；1.0.2 → (0, 1.0.2)。 */
    private fun parseVersion(tag: String): Pair<Int, String> {
        val t = tag.trim().trimStart('v')
        val plus = t.indexOf('+')
        val name = if (plus >= 0) t.substring(0, plus) else t
        val code = if (plus >= 0) t.substring(plus + 1).toIntOrNull() ?: 0 else 0
        return Pair(code, name)
    }

    // ------------------------------------------------------------ 应用内下载

    /** 下载世代号：取消或发起新下载时递增，避免旧任务取消态与新任务互串。 */
    private val downloadGeneration = DownloadGeneration()

    fun cancelDownload() {
        downloadGeneration.cancel()
    }

    /**
     * 应用内下载更新包，进度通过 [onResult] 在主线程实时回传。
     *
     * 下载和校验在 IO 线程执行：HTTP 流直接写进应用私有目录 `files/updates/`，
     * 先写临时文件（`.part`），校验通过才改名为正式 apk —— 避免半截包被当成更新。
     * 完成后切回主线程回传 [DownloadResult.Done]，调用方据此安全更新 UI 或拉起安装界面。
     */
    suspend fun download(
        ctx: Context,
        release: Release,
        onResult: (DownloadResult) -> Unit,
    ) {
        val myGeneration = downloadGeneration.reserve()
        suspend fun emit(result: DownloadResult) {
            withContext(Dispatchers.Main.immediate) { onResult(result) }
        }
        fun isCancelled(): Boolean = downloadGeneration.isCancelled(myGeneration)

        withContext(Dispatchers.IO) {
            if (isCancelled()) {
                emit(DownloadResult.Cancelled)
                return@withContext
            }

            val dir = File(ctx.applicationContext.filesDir, "updates").apply { mkdirs() }
            val finalFile = File(dir, "skipflow-${release.versionCode}.apk")
            val partFile = partFileFor(dir, release.versionCode, myGeneration)
            // 每个下载世代独立 .part，避免旧任务取消清理误删新任务正在写入的临时包。
            runCatching { if (partFile.exists()) partFile.delete() }

            var conn: HttpURLConnection? = null
            try {
                conn = URL(release.apkUrl).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", "skipflow-updater")
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.instanceFollowRedirects = true
                val code = conn.responseCode
                if (isCancelled()) {
                    runCatching { partFile.delete() }
                    emit(DownloadResult.Cancelled)
                    return@withContext
                }
                if (code !in 200..299) {
                    emit(DownloadResult.Failed("服务器返回 $code"))
                    return@withContext
                }
                val total = conn.contentLengthLong // -1 表示服务器没给长度
                var downloaded = 0L
                // 进度回调节流：16KB 一块会产生上千次回调，触发同样多次的 UI 重组。
                // 只在百分比前进至少 1%（或无总长时每 512KB）才回传一次。
                var lastReportPct = -1
                var lastReportBytes = 0L
                FileOutputStream(partFile).use { out ->
                    conn.inputStream.use { input ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (isCancelled()) {
                                runCatching { partFile.delete() }
                                emit(DownloadResult.Cancelled)
                                return@withContext
                            }
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            downloaded += n
                            val pct = if (total > 0) (downloaded * 100 / total).toInt() else -1
                            val shouldReport = if (pct >= 0) {
                                pct != lastReportPct
                            } else {
                                downloaded - lastReportBytes >= 512 * 1024
                            }
                            if (shouldReport) {
                                lastReportPct = pct
                                lastReportBytes = downloaded
                                emit(DownloadResult.Progress(downloaded, total))
                            }
                        }
                        out.flush()
                    }
                }
                if (isCancelled()) {
                    runCatching { partFile.delete() }
                    emit(DownloadResult.Cancelled)
                    return@withContext
                }
                // 收尾补一次 100%，避免最后一个百分点因节流没报到
                emit(DownloadResult.Progress(downloaded, total))

                // 校验：不只是 ZIP 结构，还要证明"是这个产品、这个版本、这个签名"（Kimi优化方案 §3.2）。
                if (!partFile.exists() || partFile.length() < 100_000L) {
                    runCatching { partFile.delete() }
                    emit(DownloadResult.Failed("文件不完整"))
                    return@withContext
                }
                val valid = runCatching {
                    ZipFile(partFile).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
                }.getOrDefault(false)
                if (!valid) {
                    runCatching { partFile.delete() }
                    emit(DownloadResult.Failed("安装包校验失败"))
                    return@withContext
                }
                val identityError = verifyArchiveIdentity(ctx, partFile, release.versionCode)
                if (identityError != null) {
                    runCatching { partFile.delete() }
                    emit(DownloadResult.Failed(identityError))
                    return@withContext
                }
                if (isCancelled()) {
                    runCatching { partFile.delete() }
                    emit(DownloadResult.Cancelled)
                    return@withContext
                }

                if (!commitDownloadedApk(partFile, finalFile)) {
                    runCatching { partFile.delete() }
                    emit(DownloadResult.Failed("保存失败"))
                    return@withContext
                }
                emit(DownloadResult.Done(apkUri(ctx, finalFile)))
            } catch (e: Exception) {
                runCatching { partFile.delete() }
                if (isCancelled()) emit(DownloadResult.Cancelled)
                else emit(DownloadResult.Failed(e.message ?: "下载失败"))
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }

    /**
     * 校验下载包的产品身份：包名、versionCode、签名证书指纹必须与当前已安装应用一致。
     * 返回 null 表示通过，否则返回失败原因（Kimi优化方案 §3.2）。
     *
     * ZIP 结构可读只证明"是个 apk"，证明不了"是我们的 apk"。签名指纹比对把信任
     * 从"网络/CDN"降到"本机已装证书"，防止链路被劫持后装入任意包。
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

        // 包名必须是当前产品（正式版 com.skipflow.app / 调试版 com.skipflow.app.debug）
        if (archiveInfo.packageName != ctx.packageName) {
            return "安装包包名不匹配"
        }
        // 归档 versionCode 必须等于清单声明的目标版本，且高于当前安装版本
        @Suppress("DEPRECATION")
        val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode.toInt()
        } else {
            archiveInfo.versionCode
        }
        if (archiveCode != expectedCode) return "安装包版本不匹配"
        if (archiveCode <= currentVersionCode(ctx)) return "安装包不是更新版本"

        // 签名证书指纹必须与当前安装版本一致（升级路径兼容）
        val archiveCerts = signingCertDigests(archiveInfo)
        val installedCerts = try {
            @Suppress("DEPRECATION")
            val installed = ctx.packageManager.getPackageInfo(ctx.packageName, flags)
            signingCertDigests(installed)
        } catch (_: Throwable) {
            emptyList()
        }
        if (archiveCerts.isEmpty()) return "安装包缺少签名"
        if (installedCerts.isEmpty()) return "无法读取当前签名"
        if (archiveCerts != installedCerts) return "安装包签名与当前版本不一致"
        return null
    }

    /** 取签名证书 SHA-256 指纹列表；兼容 API 28 前后两种签名信息结构。 */
    private fun signingCertDigests(info: android.content.pm.PackageInfo): List<String> {
        val digests = mutableListOf<String>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val infoList = info.signingInfo?.apkContentsSigners.orEmpty()
                infoList.forEach { sig ->
                    MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                        .joinToString("") { "%02x".format(it) }
                        .let { digests += it }
                }
            } else {
                @Suppress("DEPRECATION")
                info.signatures?.forEach { sig ->
                    MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                        .joinToString("") { "%02x".format(it) }
                        .let { digests += it }
                }
            }
        } catch (_: Throwable) {
            return emptyList()
        }
        return digests.sorted()
    }

    /** 把私有目录里的 APK 转成 content:// URI，供系统安装器读取。 */
    private fun apkUri(ctx: Context, file: File): Uri =
        FileProvider.getUriForFile(ctx.applicationContext, "${ctx.packageName}.fileprovider", file)

    /** 拉起系统安装界面（最后一步仍需用户点"安装"）。 */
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

/** Per-download generation token shared by [Updater] and unit tests. */
internal class DownloadGeneration {
    private val current = AtomicLong(0L)

    fun reserve(): Long = current.incrementAndGet()

    fun cancel(): Long = current.incrementAndGet()

    fun isCancelled(token: Long): Boolean = current.get() != token
}

/** Unique temp file per (versionCode, generation) so cancelled tasks never delete a newer download's part file. */
internal fun partFileFor(dir: File, versionCode: Int, token: Long): File =
    File(dir, "skipflow-$versionCode-$token.apk.part")

/** Decide whether a download callback for [eventSession] may update the UI banner. */
internal fun resolveDownloadBannerState(
    current: Updater.DownloadResult?,
    event: Updater.DownloadResult,
    eventSession: Int,
    activeSession: Int,
): Updater.DownloadResult? {
    if (eventSession != activeSession) return current
    return when (event) {
        is Updater.DownloadResult.Cancelled,
        is Updater.DownloadResult.Done -> null
        is Updater.DownloadResult.Progress,
        is Updater.DownloadResult.Failed -> event
    }
}
