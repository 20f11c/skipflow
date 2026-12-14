package com.skipflow.app.rules

/**
 * 编译好的一条规则：原始 spec + 预编译正则。
 *
 * 正则编译是匹配里最贵的一步，必须在编译阶段做一次复用，
 * 不能在每帧扫描里重新 `Regex(pattern)`。
 */
data class CompiledRule(
    val subId: String,
    val packageName: String,
    val spec: RuleSpec,
    val regexes: List<Regex>,
)
