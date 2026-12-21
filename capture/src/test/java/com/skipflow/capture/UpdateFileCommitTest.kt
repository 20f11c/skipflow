package com.skipflow.capture

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateFileCommitTest {
    @Test
    fun replacesExistingFileAndConsumesPartFile() = withTempDir { dir ->
        val part = File(dir, "capture.apk.part").apply { writeText("new verified apk") }
        val target = File(dir, "capture.apk").apply { writeText("old apk") }

        assertTrue(commitDownloadedApk(part, target))
        assertEquals("new verified apk", target.readText())
        assertFalse(part.exists())
    }

    @Test
    fun refusesToReplaceWhenOldDestinationCannotBeDeleted() = withTempDir { dir ->
        val part = File(dir, "capture.apk.part").apply { writeText("new verified apk") }
        val target = File(dir, "capture.apk").apply {
            mkdir()
            File(this, "keep.txt").writeText("existing destination")
        }

        assertFalse(commitDownloadedApk(part, target))
        assertTrue(File(target, "keep.txt").isFile)
        assertTrue(part.isFile)
    }

    @Test
    fun refusesToReportSuccessWhenRenameCannotCommit() = withTempDir { dir ->
        val part = File(dir, "capture.apk.part").apply { writeText("new verified apk") }
        val target = File(File(dir, "missing-parent"), "capture.apk")

        assertFalse(commitDownloadedApk(part, target))
        assertTrue(part.isFile)
        assertFalse(target.exists())
    }

    @Test
    fun missingPartDoesNotDeleteExistingDestination() = withTempDir { dir ->
        val part = File(dir, "missing.apk.part")
        val target = File(dir, "capture.apk").apply { writeText("old apk") }

        assertFalse(commitDownloadedApk(part, target))
        assertEquals("old apk", target.readText())
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("skipflow-capture-commit").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }
}
