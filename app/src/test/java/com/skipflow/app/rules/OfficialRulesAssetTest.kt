package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 官方规则资产回归测试：CI 除了检查 rules/ 与 assets/ 字节一致，还要验证：
 * - 仓库中的官方规则签名能被当前内置公钥（含过渡期旧公钥）验证；
 * - 抖音直播推荐卡判据不会把「作者头像账号名+直播中」的普通视频误判成广告。
 */
class OfficialRulesAssetTest {
    private fun rulesDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            File(cwd, "rules"),
            File(cwd, "../rules"),
            File(cwd, "../../rules"),
        )
        return candidates.firstOrNull { File(it, "com.ss.android.ugc.aweme.json").isFile }
            ?: error("找不到 rules 目录（cwd=${cwd.absolutePath}）")
    }

    private fun pkg(name: String): RulePackage {
        val dir = rulesDir()
        val raw = File(dir, name).readBytes()
        val sig = File(dir, "$name.sig").readText()
        assertTrue("$name 签名验证失败", RuleSignature.verifyOfficial(raw, sig))
        val parsed = RuleParser.parse(String(raw, Charsets.UTF_8), trust = RuleTrust.VERIFIED_OFFICIAL)
        assertNotNull("$name 解析失败", parsed)
        return parsed!!
    }

    @Test
    fun officialRuleSignaturesVerify() {
        pkg("com.phoenix.read.json")
        pkg("com.ss.android.ugc.aweme.json")
    }

    @Test
    fun honguoAdBadgeRuleIsActionable() {
        val pkg = pkg("com.phoenix.read.json")
        val rule = pkg.rules.firstOrNull { it.id == "ad-badge" }
        assertNotNull("缺少 ad-badge 规则", rule)
        assertEquals("swipeUp", rule!!.action)
        assertTrue("ad-badge 必须标记为广告", rule.markAsAd)
    }

    @Test
    fun officialRuleRegexesSurviveSafetyGuard() {
        val pkg = pkg("com.ss.android.ugc.aweme.json")
        assertTrue("官方规则包有被安全正则守卫丢弃的项: ${pkg.warnings}", pkg.warnings.isEmpty())
        pkg.rules.forEach { rule ->
            assertTrue("${rule.id} 的正则超过 SafeRegex 限制", SafeRegex.isSafeList(rule.regex))
        }
        assertNotNull(
            "dy-promo-coupon 被安全正则守卫丢弃",
            pkg.rules.firstOrNull { it.id == "dy-promo-coupon" },
        )
    }

    @Test
    fun douyinPromoCouponMatchesSplitCouponCopy() {
        val pkg = pkg("com.ss.android.ugc.aweme.json")
        val rule = pkg.rules.firstOrNull { it.id == "dy-promo-coupon" }
        assertNotNull("缺少 dy-promo-coupon 规则", rule)
        val regexes = rule!!.regex.map { Regex(it) }
        val nodes = List(130) { FakeNode(it) }
        val body = "视频 ".repeat(20)
        val text = "$body 送 你 4 张 消 费 券 共 8 7 0 元 870元 满300可减40 去凑单 首页 朋友"
        assertEquals(
            RuleActionKind.SWIPE_UP,
            RuleEvaluator.evaluate(rule, regexes, nodes, text, 1080, 2376)?.action,
        )
    }

    @Test
    fun douyinLiveCardIgnoresAuthorAvatarLiveBadge() {
        val pkg = pkg("com.ss.android.ugc.aweme.json")
        val rule = pkg.rules.firstOrNull { it.id == "dy-live-card" }
        assertNotNull("缺少 dy-live-card 规则", rule)
        val regexes = rule!!.regex.map { Regex(it) }
        val nodes = List(130) { FakeNode(it) }
        val body = "内容 ".repeat(80)

        val normalVideo = "关注 杭州日报直播中 $body 首页 朋友"
        assertNull(
            "普通视频的头像无障碍文案「杭州日报直播中」不应命中直播推荐卡",
            RuleEvaluator.evaluate(rule, regexes, nodes, normalVideo, 1080, 2376),
        )

        val liveCard = "$body 首页 朋友 直播中 1234 人看过"
        assertEquals(
            RuleActionKind.SWIPE_UP,
            RuleEvaluator.evaluate(rule, regexes, nodes, liveCard, 1080, 2376)?.action,
        )
    }

    private class FakeNode(override val nodeId: Int) : RuleNode {
        override val text: String = ""
        override val contentDescription: String = ""
        override val viewId: String? = null
        override val className: String? = null
        override val isClickable: Boolean = false
        override val isEnabled: Boolean = true
        override val isEditable: Boolean = false
        override val isScrollable: Boolean = false
        override val isCheckable: Boolean = false
        override val isSelected: Boolean = false
        override val isFocused: Boolean = false
        override val parent: RuleNode? = null
        override fun bounds(): RuleBounds? = RuleBounds(0, 0, 10, 10)
    }
}
