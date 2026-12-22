package com.skipflow.app.rules

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * 规则包的信任状态。
 *
 * 用三态取代原来「有 signature 字段就算签名」的 Boolean —— 后者可被任意第三方
 * 写一行字段伪造「官方签名」（Kimi优化方案 §3.1）。
 */
enum class RuleTrust {
    /** 官方源，签名验证通过（或 APK 内置规则，随 APK 签名一起受信任）。 */
    VERIFIED_OFFICIAL,
    /** 第三方源，未附带可验证签名。可正常使用，但 UI 不得显示官方徽章。 */
    UNVERIFIED,
    /** 附带了签名但验证失败 —— 内容可能被篡改，官方源一律拒收。 */
    INVALID,
}

/**
 * 官方规则包签名验证（纯 JVM，无 Android 依赖）。
 *
 * 签名算法：SHA256withECDSA（P-256），对所有 Android API 版本可靠可用。
 * 签名对象：**规则包 JSON 原始字节**；签名以 sidecar `<包名>.json.sig` 分发，
 * 内容为该签名的 Base64 文本。这样不依赖任何 JSON 规范化，零歧义。
 *
 * 公钥内置（SPKI DER 的 Base64）。私钥不入库，仅发布流程持有。
 */
object RuleSignature {

    /**
     * 2026-12-22 轮换后的官方验签公钥（ECDSA P-256，SPKI DER）。
     * 旧私钥丢失后重新签发，配套私钥存于仓库 Secret RULE_SIGNING_KEY。
     * 排在首位：新规则用它验签，历史规则继续用下面两把旧公钥校验。
     */
    private const val NEW_OFFICIAL_PUB_DER_B64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEhBxNyaczV3JafKWvSIFtvopll2pmrUMHbyQoXi74DWo4eVys" +
            "FzesbIAw3DI19aAKmRTXkYYS0xUagUiYSROJ/Q=="

    /** 官方验签公钥（ECDSA P-256，SPKI DER）。与发布端私钥配对。 */
    private const val OFFICIAL_PUB_DER_B64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEPVBBUnmj0u8rRPwR2x3UD2bRQLMcuhEML4jef4aa" +
            "hZL/Aiz849f4Z6NlkCyLjhfnkMIEycg/2OueUO49Bc3KtQ=="

    /**
     * 轮换前的官方验签公钥（2026-12-22 前使用）。
     *
     * 过渡期同时信任新旧两把公钥：
     * - 旧版客户端仍按旧公钥校验旧签名规则（已经安装的 App 不受影响）；
     * - 新版客户端可继续校验仍为旧签名的历史规则，也能校验新私钥签发的规则。
     * 等旧版本客户端退出后，可在后续版本移除这一常量。
     */
    private const val LEGACY_OFFICIAL_PUB_DER_B64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEuayk6GtE5619juyKXlyP75IQwMOLhsGDH+" +
            "ZpAG3PJPLfEqRCVlyThKOFOiPxvFKCJUkEWl6YaKs2qDMAtLMgsQ=="

    private val officialKeys: List<PublicKey> by lazy {
        listOf(NEW_OFFICIAL_PUB_DER_B64, OFFICIAL_PUB_DER_B64, LEGACY_OFFICIAL_PUB_DER_B64).mapNotNull { encoded ->
            runCatching {
                KeyFactory.getInstance("EC")
                    .generatePublic(X509EncodedKeySpec(decodeBase64(encoded)))
            }.getOrNull()
        }
    }

    /**
     * 验证原始字节与其 Base64 签名是否由官方私钥签发。
     * 任何异常（无公钥、签名格式错误、算法不可用）都返回 false —— fail-closed。
     */
    fun verifyOfficial(raw: ByteArray, sigBase64: String): Boolean {
        val keys = officialKeys
        if (keys.isEmpty()) return false
        val sig = runCatching { decodeBase64(sigBase64.trim()) }.getOrNull() ?: return false
        if (sig.isEmpty()) return false
        return keys.any { key ->
            runCatching {
                val s = Signature.getInstance("SHA256withECDSA")
                s.initVerify(key)
                s.update(raw)
                s.verify(sig)
            }.getOrDefault(false)
        }
    }

    /** 便捷重载：字符串按 UTF-8 转字节验签。 */
    fun verifyOfficial(raw: String, sigBase64: String): Boolean =
        verifyOfficial(raw.toByteArray(Charsets.UTF_8), sigBase64)

    /**
     * 极小 Base64 解码器：不依赖 java.util.Base64（API 26+）或 android.util，
     * 保证 core 在纯 JVM 与 minSdk 24 上行为一致。忽略空白字符。
     */
    private fun decodeBase64(input: String): ByteArray {
        val clean = input.filter { !it.isWhitespace() }
        require(clean.length % 4 == 0) { "Base64 长度非法" }
        val out = ByteArray(clean.length / 4 * 3)
        var oi = 0
        var i = 0
        while (i < clean.length) {
            val a = valueOf(clean[i])
            val b = valueOf(clean[i + 1])
            val c = if (clean[i + 2] == '=') -1 else valueOf(clean[i + 2])
            val d = if (clean[i + 3] == '=') -1 else valueOf(clean[i + 3])
            val v = (a shl 18) or (b shl 12) or ((if (c < 0) 0 else c) shl 6) or (if (d < 0) 0 else d)
            out[oi++] = (v ushr 16).toByte()
            if (c >= 0) out[oi++] = (v ushr 8).toByte()
            if (d >= 0) out[oi++] = v.toByte()
            i += 4
        }
        return out.copyOf(oi)
    }

    private fun valueOf(ch: Char): Int = when (ch) {
        in 'A'..'Z' -> ch - 'A'
        in 'a'..'z' -> ch - 'a' + 26
        in '0'..'9' -> ch - '0' + 52
        '+' -> 62
        '/' -> 63
        else -> throw IllegalArgumentException("非法 Base64 字符: $ch")
    }
}
