package com.skipflow.capture

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * JSONL 落盘工具：一行一条 JSON、一天一个文件、只追加。
 *
 * 为什么抽出来单独一份：节点树、人工标注、失败诊断三类数据都是这个用法，
 * 三个地方各写一遍 MediaStore，结果三处踩的是同一个坑。
 *
 * **踩过的坑（1.3.0 实测）**：先按 `DISPLAY_NAME = 'nodes-2026-12-11.jsonl'`
 * 查已有文件再追加。但 MediaStore 会照 MIME 类型给文件补后缀
 * （`application/json` → `.json`），实际存成 `nodes-2026-12-11.jsonl.json`，
 * 于是永远查不到 → 每次写入都新建一个 `nodes-2026-12-11.jsonl (N).json`。
 * 一天下来 30 多个碎文件，而且没有一个能被下次查到。
 *
 * 现在的对策：
 * 1. 写入用 `application/octet-stream`，避免按 MIME 补 `.json`
 * 2. 按「去扩展名的前缀」匹配，兼容 MediaStore 生成的 `name (1).jsonl`；
 *    原来的 `name.jsonl%` 匹配不到带 ` (N)` 的文件，于是每次都新建副本，
 *    到 32 个时 MediaStore 直接抛 `Failed to build unique file`
 * 3. 成功创建的 content URI 按逻辑文件名记到 SharedPreferences，后续直接复用
 * 4. 读取/统计按前缀读取全部副本，按 `_ID` 顺序合并
 * 5. 追加流按文件名缓存，同一个文件不反复查询、反复开关
 */
object Jsonl {

    // 不能用 const：Environment.DIRECTORY_DOWNLOADS 是 Java 常量，Kotlin 不认
    private val REL = "${Environment.DIRECTORY_DOWNLOADS}/DSH-Go/capture"
    private const val URI_PREFS = "jsonl_uris"

    /** 文件名 → 已打开的追加流。 */
    private val streams = HashMap<String, OutputStream>()

    /** 最近一次写入错误，界面上可以据此提示（读不到就是采集失败的原因）。 */
    @Volatile
    var lastError: String? = null
        private set

    private fun uriPrefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(URI_PREFS, Context.MODE_PRIVATE)

    private fun savedUri(ctx: Context, name: String): Uri? =
        uriPrefs(ctx).getString(name, null)?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }

    private fun saveUri(ctx: Context, name: String, uri: Uri) {
        uriPrefs(ctx).edit().putString(name, uri.toString()).apply()
    }

    private fun clearSavedUri(ctx: Context, name: String) {
        uriPrefs(ctx).edit().remove(name).apply()
    }

    /** 逻辑文件名去掉扩展名；MediaStore 去重会在扩展名前插入 ` (N)`。 */
    private fun stemOf(name: String): String = name.substringBeforeLast('.', name)

    /** 同时匹配 `xxx.jsonl` 与 `xxx (1).jsonl` / `xxx (2).jsonl`。 */
    private fun namePattern(name: String): String = stemOf(name) + "%"

    /**
     * 追加一行。
     *
     * 失败时退回到应用私有目录，保证数据不丢 —— 私有目录读不方便，
     * 但有总比没有强，而且 [lastError] 会记下原因。
     *
     * **加锁**：采集（worker 线程）和标注（主线程 / UI 线程）会同时写不同文件，
     * `streams` 是普通 HashMap，不加锁可能写坏流或丢数据。
     */
    @Synchronized
    fun append(ctx: Context, name: String, line: String): Boolean {
        // 每条记录必须以换行结束，避免半写入的行和下一条记录粘在一起。
        val payload = if (line.endsWith("\n")) line else "$line\n"
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val cached = streams[name]
        if (cached != null) {
            if (runCatching { cached.write(bytes); cached.flush() }.isSuccess) return true
            runCatching { cached.close() }
            streams.remove(name)
        }
        runCatching {
            val out = openAppend(ctx, name)
            streams[name] = out
            out.write(bytes)
            out.flush()
            lastError = null
        }.onSuccess {
            return true
        }.onFailure { e ->
            streams.remove(name)?.let { runCatching { it.close() } }
            // 只记 message 会丢掉关键线索：IOException 和 SecurityException
            // 的 message 可能都是 "Permission denied"，但成因完全不同。
            // 这里带上异常类型，必要时附上最内层 cause。
            val cause = generateSequence(e) { it.cause }.last()
            lastError = "${e.javaClass.simpleName}: ${e.message}" +
                if (cause !== e) " / ${cause.javaClass.simpleName}: ${cause.message}" else ""
        }
        // 公共目录写入失败时退回应用私有目录，尽量保证数据不丢；
        // 但返回值仍是 false，让标注流程明确报告失败、不推进 Scene 序号。
        runCatching { appendPrivate(ctx, name, bytes) }
        return false
    }

    /**
     * 流式读当天某类数据：逐行回调，不把整份文件（快照文件可能数百 MB）读进内存。
     * 回调异常会终止扫描；读取失败原因写入 [lastError]。
     */
    fun forEachLine(ctx: Context, name: String, onLine: (String) -> Unit) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = ctx.contentResolver
                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID),
                    "${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                    arrayOf(namePattern(name), "$REL/"),
                    "${MediaStore.Downloads._ID} ASC",
                )?.use { c ->
                    while (c.moveToNext()) {
                        val uri = Uri.withAppendedPath(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0).toString(),
                        )
                        resolver.openInputStream(uri)?.bufferedReader()?.use { r ->
                            while (true) {
                                val line = r.readLine() ?: break
                                if (line.isNotBlank()) onLine(line)
                            }
                        }
                    }
                }
            } else {
                publicDir().listFiles()?.filter { it.name.startsWith(name) }?.sortedBy { it.name }
                    ?.forEach { f ->
                        f.bufferedReader().use { r ->
                            while (true) {
                                val line = r.readLine() ?: break
                                if (line.isNotBlank()) onLine(line)
                            }
                        }
                    }
            }
        }.onFailure {
            val cause = generateSequence(it) { c -> c.cause }.last()
            lastError = "${it.javaClass.simpleName}: ${it.message}" +
                if (cause !== it) " / ${cause.javaClass.simpleName}: ${cause.message}" else ""
        }
    }

    /** 读当天某类数据：把所有同名/改名文件按创建顺序拼起来。 */
    fun readAll(ctx: Context, name: String): String {
        val sb = StringBuilder()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = ctx.contentResolver
                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID),
                    "${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                    arrayOf(namePattern(name), "$REL/"),
                    "${MediaStore.Downloads._ID} ASC",
                )?.use { c ->
                    while (c.moveToNext()) {
                        val uri = Uri.withAppendedPath(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0).toString(),
                        )
                        resolver.openInputStream(uri)?.bufferedReader()?.use { sb.append(it.readText()) }
                    }
                }
            } else {
                publicDir().listFiles()?.filter { it.name.startsWith(name) }?.sortedBy { it.name }
                    ?.forEach { sb.append(it.readText()) }
            }
        }.onFailure {
            val cause = generateSequence(it) { c -> c.cause }.last()
            lastError = "${it.javaClass.simpleName}: ${it.message}" +
                if (cause !== it) " / ${cause.javaClass.simpleName}: ${cause.message}" else ""
        }
        return sb.toString()
    }

    /** 一天的行数（流式统计，不把整份内容读进内存）。 */
    fun countLines(ctx: Context, name: String): Int = runCatching {
        var n = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = ctx.contentResolver
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf(namePattern(name), "$REL/"),
                "${MediaStore.Downloads._ID} ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val uri = Uri.withAppendedPath(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0).toString(),
                    )
                    resolver.openInputStream(uri)?.bufferedReader()?.use { r ->
                        while (r.readLine() != null) n++
                    }
                }
            }
        } else {
            publicDir().listFiles()?.filter { it.name.startsWith(name) }?.forEach { f ->
                f.bufferedReader().use { r -> while (r.readLine() != null) n++ }
            }
        }
        n
    }.getOrDefault(0)

    /** 一天的字节数（按所有改名文件累加）。 */
    fun sizeOf(ctx: Context, name: String): Long = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ctx.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads.SIZE),
                "${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf(namePattern(name), "$REL/"),
                null,
            )?.use { c ->
                var total = 0L
                while (c.moveToNext()) total += c.getLong(0)
                total
            } ?: 0L
        } else {
            publicDir().listFiles()?.filter { it.name.startsWith(name) }?.sumOf { it.length() } ?: 0L
        }
    }.getOrDefault(0L)

    /** 删当天某类数据（含历史上被改名出来的碎文件）。 */
    fun deleteAll(ctx: Context, name: String) {
        closeStream(name)
        clearSavedUri(ctx, name)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ctx.contentResolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                    arrayOf(namePattern(name), "$REL/"),
                )
            } else {
                publicDir().listFiles()?.filter { it.name.startsWith(name) }?.forEach { it.delete() }
            }
        }
    }

    fun closeAll() {
        streams.values.forEach { runCatching { it.close() } }
        streams.clear()
    }

    /**
     * 用一份完整内容替换文件。
     *
     * 仅用于 Scene / ContentSession 这类“逻辑上一条最终实体”的小文件：
     * 每次状态变化都写回最新实体，避免把 snapshotCount 的中间值当成多条 Scene。
     * Snapshot 与 Label 仍走只追加的 [append]。
     */
    @Synchronized
    fun replace(ctx: Context, name: String, content: String): Boolean {
        closeStream(name)
        val bytes = content.toByteArray(Charsets.UTF_8)
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = ctx.contentResolver
                var out: OutputStream? = savedUri(ctx, name)?.let { uri ->
                    runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
                }
                if (out == null) {
                    clearSavedUri(ctx, name)
                    val uri = findUri(ctx, name) ?: insert(ctx, name)
                    saveUri(ctx, name, uri)
                    out = resolver.openOutputStream(uri, "wt")
                        ?: throw IllegalStateException("openOutputStream 返回空")
                }
                out.use { it.write(bytes); it.flush() }
            } else {
                val f = File(publicDir(), name)
                f.parentFile?.mkdirs()
                FileOutputStream(f, false).use { it.write(bytes) }
            }
            lastError = null
            true
        }.onFailure { e ->
            val cause = generateSequence(e) { it.cause }.last()
            lastError = "${e.javaClass.simpleName}: ${e.message}" +
                if (cause !== e) " / ${cause.javaClass.simpleName}: ${cause.message}" else ""
        }.getOrDefault(false)
    }

    // ------------------------------------------------------------ 内部

    private fun openAppend(ctx: Context, name: String): OutputStream {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = ctx.contentResolver
            savedUri(ctx, name)?.let { uri ->
                val out = runCatching { resolver.openOutputStream(uri, "wa") }.getOrNull()
                if (out != null) return out
                clearSavedUri(ctx, name)
            }
            val uri = findUri(ctx, name) ?: insert(ctx, name)
            saveUri(ctx, name, uri)
            return resolver.openOutputStream(uri, "wa")
                ?: throw IllegalStateException("openOutputStream 返回空")
        }
        val f = File(publicDir(), name)
        f.parentFile?.mkdirs()
        return FileOutputStream(f, true)
    }

    /**
     * 按去扩展名前缀找，返回 _ID 最大的那个（最新副本）。
     *
     * 不能再用 `name.jsonl%`：MediaStore 去重生成的是 `name (1).jsonl`，
     * 带扩展名的前缀匹配不到它。这里用 `stem%`，同时覆盖原始名和全部 ` (N)` 副本。
     */
    private fun findUri(ctx: Context, name: String): Uri? {
        val resolver = ctx.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        resolver.query(
            collection,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(namePattern(name), "$REL/"),
            "${MediaStore.Downloads._ID} DESC",
        )?.use { if (it.moveToFirst()) return Uri.withAppendedPath(collection, it.getLong(0).toString()) }
        return null
    }

    private fun insert(ctx: Context, name: String): Uri {
        runCatching { insertWithName(ctx, name) }.getOrNull()?.let { return it }
        // MediaStore 对同名文件去重到上限后会抛 "Failed to build unique file"；
        // 改用带毫秒时间戳的文件名，读取时仍能用 stem% 前缀匹配到。
        val fallback = "${stemOf(name)}-${System.currentTimeMillis()}.jsonl"
        return insertWithName(ctx, fallback)
    }

    private fun insertWithName(ctx: Context, displayName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            // octet-stream 没有对应扩展名，MediaStore 才不会把 .jsonl 改成 .json
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, "$REL/")
        }
        // IS_PENDING 默认 0，不用显式写：ContentValues.put 的 Byte/Short/Integer
        // 重载在 Kotlin 里会解析歧义，写 0 编译不过。
        return ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore 拒绝创建 $displayName")
    }

    private fun publicDir(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "DSH-Go/capture",
    )

    private fun appendPrivate(ctx: Context, name: String, bytes: ByteArray) {
        val base = ctx.getExternalFilesDir(null)
            ?: throw IllegalStateException("外部私有目录不可用")
        val dir = File(base, "capture").apply { mkdirs() }
        FileOutputStream(File(dir, name), true).use { it.write(bytes) }
    }

    private fun closeStream(name: String) {
        streams.remove(name)?.let { runCatching { it.close() } }
    }
}
