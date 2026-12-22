package com.skipflow.app.rules

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RuleSignature 验签单测（Kimi优化方案 阶段B）。
 *
 * 测试向量由发布端私钥对固定串签发，公钥内置在 RuleSignature 中：
 * - 合法签名 → true
 * - 篡改内容 → false
 * - 非法签名文本 → false
 *
 * 这把验签核心逻辑固化进 CI，防止后续改动破坏官方规则信任链。
 */
class RuleSignatureTest {

    private val validMessage = "skipflow-rule-signature-test-vector-v1"
    private val validSig =
        "MEUCIQD47iDFVZPXbeDo45mOuC+v5YAzxeIMNADQB3J7l6JS5QIgf7oUmmluJ6+i2VCRNY5Lu69Mz2qwFOh9P9w1Uv9FeM0="

    /** 2026-12-22 轮换后的新私钥签发的测试向量（过渡期新旧公钥都接受）。 */
    private val rotatedMessage = "skipflow-rule-signature-test-vector-v2"
    private val rotatedSig =
        "MEUCIQDF0VRko9/0qkp61UzXJhCl5GWUgUR2kAUIQH2U9srNkgIgUPrxM7iH+lmeocagZUzpdBD1zlodM8/DGjFMfpll/GQ="

    /** 仓库 Secret RULE_SIGNING_KEY（2026-12-22 轮换私钥）签发的测试向量。 */
    private val secretKeyMessage = "skipflow-rule-signature-test-vector-v3"
    private val secretKeySig =
        "MEUCIHYhyGg35Z3wBy5MauB8ntW1WifE4todVE93OnFM9aaJAiEA8+LPLlYR/RDfgsKlOKNVBkIfqZ/gzIPRzdkVc10LQOA="

    @Test
    fun validSignatureVerifies() {
        assertTrue(RuleSignature.verifyOfficial(validMessage, validSig))
    }

    @Test
    fun tamperedMessageFails() {
        assertFalse(RuleSignature.verifyOfficial(validMessage + "-tampered", validSig))
    }

    @Test
    fun tamperedSignatureFails() {
        // 改签名末位字符
        val bad = validSig.dropLast(1) + if (validSig.last() == 'A') 'B' else 'A'
        assertFalse(RuleSignature.verifyOfficial(validMessage, bad))
    }

    @Test
    fun malformedSignatureFailsClosed() {
        assertFalse(RuleSignature.verifyOfficial(validMessage, "not-base64!!!"))
        assertFalse(RuleSignature.verifyOfficial(validMessage, ""))
    }

    @Test
    fun base64WithWhitespaceIsAccepted() {
        // sidecar 文件末尾带换行，验签前应 trim 并忽略空白
        assertTrue(RuleSignature.verifyOfficial(validMessage, "  $validSig\n"))
    }

    @Test
    fun rotatedOfficialKeyVerifies() {
        assertTrue(RuleSignature.verifyOfficial(rotatedMessage, rotatedSig))
    }

    @Test
    fun rotatedKeySignatureRejectsTamperedMessage() {
        assertFalse(RuleSignature.verifyOfficial(rotatedMessage + "-tampered", rotatedSig))
    }

    @Test
    fun repoSecretKeyVerifies() {
        // 代码内置的新公钥必须与仓库 Secret 里的私钥配对，否则重签的规则会被全部拒收。
        assertTrue(RuleSignature.verifyOfficial(secretKeyMessage, secretKeySig))
    }

    @Test
    fun repoSecretKeyRejectsTamperedMessage() {
        assertFalse(RuleSignature.verifyOfficial(secretKeyMessage + "-tampered", secretKeySig))
    }
}
