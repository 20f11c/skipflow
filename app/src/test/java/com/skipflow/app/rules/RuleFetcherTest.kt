package com.skipflow.app.rules

import org.junit.Assert.assertEquals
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
}
