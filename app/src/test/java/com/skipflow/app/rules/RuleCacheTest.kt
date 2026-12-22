package com.skipflow.app.rules

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RuleCacheTest {
    private lateinit var dir: File
    private lateinit var cache: RuleCache

    private val fakePackage = RulePackage(
        schemaVersion = 1,
        name = "n",
        packageName = "com.skipflow.app",
        version = "2026.12.11",
        minAppVersion = null,
        rules = emptyList(),
        switches = emptyList(),
        signed = false,
        warnings = emptyList(),
        fetchedAt = 0L,
        homepage = null,
    )

    @Before
    fun setUp() {
        dir = createTempDir()
        cache = RuleCache(dir) { raw -> if (raw == "ok") fakePackage else null }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun createTempDir(): File {
        val d = File(System.getProperty("java.io.tmpdir"), "rule-cache-test-${System.nanoTime()}")
        assertTrue(d.mkdirs())
        return d
    }

    @Test
    fun writeThenReadReturnsParsedPackageWithFetchedAt() {
        cache.write("sub/1", "ok", 1_234L)
        assertTrue(File(dir, "sub_1.json").isFile)
        assertEquals("1234|UNVERIFIED", File(dir, "sub_1.meta").readText())
        assertEquals(RuleCache.checksumOf("ok"), cache.cachedChecksum("sub/1"))

        val parsed = cache.cached("sub/1")
        assertNotNull(parsed)
        assertEquals(fakePackage.name, parsed!!.name)
        assertEquals(1_234L, parsed.fetchedAt)
    }

    @Test
    fun writeWithoutFetchedAtOrMetaGivesZero() {
        cache.write("s", "ok", 1_234L)
        assertTrue(File(dir, "s.meta").delete())
        assertEquals(0L, cache.cached("s")!!.fetchedAt)
    }

    @Test
    fun corruptCacheReturnsNull() {
        cache.write("s", "bad", 1L)
        assertNull(cache.cached("s"))
        assertNull(cache.cached("missing"))
    }

    @Test
    fun clearRemovesAllThreeFiles() {
        cache.write("s", "ok", 1L)
        cache.clear("s")
        assertFalse(File(dir, "s.json").exists())
        assertFalse(File(dir, "s.meta").exists())
        assertFalse(File(dir, "s.sha").exists())
        assertNull(cache.cached("s"))
        assertNull(cache.cachedChecksum("s"))
    }

    @Test
    fun safeNameStripsPathTraversalAndUnsafeChars() {
        assertEquals("sub_1", RuleCache.safeName("sub/1"))
        assertEquals("a_b_c", RuleCache.safeName("a/b c"))
        assertEquals("_", RuleCache.safeName(""))
        assertEquals("evil", RuleCache.safeName("../evil"))
        assertFalse(RuleCache.safeName("..\\..\\x").contains("/"))
        assertFalse(RuleCache.safeName("..\\..\\x").contains("\\"))
        // 写入路径穿越 id 时文件仍位于缓存目录内
        cache.write("../../escape", "ok", 1L)
        assertFalse(File(dir.parentFile, "escape.json").exists())
        assertNotNull(cache.cached("../../escape"))
    }
}
