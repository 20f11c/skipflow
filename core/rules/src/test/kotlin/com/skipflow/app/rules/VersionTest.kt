package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 版本比较的回归测试。
 *
 * 这两条规则历史上都出过真实故障，所以每个 case 都对应一次线上事故：
 * - `1.0.20-debug` 被算成 `[1,0]`，导致规则包整包被丢弃（抖音规则全天失效）
 * - `1.0.10` vs `1.0.9` 按字符串比会得出错误结论
 */
class VersionTest {

    @Test
    fun pointSegmentsNotStringCompare() {
        // 字符串比较会认为 "1.0.9" > "1.0.10"，正确结果是 1.0.10 更大
        assertTrue(Version.compare("1.0.10", "1.0.9") > 0)
        assertTrue(Version.compare("1.0.9", "1.0.10") < 0)
        assertEquals(0, Version.compare("1.0.10", "1.0.10"))
    }

    @Test
    fun missingSegmentsTreatedAsZero() {
        assertEquals(0, Version.compare("1.0.0", "1.0"))
        assertTrue(Version.compare("1.0.1", "1.0") > 0)
        assertTrue(Version.compare("1.1", "1.0.9") > 0)
    }

    @Test
    fun dateStyleVersion() {
        assertTrue(Version.compare("2026.12.13.4", "2026.12.13.3") > 0)
        assertTrue(Version.compare("2026.12.13", "2026.12.12.9") > 0)
        assertEquals(0, Version.compare("2026.12.13.2", "2026.12.13.2"))
    }

    @Test
    fun debugSuffixStrippedFirst() {
        // 这是真实事故：不剥离时 "20-debug" 解析失败被丢弃，
        // 版本数组退化成 [1,0]，与 1.0.7 比较时 0 < 7 判定为不满足
        assertEquals("1.0.20", Version.stripSuffix("1.0.20-debug"))
        assertTrue(Version.atLeast("1.0.20-debug", "1.0.7"))
        assertTrue(Version.atLeast("1.0.36-debug", "1.0.35"))
    }

    @Test
    fun atLeastBoundaries() {
        assertTrue(Version.atLeast("1.0.35", "1.0.35"))
        assertFalse(Version.atLeast("1.0.34", "1.0.35"))
        assertTrue(Version.atLeast("1.1.0", "1.0.35"))
        assertTrue(Version.atLeast("2.0.0", "1.9.9"))
    }

    @Test
    fun blankRequirementMeansSatisfied() {
        assertTrue(Version.atLeast("1.0.0", null))
        assertTrue(Version.atLeast("1.0.0", ""))
        assertTrue(Version.atLeast("1.0.0", "  "))
    }

    @Test
    fun oldReleaseSkippedForNewRule() {
        // 正式版 1.0.22 面对标了 1.0.35 的规则：应被跳过
        assertFalse(Version.atLeast("1.0.22", "1.0.35"))
        // 而带 debug 后缀的同样版本仍应正确判定
        assertFalse(Version.atLeast("1.0.22-debug", "1.0.35"))
    }
}
