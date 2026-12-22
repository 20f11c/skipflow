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
        assertTrue(SafeRegex.isSafe("[a-z]+"))
    }

    @Test
    fun acceptsOfficialRulePatterns() {
        val officialPatterns = listOf(
            "\\d+\\s*秒后可继续",
            "(^|\\s)广告(\\s|$)",
            "已售\\s*\\d",
            "评价\\s*\\d",
            "超千人买过",
            "店铺回头客",
            "\\d+\\s*万?\\s*人搜过",
            "[\\u4e00-\\u9fff]",
            "(^|\\s)直播中",
            "(最近讲解|讲解中)\\s*丨",
            "查看直播丨",
            "满\\s*\\d+\\s*可减\\s*\\d",
            "张\\s*消\\s*费\\s*券",
        )
        officialPatterns.forEach { pattern ->
            assertTrue("应放行官方规则正则: $pattern", SafeRegex.isSafe(pattern))
        }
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
    fun rejectsCatastrophicWildcardAndOverlappingQuantifiers() {
        // 原 SafeRegex 会放行的四次方回溯源（见优化方案 A4）。
        assertFalse(SafeRegex.isSafe(".*.*.*.*!"))
        assertFalse(SafeRegex.isSafe(".*.*"))
        assertFalse(SafeRegex.isSafe(".*a.*"))
        assertFalse(SafeRegex.isSafe(".+a.+"))
        assertFalse(SafeRegex.isSafe("\\w+\\w+"))
        assertFalse(SafeRegex.isSafe("\\s+\\s*"))
        assertFalse(SafeRegex.isSafe("\\d+\\w+"))
        assertFalse(SafeRegex.isSafe("a*a+"))
        assertFalse(SafeRegex.isSafe("a*a+a?a{2}"))
        assertFalse(SafeRegex.isSafe("a**"))
        assertFalse(SafeRegex.isSafe("a{2}{3}"))
        assertFalse(SafeRegex.isSafe("a{1,1000}"))
        assertFalse(SafeRegex.isSafe("a+" .repeat(1) + "*"))
    }

    @Test
    fun allowsDisjointNeighbouringQuantifiers() {
        assertTrue(SafeRegex.isSafe("\\d+\\s*"))
        assertTrue(SafeRegex.isSafe("\\d+\\s*\\d+"))
        assertTrue(SafeRegex.isSafe("a+b*"))
        assertTrue(SafeRegex.isSafe("\\D+\\d+"))
        assertTrue(SafeRegex.isSafe("\\s+\\w+"))
        assertTrue(SafeRegex.isSafe("(\\d+)\\s*(\\d+)"))
    }

    @Test
    fun enforcesPatternLengthCountAndQuantifierLimits() {
        assertTrue(SafeRegex.isSafe("a".repeat(256)))
        assertFalse(SafeRegex.isSafe("a".repeat(257)))
        assertTrue(SafeRegex.isSafeList(List(16) { "a" }))
        assertFalse(SafeRegex.isSafeList(List(17) { "a" }))
        // 六个互不重叠的量词允许，第七个超限。
        assertTrue(SafeRegex.isSafe("a+b*c?d{2}e+f?"))
        assertFalse(SafeRegex.isSafe("a+b*c?d{2}e+f?g+"))
    }
}
