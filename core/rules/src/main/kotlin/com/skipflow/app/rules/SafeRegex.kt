package com.skipflow.app.rules

/** Conservative limits for regexes evaluated on accessibility page text. */
object SafeRegex {
    private const val MAX_PATTERN_LENGTH = 256
    private const val MAX_PATTERNS = 8
    private const val MAX_QUANTIFIERS = 4

    fun isSafe(pattern: String): Boolean {
        if (pattern.isEmpty() || pattern.length > MAX_PATTERN_LENGTH) return false
        if (Regex("\\\\[1-9]|\\(\\?[=!<:]|\\(\\?>").containsMatchIn(pattern)) return false

        var escaped = false
        var inCharacterClass = false
        var quantifiers = 0
        for (index in pattern.indices) {
            val ch = pattern[index]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\') {
                escaped = true
                continue
            }
            if (ch == '[') inCharacterClass = true
            if (!inCharacterClass) {
                if (ch == ')' && hasQuantifierOnGroup(pattern, index)) return false
                if (ch in "*+?{") {
                    quantifiers++
                    if (quantifiers > MAX_QUANTIFIERS) return false
                }
            }
            if (ch == ']' && inCharacterClass) inCharacterClass = false
        }
        return !escaped && !inCharacterClass
    }

    fun isSafeList(patterns: List<String>): Boolean =
        patterns.size <= MAX_PATTERNS && patterns.all(::isSafe)

    /** Reject quantified groups, especially nested repetition and repeated alternation. */
    private fun hasQuantifierOnGroup(pattern: String, closeIndex: Int): Boolean {
        val next = pattern.getOrNull(closeIndex + 1) ?: return false
        return next in "*+?{"
    }
}
