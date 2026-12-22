package com.skipflow.app.rules

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 订阅检查/拉取的版本方向判定回归测试（修复：远端低版本被误报更新、同版本漏更新）。 */
class RuleStoreVersionTest {
    private fun pkg(version: String) = RulePackage(
        schemaVersion = 1,
        name = "test",
        packageName = "com.test",
        version = version,
        minAppVersion = null,
        rules = emptyList(),
        signed = false,
    )

    @Test
    fun preferNewerLocalSelectsNewerBuiltInOverStaleCache() {
        val cached = pkg("2026.12.19.2")
        val builtIn = pkg("2026.12.22")
        assertEquals("2026.12.22", RuleStore.preferNewerLocal(cached, builtIn)?.version)
        assertEquals(
            "2026.12.22",
            RuleStore.preferNewerLocal(cached = pkg("2026.12.22"), builtIn = pkg("2026.12.19.2"))?.version,
        )
        assertEquals("2026.12.22", RuleStore.preferNewerLocal(builtIn, pkg("2026.12.22"))?.version)
        assertEquals("2026.12.19.2", RuleStore.preferNewerLocal(cached, null)?.version)
        assertEquals("2026.12.22", RuleStore.preferNewerLocal(null, builtIn)?.version)
        assertEquals(null, RuleStore.preferNewerLocal(null, null))
    }

    @Test
    fun builtInPatchVersionBeatsStaleCache() {
        // 引擎执行路径必须用这条语义：缓存 2026.12.22、APK 内置 2026.12.22.1 时，
        // 必须选内置的新规则，否则新加的规则永远被旧缓存盖住（本次「没效果」的根因）。
        val cached = pkg("2026.12.22")
        val builtIn = pkg("2026.12.22.1")
        assertEquals("2026.12.22.1", RuleStore.preferNewerLocal(cached, builtIn)?.version)
    }

    @Test
    fun newerRemoteAlwaysReportsUpdate() {
        assertTrue(
            shouldReportRemoteUpdate(
                remoteVersion = "2026.12.20",
                remoteChecksum = "hash-new",
                cachedVersion = "2026.12.19",
                cachedChecksum = "hash-old",
            ),
        )
        assertEqualsChecksumIgnoredForNewer()
    }

    private fun assertEqualsChecksumIgnoredForNewer() {
        assertTrue(
            shouldReportRemoteUpdate(
                remoteVersion = "2026.12.20",
                remoteChecksum = "same",
                cachedVersion = "2026.12.19",
                cachedChecksum = "same",
            ),
        )
    }

    @Test
    fun olderRemoteNeverReportsUpdateEvenWhenChecksumDiffers() {
        assertFalse(
            shouldReportRemoteUpdate(
                remoteVersion = "2026.12.18",
                remoteChecksum = "hash-older-remote",
                cachedVersion = "2026.12.20",
                cachedChecksum = "hash-newer-local",
            ),
        )
        assertFalse(
            shouldReportRemoteUpdate(
                remoteVersion = "2026.12.18",
                remoteChecksum = "same",
                cachedVersion = "2026.12.20",
                cachedChecksum = "same",
            ),
        )
    }

    @Test
    fun sameVersionComparesContentChecksum() {
        assertTrue(
            shouldReportRemoteUpdate(
                remoteVersion = "2026.12.20",
                remoteChecksum = "hash-new",
                cachedVersion = "2026.12.20",
                cachedChecksum = "hash-old",
            ),
        )
        assertFalse(
            shouldReportRemoteUpdate(
                remoteVersion = "2026.12.20",
                remoteChecksum = "hash-same",
                cachedVersion = "2026.12.20",
                cachedChecksum = "hash-same",
            ),
        )
    }

    @Test
    fun sameVersionWithoutLocalChecksumIsConservativelyTreatedAsChanged() {
        assertTrue(
            shouldReportRemoteUpdate(
                remoteVersion = "2026.12.20",
                remoteChecksum = "hash-any",
                cachedVersion = "2026.12.20",
                cachedChecksum = null,
            ),
        )
    }

    @Test
    fun missingLocalCacheAlwaysReportsUpdate() {
        assertTrue(
            shouldReportRemoteUpdate(
                remoteVersion = "2026.12.01",
                remoteChecksum = "hash-any",
                cachedVersion = null,
                cachedChecksum = null,
            ),
        )
    }

    @Test
    fun fetchKeepsLocalCacheWhenRemoteIsOlderUnlessForced() {
        assertTrue(shouldKeepCachedPackage("2026.12.18", "2026.12.20", forceReplace = false))
        // 同版本/更新版本均可写盘
        assertFalse(shouldKeepCachedPackage("2026.12.20", "2026.12.20", forceReplace = false))
        assertFalse(shouldKeepCachedPackage("2026.12.21", "2026.12.20", forceReplace = false))
        // 用户改订阅地址：版本号不可比，允许覆盖旧源缓存
        assertFalse(shouldKeepCachedPackage("2026.12.18", "2026.12.20", forceReplace = true))
        // 没有本地缓存时任何版本都应接受
        assertFalse(shouldKeepCachedPackage("2026.12.18", null, forceReplace = false))
    }
}
