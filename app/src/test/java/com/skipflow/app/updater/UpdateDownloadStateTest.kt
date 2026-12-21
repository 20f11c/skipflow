package com.skipflow.app.updater

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateDownloadStateTest {
    @Test
    fun preReservedGenerationTokenDetectsCancelBeforeIoStarts() {
        val generation = DownloadGeneration()
        val myToken = generation.reserve()
        assertFalse(generation.isCancelled(myToken))

        generation.cancel()
        assertTrue(generation.isCancelled(myToken))
    }

    @Test
    fun reservingNewDownloadInvalidatesPreviousToken() {
        val generation = DownloadGeneration()
        val first = generation.reserve()
        val second = generation.reserve()
        assertTrue(generation.isCancelled(first))
        assertFalse(generation.isCancelled(second))
    }

    @Test
    fun partFilesAreIsolatedPerGenerationForSameVersion() {
        val dir = File("/tmp/skipflow-updates")
        val first = partFileFor(dir, versionCode = 42, token = 1L)
        val second = partFileFor(dir, versionCode = 42, token = 2L)
        assertNotEquals(first, second)
        assertEquals("skipflow-42-1.apk.part", first.name)
        assertEquals("skipflow-42-2.apk.part", second.name)
    }

    @Test
    fun staleCallbacksAfterCancelDoNotResurrectBanner() {
        val afterCancel: Updater.DownloadResult? = null
        val staleFailed = Updater.DownloadResult.Failed("已取消")
        val staleProgress = Updater.DownloadResult.Progress(100L, 1000L)

        assertNull(
            resolveDownloadBannerState(
                current = afterCancel,
                event = staleFailed,
                eventSession = 1,
                activeSession = 2,
            ),
        )
        assertNull(
            resolveDownloadBannerState(
                current = afterCancel,
                event = staleProgress,
                eventSession = 1,
                activeSession = 2,
            ),
        )
    }

    @Test
    fun cancelledEventClearsActiveBanner() {
        val current = Updater.DownloadResult.Progress(512L, 1024L)
        assertNull(
            resolveDownloadBannerState(
                current = current,
                event = Updater.DownloadResult.Cancelled,
                eventSession = 3,
                activeSession = 3,
            ),
        )
    }

    @Test
    fun failedEventRemainsVisibleUntilDismissedAndStaleSessionCannotOverwrite() {
        val failed = Updater.DownloadResult.Failed("网络异常")
        assertEquals(
            failed,
            resolveDownloadBannerState(
                current = Updater.DownloadResult.Progress(10L, 100L),
                event = failed,
                eventSession = 4,
                activeSession = 4,
            ),
        )
        assertNull(
            resolveDownloadBannerState(
                current = null,
                event = failed,
                eventSession = 4,
                activeSession = 5,
            ),
        )
    }
}
