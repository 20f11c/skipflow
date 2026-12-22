package com.skipflow.app.state

import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.rules.RuleTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 修改订阅地址的落库边界回归：
 * 失败时不能把新 URL 写入订阅（否则下次普通 retry 会被旧缓存版本守卫永久挡住），
 * 成功时才保存新 URL/新规则元数据。
 */
class SubscriptionEditPersistenceTest {
    private val old = RuleSubscription(
        id = "sub-1",
        url = "https://old.example.com/rules.json",
        name = "old.example.com",
        version = "2026.12.20",
        ruleCount = 11,
        minAppVersion = "1.0.0",
        signed = false,
        trust = RuleTrust.UNVERIFIED,
        lastCheckedAt = 1_000L,
        lastError = null,
    )

    @Test
    fun failedEditKeepsOldUrlAndOnlyRecordsError() {
        val attempted = old.copy(
            url = "https://new.example.com/rules.json",
            name = "new.example.com",
            lastError = null,
        )
        val failed = attempted.copy(
            lastCheckedAt = 2_000L,
            lastError = "网络不可用",
        )

        val persisted = resolveSubscriptionAfterEdit(old, failed)

        assertEquals(old.url, persisted.url)
        assertEquals(old.name, persisted.name)
        assertEquals(old.version, persisted.version)
        assertEquals(old.ruleCount, persisted.ruleCount)
        assertEquals(old.trust, persisted.trust)
        assertEquals(2_000L, persisted.lastCheckedAt)
        assertEquals("网络不可用", persisted.lastError)
    }

    @Test
    fun successfulEditPersistsNewUrlEvenWhenNewSourceVersionIsOlder() {
        // 换源后版本号没有可比性：新源版本低于旧缓存版本也必须保存新 URL。
        val fetched = old.copy(
            url = "https://new.example.com/rules.json",
            name = "new.example.com",
            version = "2026.12.01",
            ruleCount = 3,
            lastCheckedAt = 3_000L,
            lastError = null,
        )

        val persisted = resolveSubscriptionAfterEdit(old, fetched)

        assertEquals("https://new.example.com/rules.json", persisted.url)
        assertEquals("new.example.com", persisted.name)
        assertEquals("2026.12.01", persisted.version)
        assertEquals(3, persisted.ruleCount)
        assertEquals(3_000L, persisted.lastCheckedAt)
        assertNull(persisted.lastError)
    }
}
