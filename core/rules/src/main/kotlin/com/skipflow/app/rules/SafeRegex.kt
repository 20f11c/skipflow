package com.skipflow.app.rules

/**
 * Conservative static guard for regexes evaluated on accessibility page text.
 *
 * Regexes come from rule packages and run synchronously on the accessibility
 * thread, so a pattern with catastrophic backtracking can stall scanning (or
 * trigger an ANR). We reject anything that looks super-linear:
 *
 *  - quantified groups / lookarounds / backreferences (as before);
 *  - two neighbouring quantified atoms that can match overlapping characters
 *    (e.g. `.*.*`, `\w+\w+`, `a*a+`);
 *  - more than one quantified dot (`.*` / `.+`) in a pattern;
 *  - repeated quantifiers on the same atom (`a**`, `a{2}{3}`);
 *  - oversized repetition bounds (`{1,1000}`).
 *
 * The guard is intentionally conservative: a strange but harmless regex is
 * dropped with a parser warning rather than risk hanging the scan thread.
 * All patterns shipped in the official rule packages are covered by tests.
 */
object SafeRegex {
    private const val MAX_PATTERN_LENGTH = 256
    private const val MAX_PATTERNS = 8
    private const val MAX_QUANTIFIERS = 4
    private const val MAX_REPEAT = 32

    /** Backreferences, lookarounds, atomic groups and non-capturing groups. */
    private val FORBIDDEN = Regex("\\\\[1-9]|\\(\\?[=!<:]|\\(\\?>")

    private enum class Kind { ANY, DIGIT, NOT_DIGIT, SPACE, NOT_SPACE, WORD, NOT_WORD, CLASS, GROUP, LITERAL }

    private data class Atom(val kind: Kind, val literal: Char = '\u0000')

    /**
     * Coarse character categories used to decide whether two quantified atoms
     * overlap. Categories: 0 = digit, 1 = whitespace, 2 = word (not digit),
     * 3 = other. Sets are intentionally conservative supersets.
     */
    private const val CAT_DIGIT = 1
    private const val CAT_SPACE = 2
    private const val CAT_WORD = 4
    private const val CAT_OTHER = 8

    private fun categoryOf(ch: Char): Int = when {
        ch.isDigit() -> CAT_DIGIT
        ch.isWhitespace() -> CAT_SPACE
        ch.isLetter() || ch == '_' -> CAT_WORD
        else -> CAT_OTHER
    }

    private fun maskOf(kind: Kind, literal: Char = '\u0000'): Int = when (kind) {
        Kind.ANY -> -1
        Kind.CLASS -> -1
        Kind.GROUP -> -1
        Kind.DIGIT -> CAT_DIGIT
        // Java \D also matches whitespace and symbols.
        Kind.NOT_DIGIT -> CAT_SPACE or CAT_WORD or CAT_OTHER
        Kind.SPACE -> CAT_SPACE
        Kind.NOT_SPACE -> CAT_DIGIT or CAT_WORD or CAT_OTHER
        Kind.WORD -> CAT_DIGIT or CAT_WORD
        Kind.NOT_WORD -> CAT_SPACE or CAT_OTHER
        Kind.LITERAL -> categoryOf(literal)
    }

    private fun overlaps(a: Atom, b: Atom): Boolean {
        if (a.kind == Kind.LITERAL && b.kind == Kind.LITERAL) return a.literal == b.literal
        if (a.kind == Kind.ANY || b.kind == Kind.ANY) return true
        if (a.kind == Kind.CLASS || b.kind == Kind.CLASS) return true
        if (a.kind == Kind.GROUP || b.kind == Kind.GROUP) return true
        return (maskOf(a.kind, a.literal) and maskOf(b.kind, b.literal)) != 0
    }

    private data class ParseState(
        var atom: Atom? = null,
        var previousQuantified: Atom? = null,
        var quantifiers: Int = 0,
        var dotQuantifiers: Int = 0,
        var failed: Boolean = false,
    ) {
        /** An atom was just parsed; if an unquantified atom was pending, it breaks adjacency. */
        fun pushAtom(next: Atom) {
            if (atom != null) previousQuantified = null
            atom = next
        }

        fun applyQuantifier() {
            val current = atom ?: run { failed = true; return }
            // Quantified groups are rejected outright (old guard behaviour).
            if (current.kind == Kind.GROUP) {
                failed = true
                return
            }
            val prev = previousQuantified
            if (prev != null && overlaps(prev, current)) {
                failed = true
                return
            }
            quantifiers++
            if (quantifiers > MAX_QUANTIFIERS) {
                failed = true
                return
            }
            if (current.kind == Kind.ANY) {
                dotQuantifiers++
                if (dotQuantifiers > 1) {
                    failed = true
                    return
                }
            }
            previousQuantified = current
            atom = null
        }
    }

    fun isSafe(pattern: String): Boolean {
        if (pattern.isEmpty() || pattern.length > MAX_PATTERN_LENGTH) return false
        if (FORBIDDEN.containsMatchIn(pattern)) return false

        val state = ParseState()
        var i = 0
        while (i < pattern.length) {
            val ch = pattern[i]
            when (ch) {
                '\\' -> {
                    if (i + 1 >= pattern.length) return false
                    val next = pattern[i + 1]
                    when (next) {
                        'd' -> { state.pushAtom(Atom(Kind.DIGIT)); i += 2 }
                        'D' -> { state.pushAtom(Atom(Kind.NOT_DIGIT)); i += 2 }
                        's' -> { state.pushAtom(Atom(Kind.SPACE)); i += 2 }
                        'S' -> { state.pushAtom(Atom(Kind.NOT_SPACE)); i += 2 }
                        'w' -> { state.pushAtom(Atom(Kind.WORD)); i += 2 }
                        'W' -> { state.pushAtom(Atom(Kind.NOT_WORD)); i += 2 }
                        'b', 'B', 'A', 'G', 'z', 'Z' -> { state.atom = null; i += 2 }
                        'u' -> {
                            val hex = pattern.substringOrNull(i + 2, 4) ?: return false
                            val code = hex.toIntOrNull(16) ?: return false
                            state.pushAtom(Atom(Kind.LITERAL, code.toChar()))
                            i += 6
                        }
                        'x' -> {
                            val hex = pattern.substringOrNull(i + 2, 2) ?: return false
                            val code = hex.toIntOrNull(16) ?: return false
                            state.pushAtom(Atom(Kind.LITERAL, code.toChar()))
                            i += 4
                        }
                        't' -> { state.pushAtom(Atom(Kind.LITERAL, '\t')); i += 2 }
                        'n' -> { state.pushAtom(Atom(Kind.LITERAL, '\n')); i += 2 }
                        'r' -> { state.pushAtom(Atom(Kind.LITERAL, '\r')); i += 2 }
                        else -> { state.pushAtom(Atom(Kind.LITERAL, next)); i += 2 }
                    }
                }
                '[' -> {
                    val end = findClassEnd(pattern, i) ?: return false
                    state.pushAtom(Atom(Kind.CLASS))
                    i = end + 1
                }
                '(' -> {
                    // Group contents are parsed normally; a quantified group is
                    // rejected when its closing ')' is followed by a quantifier.
                    state.atom = null
                    i++
                }
                ')' -> {
                    state.pushAtom(Atom(Kind.GROUP))
                    i++
                }
                '|' -> {
                    state.atom = null
                    state.previousQuantified = null
                    i++
                }
                '^', '$' -> {
                    state.atom = null
                    i++
                }
                '.' -> {
                    state.pushAtom(Atom(Kind.ANY))
                    i++
                }
                '*', '+', '?' -> {
                    state.applyQuantifier()
                    i++
                }
                '{' -> {
                    val quant = parseBraceQuantifier(pattern, i)
                    if (quant == null) {
                        // Not a quantifier shape: treat as a literal brace.
                        state.pushAtom(Atom(Kind.LITERAL, '{'))
                        i++
                    } else {
                        if (quant.min > MAX_REPEAT || (quant.max != null && quant.max > MAX_REPEAT)) return false
                        if (quant.max != null && quant.max < quant.min) return false
                        state.applyQuantifier()
                        i = quant.next
                    }
                }
                ']' -> {
                    state.pushAtom(Atom(Kind.LITERAL, ']'))
                    i++
                }
                else -> {
                    state.pushAtom(Atom(Kind.LITERAL, ch))
                    i++
                }
            }
            if (state.failed) return false
        }
        // Unquantified trailing atoms or quantifiers are fine; malformed
        // constructs (dangling escapes, unmatched classes, bad quantifiers)
        // have already returned false above.
        return !state.failed
    }

    fun isSafeList(patterns: List<String>): Boolean =
        patterns.size <= MAX_PATTERNS && patterns.all(::isSafe)

    /** Returns the index of the closing ']' of a character class starting at [start]. */
    private fun findClassEnd(pattern: String, start: Int): Int? {
        var i = start + 1
        if (i < pattern.length && pattern[i] == '^') i++
        // A ']' immediately after '[' or '[^' is a literal member of the class.
        if (i < pattern.length && pattern[i] == ']') i++
        while (i < pattern.length) {
            when (pattern[i]) {
                '\\' -> {
                    if (i + 1 >= pattern.length) return null
                    i += 2
                }
                ']' -> return i
                else -> i++
            }
        }
        return null
    }

    private data class BraceQuantifier(val min: Int, val max: Int?, val next: Int)

    private fun parseBraceQuantifier(pattern: String, start: Int): BraceQuantifier? {
        var i = start + 1
        val minStart = i
        while (i < pattern.length && pattern[i].isDigit()) i++
        if (i == minStart) return null
        val min = pattern.substring(minStart, i).toIntOrNull() ?: return null
        var max: Int? = null
        if (i < pattern.length && pattern[i] == '}') return BraceQuantifier(min, min, i + 1)
        if (i >= pattern.length || pattern[i] != ',') return null
        i++
        if (i < pattern.length && pattern[i] == '}') return BraceQuantifier(min, null, i + 1)
        val maxStart = i
        while (i < pattern.length && pattern[i].isDigit()) i++
        if (i == maxStart || i >= pattern.length || pattern[i] != '}') return null
        max = pattern.substring(maxStart, i).toIntOrNull() ?: return null
        return BraceQuantifier(min, max, i + 1)
    }

    private fun String.substringOrNull(start: Int, length: Int): String? =
        if (start + length <= this.length) substring(start, start + length) else null
}
