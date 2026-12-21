package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RuleParser 必须把带 ReDoS 风险的正则整条丢弃，同时不影响同包其它规则。 */
class RuleParserRegexGuardTest {
    private fun pkgWithRegex(pattern: String): String {
        val escaped = pattern.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{
            "schemaVersion": 1,
            "name": "regex-guard",
            "package": "com.skipflow.app",
            "version": "2026.12.21",
            "rules": [
                {"id":"safe","type":"pageText","action":"swipeUp","anchor":{"regex":["^广告$"]}},
                {"id":"evil","type":"pageText","action":"swipeUp","anchor":{"regex":["$escaped"]}}
            ]
        }"""
    }

    @Test
    fun dropsCatastrophicWildcardRegexRule() {
        val pkg = RuleParser.parse(pkgWithRegex(".*.*.*.*!"))
        assertNotNull(pkg)
        pkg!!
        assertEquals(listOf("safe"), pkg.rules.map { it.id })
        assertTrue(pkg.warnings.any { it.contains("evil") && it.contains("正则") })
    }

    @Test
    fun dropsOverlappingQuantifierRule() {
        val pkg = RuleParser.parse(pkgWithRegex("a*a+a?a{2}"))
        assertNotNull(pkg)
        pkg!!
        assertEquals(listOf("safe"), pkg.rules.map { it.id })
        assertTrue(pkg.warnings.any { it.contains("evil") && it.contains("正则") })
    }

    @Test
    fun keepsOfficialStyleRegexRule() {
        val pkg = RuleParser.parse(pkgWithRegex("\\d+\\s*秒后可继续"))
        assertNotNull(pkg)
        pkg!!
        assertEquals(listOf("safe", "evil"), pkg.rules.map { it.id })
        assertTrue(pkg.warnings.none { it.contains("正则") })
    }
}
