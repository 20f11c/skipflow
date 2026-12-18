package com.skipflow.app.rules

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeRegexTest {
    @Test
    fun acceptsOrdinaryRulePatterns() {
        assertTrue(SafeRegex.isSafe("第.{1,3}集"))
        assertTrue(SafeRegex.isSafe("^\\d{2,3}$"))
        assertTrue(SafeRegex.isSafe("广告|跳过"))
        assertTrue(SafeRegex.isSafeList(listOf("a+", "b{1,2}", "c.*")))
    }

    @Test
    fun rejectsBacktrackingPronePatterns() {
        assertFalse(SafeRegex.isSafe(""))
        assertFalse(SafeRegex.isSafe("(a+)+$"))
        assertFalse(SafeRegex.isSafe("(a)(b)\\1"))
        assertFalse(SafeRegex.isSafe("(?=a)"))
        assertFalse(SafeRegex.isSafe("(?>a)"))
        assertFalse(SafeRegex.isSafe("(a)?"))
        assertFalse(SafeRegex.isSafe("[a"))
        assertFalse(SafeRegex.isSafe("a\\"))
    }

    @Test
    fun enforcesPatternLengthCountAndQuantifierLimits() {
        assertTrue(SafeRegex.isSafe("a".repeat(256)))
        assertFalse(SafeRegex.isSafe("a".repeat(257)))
        assertTrue(SafeRegex.isSafeList(List(8) { "a" }))
        assertFalse(SafeRegex.isSafeList(List(9) { "a" }))
        assertTrue(SafeRegex.isSafe("a*a+a?a{2}"))
        assertFalse(SafeRegex.isSafe("a*a+a?a{2}b*"))
    }
}
