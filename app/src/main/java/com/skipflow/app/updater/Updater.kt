package com.skipflow.app.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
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
    private const val API_LATEST = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    private const val API_DEBUG = "https://api.github.com/repos/$OWNER/$REPO/releases/tags/debug"
    private const val PREFS = "sd_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"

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
        val api = if (isDebug) API_DEBUG else API_LATEST
        try {
            val conn = URL(api).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "skipflow-updater")
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(body)
            val tag = root.optString("tag_name", "")
            if (tag.isBlank()) return@withContext CheckResult.Failed("返回内容缺少 tag_name")

            // 从 APK 资源名找 download_url：正式 app-release.apk / 调试 app-debug.apk
            val assets = root.optJSONArray("assets")
            var apkUrl = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (name == "app-release.apk" || name == "app-debug.apk") {
                        apkUrl = a.optString("browser_download_url", "")
                        break
                    }
                }
            }
            if (apkUrl.isBlank()) return@withContext CheckResult.Failed("这个 release 里没有安装包")

            val currentCode = currentVersionCode(ctx)
            val releaseNotes = root.optString("body", "")
            // 优先读 release body 里的版本标记（调试包的 tag 固定是 "debug"，不能当版本用）；
            // 正式版的 tag 形如 v1.0.8+9，可以直接解析。
            val incoming = parseBodyVersion(releaseNotes) ?: parseVersion(tag)
            // versionCode 解析失败会得到 0，而那意味着「比任何已装版本都旧」，
            // 结果就是永远报「已是最新」—— 静默失效。宁可明确报错。
            if (incoming.first <= 0) {
                return@withContext CheckResult.Failed(
                    "无法确定远端版本号（tag=$tag）",
                )
            }
            // 只比 versionCode：它是整数，没有解析歧义。
            // 版本名不可靠 —— 调试版带 -debug 后缀（versionNameSuffix），
            // 按 '.' 切分时 "11-debug" 解析失败被丢弃，会让 1.0.11-debug 退化并误报。
            // 无论有没有新版本都要记这次检查时间。
            // 原来只在「有新版本」时才记，导致没新版本时 timestamp 永远是旧值：
            // 要么每次都重复请求 API，要么（配合 24h 冷却）让人以为不检查了。
            prefs(ctx).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()

            if (incoming.first <= currentCode) return@withContext CheckResult.Latest
            CheckResult.Update(Release(
                tag = tag,
                versionName = incoming.second,
                versionCode = incoming.first,
                apkUrl = apkUrl,
                notes = releaseNotes
                    .lines()
                    .filterNot { it.startsWith("skipflow-version") || it.startsWith("skipflow-code") }
                    .joinToString("\n")
                    .trim()
                    .take(300),
            ))
        } catch (e: Exception) {
            // 区分失败原因：断网、超时、GitHub 限流，手动检查时能告诉用户到底怎么了
            val msg = when {
                e is java.net.UnknownHostException -> "网络不可用"
                e is java.net.SocketTimeoutException -> "连接超时"
                e.message?.contains("403") == true -> "请求过于频繁，请稍后再试"
                e.message?.contains("404") == true -> "发布页不存在"
                else -> e.message ?: e.javaClass.simpleName
            }
            CheckResult.Failed(msg)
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

    /** 取消标志：UI 点取消时置 true，下载循环每读一块检查一次。 */
    @Volatile
    private var cancelled = false

    fun cancelDownload() {
        cancelled = true
    }

    /**
     * 应用内下载更新包，进度通过 [onResult] 实时回传。
     *
     * 全程在 IO 线程：HTTP 流直接写进应用私有目录 `files/updates/`，
     * 完成报销一份临时文件（`.part`），校验通过才改名为正式 apk —— 避免半截包被当成更新。
     * 下载完成后回传 [DownloadResult.Done]，调用方据此拉起安装界面。
     */
    suspend fun download(
        ctx: Context,
        release: Release,
        onResult: (DownloadResult) -> Unit,
    ) = withContext(Dispatchers.IO) {
        cancelled = false
        val dir = File(ctx.applicationContext.filesDir, "updates").apply { mkdirs() }
        val finalFile = File(dir, "skipflow-${release.versionCode}.apk")
        val partFile = File(dir, "skipflow-${release.versionCode}.apk.part")
        // 老文件先清掉，避免残留的半截包干扰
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
            if (code !in 200..299) {
                onResult(DownloadResult.Failed("服务器返回 $code"))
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
                        if (cancelled) {
                            onResult(DownloadResult.Failed("已取消"))
                            runCatching { partFile.delete() }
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
                            onResult(DownloadResult.Progress(downloaded, total))
                        }
                    }
                    out.flush()
                }
            }
            // 收尾补一次 100%，避免最后一个百分点因节流没报到
            onResult(DownloadResult.Progress(downloaded, total))

            // 校验：文件大小 + ZIP 结构，任何一个不过就当下载失败
            if (!partFile.exists() || partFile.length() < 100_000L) {
                onResult(DownloadResult.Failed("文件不完整"))
                runCatching { partFile.delete() }
                return@withContext
            }
            val valid = runCatching {
                ZipFile(partFile).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
            }.getOrDefault(false)
            if (!valid) {
                onResult(DownloadResult.Failed("安装包校验失败"))
                runCatching { partFile.delete() }
                return@withContext
            }

            runCatching {
                if (finalFile.exists()) finalFile.delete()
                partFile.renameTo(finalFile)
            }
            if (!finalFile.exists()) {
                onResult(DownloadResult.Failed("保存失败"))
                return@withContext
            }
            onResult(DownloadResult.Done(apkUri(ctx, finalFile)))
        } catch (e: Exception) {
            onResult(DownloadResult.Failed(e.message ?: "下载失败"))
            runCatching { partFile.delete() }
        } finally {
            runCatching { conn?.disconnect() }
        }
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
