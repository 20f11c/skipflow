package com.skipflow.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapeAdProbeTest {
    @Test
    fun closesBufferAndRecyclesBitmapOnSuccess() {
        val events = mutableListOf<String>()
        val result = useScreenshotResources(
            acquireBuffer = { "hw" },
            wrap = { "bmp" },
            classify = {
                events += "classify"
                true to "orange_button"
            },
            recycleBitmap = { events += "recycle:$it" },
            closeBuffer = { events += "close:$it" },
        )

        assertEquals(true to "orange_button", result)
        assertEquals(listOf("classify", "recycle:bmp", "close:hw"), events)
    }

    @Test
    fun closesBufferWhenWrapThrows() {
        var closed = false
        var recycled = false
        val thrown = runCatching {
            useScreenshotResources<String, String>(
                acquireBuffer = { "hw" },
                wrap = { error("wrap failed") },
                classify = { true to "should_not_run" },
                recycleBitmap = { recycled = true },
                closeBuffer = { closed = true },
            )
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertFalse(recycled)
        assertTrue(closed)
    }

    @Test
    fun recyclesBitmapAndClosesBufferWhenClassifyThrows() {
        val events = mutableListOf<String>()
        val thrown = runCatching {
            useScreenshotResources(
                acquireBuffer = { "hw" },
                wrap = { "bmp" },
                classify = { error("classify failed") },
                recycleBitmap = { events += "recycle:$it" },
                closeBuffer = { events += "close:$it" },
            )
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertEquals(listOf("recycle:bmp", "close:hw"), events)
    }
}
