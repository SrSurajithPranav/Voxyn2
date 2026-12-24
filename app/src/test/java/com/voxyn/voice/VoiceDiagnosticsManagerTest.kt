package com.voxyn.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class VoiceDiagnosticsManagerTest {

    @Test
    fun `temp diagnostic report is kept within 1 hour and deleted after 1 hour`() {
        val dir = Files.createTempDirectory("voxyn-diag-test").toFile()
        try {
            var now = 1_000_000L
            val manager = VoiceDiagnosticsManager(
                tempDir = dir,
                ttlMs = VoiceDiagnosticsManager.DEFAULT_TEMP_TTL_MS,
                clockMs = { now }
            )

            manager.startSession("Vosk")
            val reportFile = manager.saveTempReport("sanitized report")
            assertTrue(reportFile != null && reportFile.exists())

            // 59 minutes later: still kept
            now += 59L * 60L * 1000L
            assertEquals(0, manager.purgeExpiredTempFiles())
            assertEquals(1, manager.activeTempFiles().size)
            assertTrue(reportFile!!.exists())

            // 61 minutes total: automatically deleted
            now += 2L * 60L * 1000L
            assertEquals(1, manager.purgeExpiredTempFiles())
            assertFalse(reportFile.exists())
            assertEquals(0, manager.activeTempFiles().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `clearAllTempFiles removes reports immediately`() {
        val dir = Files.createTempDirectory("voxyn-diag-clear").toFile()
        try {
            val manager = VoiceDiagnosticsManager(tempDir = dir)
            manager.saveTempReport("r1")
            manager.saveTempReport("r2")
            assertEquals(2, manager.activeTempFiles().size)
            assertEquals(2, manager.clearAllTempFiles())
            assertEquals(0, manager.activeTempFiles().size)
        } finally {
            dir.deleteRecursively()
        }
    }
}
