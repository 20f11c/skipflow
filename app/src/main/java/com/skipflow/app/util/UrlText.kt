package com.skipflow.app.util

/** 订阅地址的展示名：取主机名，解析失败就原样返回。 */
fun hostNameOf(url: String): String = try {
    java.net.URI(url).host ?: url
} catch (_: Throwable) {
    url
}
