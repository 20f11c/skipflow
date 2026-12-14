package com.skipflow.app.data

/**
 * 数据层统一结果包装：把存储/网络操作折叠为「成功值或失败原因」，
 * 避免 UI 层到处 try/catch，也方便以后统一打日志或上报。
 */
sealed interface DataResult<out T> {
    data class Ok<T>(val value: T) : DataResult<T>
    data class Err(val reason: String, val cause: Throwable? = null) : DataResult<Nothing>

    fun getOrNull(): T? = (this as? Ok)?.value
}

/** 统一错误处理：任何异常都转成 [DataResult.Err]，不向 UI 抛。 */
inline fun <T> dataCall(block: () -> T): DataResult<T> =
    try {
        DataResult.Ok(block())
    } catch (t: Throwable) {
        DataResult.Err(t.message ?: t.javaClass.simpleName, t)
    }

/** 同 [dataCall]，但支持挂起块（网络拉取等）。 */
suspend fun <T> suspendDataCall(block: suspend () -> T): DataResult<T> =
    try {
        DataResult.Ok(block())
    } catch (t: Throwable) {
        DataResult.Err(t.message ?: t.javaClass.simpleName, t)
    }
