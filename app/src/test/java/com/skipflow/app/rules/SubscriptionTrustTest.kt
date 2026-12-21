package com.skipflow.app.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SubscriptionTrustTest {
    @Test
    fun missingOrCorruptStoredTrustFallsBackToUnverified() {
        assertEquals(RuleTrust.UNVERIFIED, resolveStoredTrust(null))
        assertEquals(RuleTrust.UNVERIFIED, resolveStoredTrust(""))
        assertEquals(RuleTrust.UNVERIFIED, resolveStoredTrust("BOGUS_VALUE"))
        assertFalse(resolveStoredTrust(null) == RuleTrust.VERIFIED_OFFICIAL)
        assertFalse(resolveStoredTrust("") == RuleTrust.VERIFIED_OFFICIAL)
    }

    @Test
    fun validStoredTrustValuesArePreserved() {
        assertEquals(RuleTrust.VERIFIED_OFFICIAL, resolveStoredTrust(RuleTrust.VERIFIED_OFFICIAL.name))
        assertEquals(RuleTrust.INVALID, resolveStoredTrust(RuleTrust.INVALID.name))
        assertEquals(RuleTrust.UNVERIFIED, resolveStoredTrust(RuleTrust.UNVERIFIED.name))
    }

    @Test
    fun missingLoadedPackageNeverDisplaysVerifiedTrust() {
        assertEquals(RuleTrust.UNVERIFIED, resolveDisplayedTrust(null))
        assertEquals(RuleTrust.VERIFIED_OFFICIAL, resolveDisplayedTrust(RuleTrust.VERIFIED_OFFICIAL))
        assertEquals(RuleTrust.INVALID, resolveDisplayedTrust(RuleTrust.INVALID))
    }
}
