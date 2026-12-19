package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleFetcherTest {
    @Test
    fun jsdelivrProducesRawAndApiMirrors() {
        val url = "https://cdn.jsdelivr.net/gh/owner/repo@dev/rules.json"
        assertEquals(
            listOf(
                url,
                "https://raw.githubusercontent.com/owner/repo/dev/rules.json",
                "https://api.github.com/repos/owner/repo/contents/rules.json?ref=dev",
            ),
            RuleFetcher.candidateUrls(url),
        )
    }

    @Test
    fun jsdelivrWithoutVersionDefaultsToMain() {
        val url = "https://cdn.jsdelivr.net/gh/owner/repo/rules.json"
        assertEquals(
            listOf(
                url,
                "https://raw.githubusercontent.com/owner/repo/main/rules.json",
                "https://api.github.com/repos/owner/repo/contents/rules.json?ref=main",
            ),
            RuleFetcher.candidateUrls(url),
        )
    }

    @Test
    fun rawUrlDoesNotDuplicateItself() {
        val url = "https://raw.githubusercontent.com/o/r/main/dir/a.json"
        assertEquals(
            listOf(
                url,
                "https://api.github.com/repos/o/r/contents/dir/a.json?ref=main",
            ),
            RuleFetcher.candidateUrls(url),
        )
    }

    @Test
    fun nonGithubUrlStaysSingle() {
        val url = "https://example.com/rules.json"
        assertEquals(listOf(url), RuleFetcher.candidateUrls(url))
    }

    @Test
    fun apiSourceDetectionForSidecarSkipping() {
        // 官方源验签需要跳过 API 源（无 sidecar）；此判定锁定该行为（Kimi优化方案 阶段C）。
        assertTrue(RuleFetcher.isApiSource("https://api.github.com/repos/o/r/contents/a.json?ref=main"))
        assertFalse(RuleFetcher.isApiSource("https://cdn.jsdelivr.net/gh/o/r@main/rules/a.json"))
        assertFalse(RuleFetcher.isApiSource("https://raw.githubusercontent.com/o/r/main/rules/a.json"))
    }
}
