package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleParserTest {
    private fun rule(
        id: String,
        type: String = "pageText",
        action: String = "swipeUp",
        anchor: String = """{"any":["广告"]}""",
        extra: String = "",
    ) = """{"id":"$id","type":"$type","action":"$action","anchor":$anchor$extra}"""

    private fun packageJson(
        rules: String,
        schemaVersion: Int = 1,
        switches: String = "",
        version: String = "2026.12.11",
    ) =
        """{"schemaVersion":$schemaVersion,"name":"n","package":"com.skipflow.app","version":"$version","switches":[$switches],"rules":[$rules]}"""

    @Test
    fun parsesValidPackageAndSingleRule() {
        val raw = packageJson(
            rule(
                "r1",
                anchor = """{"any":["广告"],"regex":["^x$"],"contains":["a","b"]}""",
                extra = ""","cooldownMs":-5,"switch":"s1","note":"n"""",
            ),
            switches = """{"id":"s1","label":"开关","defaultOn":true}""",
        )
        val pkg = RuleParser.parse(raw)
        assertNotNull(pkg)
        pkg!!
        assertEquals(1, pkg.schemaVersion)
        assertEquals("n", pkg.name)
        assertEquals("com.skipflow.app", pkg.packageName)
        assertEquals(1, pkg.rules.size)
        assertEquals(1, pkg.switches.size)
        val spec = pkg.rules[0]
        assertEquals("r1", spec.id)
        assertEquals("s1", spec.switch)
        assertEquals(listOf("广告"), spec.any)
        assertEquals(listOf("^x$"), spec.regex)
        assertEquals(listOf("a", "b"), spec.contains)
        assertEquals(0L, spec.cooldownMs)
        assertEquals("any", spec.region)
        assertEquals("n", spec.note)
    }

    @Test
    fun BOMIsAccepted() {
        val pkg = RuleParser.parse("\uFEFF" + packageJson(rule("r1")))
        assertNotNull(pkg)
        assertEquals(1, pkg!!.rules.size)
    }

    @Test
    fun dropsBadRulesButKeepsGoodOnesAndWarns() {
        val raw = packageJson(
            listOf(
                rule("ok", anchor = """{"any":["广告"]}"""),
                rule("badClick", type = "clickText", action = "swipeUp", anchor = """{"any":["跳过"]}"""),
                rule("badSparse", type = "sparse", anchor = """{"any":["广告"]}"""),
                rule("badRegex", anchor = """{"regex":["(["]}"""),
                rule("unknownType", type = "nope"),
                rule("undeclared", extra = ""","switch":"nope""""),
                rule("badAction", action = "nope"),
            ).joinToString(","),
        )
        val pkg = RuleParser.parse(raw)
        assertNotNull(pkg)
        pkg!!
        assertEquals(listOf("ok", "undeclared"), pkg.rules.map { it.id })
        assertEquals("", pkg.rules[1].switch)
        assertTrue(pkg.warnings.any { it.contains("badClick") && it.contains("clickText") })
        assertTrue(pkg.warnings.any { it.contains("badSparse") && it.contains("sparse") })
        assertTrue(pkg.warnings.any { it.contains("badRegex") && it.contains("正则") })
        assertTrue(pkg.warnings.any { it.contains("unknownType") && it.contains("type") })
        assertTrue(pkg.warnings.any { it.contains("undeclared") && it.contains("开关") })
        assertTrue(pkg.warnings.any { it.contains("badAction") && it.contains("action") })
    }

    @Test
    fun sparseAcceptsBothThresholds() {
        val pkg = RuleParser.parse(
            packageJson(rule("s", type = "sparse", anchor = """{"any":["广告"],"maxNodes":10,"maxPageTextLen":200}""")),
        )
        assertNotNull(pkg)
        val spec = pkg!!.rules.single()
        assertEquals(10, spec.maxNodes)
        assertEquals(200, spec.maxPageTextLen)
    }

    @Test
    fun unknownRegionFallsBackToAnyWithWarning() {
        val pkg = RuleParser.parse(
            packageJson(rule("r", anchor = """{"any":["广告"],"region":"bottomLeft"}""")),
        )
        assertNotNull(pkg)
        pkg!!
        assertEquals("any", pkg.rules.single().region)
        assertTrue(pkg.warnings.any { it.contains("bottomLeft") && it.contains("any") })
    }

    @Test
    fun nonDottedVersionOnlyWarns() {
        val pkg = RuleParser.parse(packageJson(rule("r"), version = "v1"))
        assertNotNull(pkg)
        pkg!!
        assertEquals("v1", pkg.version)
        assertTrue(pkg.warnings.any { it.contains("v1") && it.contains("点分") })
    }

    @Test
    fun wholePackageRejections() {
        assertNull(RuleParser.parse("not json"))
        assertNull(RuleParser.parse(packageJson(rule("r"), schemaVersion = 2)))
        assertNull(RuleParser.parse("""{"schemaVersion":1,"package":"p","version":"1","rules":[]}"""))
        assertNull(RuleParser.parse("""{"schemaVersion":1,"name":"n","version":"1","rules":[]}"""))
        assertNull(RuleParser.parse("""{"schemaVersion":1,"name":"n","package":"p","rules":[]}"""))
        assertNull(RuleParser.parse("""{"schemaVersion":1,"name":"n","package":"p","version":"1"}"""))
        assertNull(RuleParser.parse(packageJson((1..201).joinToString(",") { rule("r$it") })))
        // 通配包名 / 多包名整包拒收：远程规则不得声明操作任意 App（Kimi优化方案 §3.1）。
        assertNull(RuleParser.parse("""{"schemaVersion":1,"name":"n","package":"*","version":"1","rules":[${rule("r")}]}"""))
        assertNull(RuleParser.parse("""{"schemaVersion":1,"name":"n","package":"a,b","version":"1","rules":[${rule("r")}]}"""))
    }

    @Test
    fun signedFlagReflectsVerifiedTrustNotSignatureField() {
        // 新语义（Kimi优化方案 §3.1）：任意 signature 字段不再自动等于「已签名」，
        // 只有调用方验签后显式传入 VERIFIED_OFFICIAL 才算已签名。
        val withSig = packageJson(rule("r")).dropLast(1) + ""","signature":"abc"}"""
        assertTrue(!RuleParser.parse(withSig)!!.signed)
        assertTrue(RuleParser.parse(withSig, trust = RuleTrust.VERIFIED_OFFICIAL)!!.signed)
        assertTrue(!RuleParser.parse(packageJson(rule("r")))!!.signed)
    }

    @Test
    fun unsafeRegexRuleIsDroppedWithWarning() {
        val tooManyRegexes = (1..17).joinToString(",") { "\"a\"" }
        val raw = packageJson(
            listOf(
                rule("ok", anchor = """{"any":["广告"]}"""),
                rule("nested", anchor = """{"regex":["(a+)+$"]}"""),
                rule("tooMany", anchor = """{"regex":[$tooManyRegexes]}"""),
            ).joinToString(","),
        )
        val pkg = RuleParser.parse(raw)
        assertNotNull(pkg)
        assertEquals(listOf("ok"), pkg!!.rules.map { it.id })
        assertTrue(pkg.warnings.any { it.contains("nested") && it.contains("安全限制") })
        assertTrue(pkg.warnings.any { it.contains("tooMany") && it.contains("安全限制") })
    }
}
