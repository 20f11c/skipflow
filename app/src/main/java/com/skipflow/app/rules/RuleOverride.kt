package com.skipflow.app.rules

/**
 * 用户对一条规则的本地覆盖。
 *
 * 只允许改文案/正则这些判据，动作类型仍由规则源决定 —— 避免改坏成危险动作。
 */
data class RuleOverride(
    val any: List<String> = emptyList(),
    val regex: List<String> = emptyList(),
    val note: String = "",
)
