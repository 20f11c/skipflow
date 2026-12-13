package com.skipflow.app.rules

/**
 * 版本号比较。
 *
 * 抽成独立对象是为了能写单元测试 —— 这块逻辑历史上出过两次真实故障：
 * 1. 调试版版本号带 `-debug` 后缀，`"20-debug".toIntOrNull()` 失败被丢弃，
 *    版本数组从 [1,0,20] 退化成 [1,0]，导致规则包被误判「版本不满足」而整包丢弃；
 * 2. 只比版本名不比 versionCode 时，`1.0.10` 与 `1.0.9` 的字符串比较结果不合预期。
 *
 * 现在有测试兜底，改动这里必须先跑 `./gradlew test`。
 */
object Version {

    /**
     * 按点分数字段比较。
     *
     * @return 负数表示 a < b，0 相等，正数 a > b。
     *
     * 非数字段（如 `-debug`、`beta`）会被丢弃：调试版的 VERSION_NAME 形如
     * `1.0.20-debug`，整段丢弃会让 `20-debug` 这个关键字段消失，
     * 所以调用方应先 [stripSuffix] 或由本函数按 `.` 切分后再逐段解析。
     */
    fun compare(a: String, b: String): Int {
        val va = a.split('.').mapNotNull { it.toIntOrNull() }
        val vb = b.split('.').mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(va.size, vb.size)) {
            val x = va.getOrElse(i) { 0 }
            val y = vb.getOrElse(i) { 0 }
            if (x != y) return x - y
        }
        return 0
    }

    /** 去掉 `-` 之后的修饰段：`1.0.20-debug` → `1.0.20`。 */
    fun stripSuffix(name: String): String = name.substringBefore('-')

    /**
     * 当前版本是否 >= 要求版本；要求为空视为满足。
     *
     * 注意必须先 [stripSuffix]：否则 `1.0.20-debug` 会被算成 `[1,0]`，
     * 跟 `1.0.7` 比时第三位 0 < 7 会误判为不满足。
     */
    fun atLeast(current: String, required: String?): Boolean {
        if (required.isNullOrBlank()) return true
        val cur = stripSuffix(current).split('.').mapNotNull { it.toIntOrNull() }
        val need = required.split('.').mapNotNull { it.toIntOrNull() }
        for (i in need.indices) {
            val a = cur.getOrElse(i) { 0 }
            val b = need[i]
            if (a != b) return a > b
        }
        return true
    }
}
