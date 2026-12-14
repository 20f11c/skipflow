package com.skipflow.app.data

import android.content.Context
import com.skipflow.app.DevLog

/**
 * 运行日志的数据边界（日志页/首页最近活动只通过这里读写）。
 *
 * 底层仍是 [DevLog] / SQLite `dev_log.db`，不改变任何存储格式；
 * 统一返回 [DataResult] / 领域模型，页面不直接接触数据库对象。
 */
object LogRepository {

    data class Entry(val at: Long, val level: Char, val tag: String, val message: String)

    /** 日志保留天数（与 LogDb 一致，供日志页展示）。 */
    val retentionDays: Int get() = com.skipflow.app.log.LogDb.MAX_AGE_DAYS

    fun isEnabled(ctx: Context): Boolean = DevLog.isEnabled(ctx)

    fun setEnabled(ctx: Context, enabled: Boolean) = DevLog.setEnabled(ctx, enabled)

    fun recent(ctx: Context, limit: Int, minLevel: Char?): List<Entry> = DevLog
        .query(limit = limit, minLevel = minLevel)
        .map { Entry(it.at, it.level, it.tag, it.message) }

    data class Page(
        val entries: List<Entry>,
        val total: Long,
        val bytes: Long,
    )

    fun page(
        ctx: Context,
        limit: Int,
        offset: Int = 0,
        minLevel: Char? = null,
        keyword: String? = null,
    ): Page = Page(
        entries = DevLog.query(limit = limit, offset = offset, minLevel = minLevel, keyword = keyword)
            .map { Entry(it.at, it.level, it.tag, it.message) },
        total = DevLog.rowCount(minLevel, keyword),
        bytes = DevLog.dbBytes(),
    )

    fun exportText(ctx: Context): String = DevLog.exportText(ctx)

    fun shareText(ctx: Context, text: String) = DevLog.shareText(ctx, text)

    fun clear() = DevLog.clear()
}
