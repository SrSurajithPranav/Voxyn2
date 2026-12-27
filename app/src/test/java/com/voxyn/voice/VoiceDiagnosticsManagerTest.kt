package com.voxyn.voice

import android.media.AudioDeviceInfo
import com.voxyn.security.CommandVerificationGate
import com.voxyn.security.GateResult
import com.voxyn.security.InputSource
import com.voxyn.security.SpeakerProfile
import com.voxyn.security.SpeakerProfileRepository
import com.voxyn.security.SpeakerVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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

    @Test
    fun `recordUtterance stores newest-first telemetry with VAD length, score, threshold, route, and rejection reason`() {
        var now = 5_000L
        val manager = VoiceDiagnosticsManager(clockMs = { now })

        manager.recordUtterance(
            UtteranceDiagnosticRecord(
                id = "u1",
                sessionId = "s1",
                timestampMs = now,
                engineName = "VoskCommandRecognizer",
                listeningMode = "STANDBY",
                wakeResult = "IGNORE_IN_STANDBY",
                transcript = "some background speech",
                speakerOutcome = "GUEST_MODE (Guest)",
                speakerScore = null,
                speakerThreshold = null,
                audioRoute = "Built-in Mic",
                capturedAudioDurationMs = 1400L,
                vadAudioDurationMs = null,
                rmsEnergyDb = -24.5f,
                rejectionReason = "Standby mode: wake phrase 'Hey VOXYN' not matched",
                accepted = false
            )
        )

        now += 2_000L
        manager.recordUtterance(
            UtteranceDiagnosticRecord(
                id = "u2",
                sessionId = "s2",
                timestampMs = now,
                engineName = "SherpaParakeetRecognizer",
                listeningMode = "ACTIVE",
                wakeResult = "EXECUTE_ACTIVE",
                transcript = "open youtube",
                speakerOutcome = "VERIFIED (Surya, owner=true)",
                speakerScore = 0.89f,
                speakerThreshold = 0.72f,
                audioRoute = "Bluetooth SCO (Earbuds)",
                capturedAudioDurationMs = 1650L,
                vadAudioDurationMs = 980L,
                rmsEnergyDb = -18.2f,
                asrLatencyMs = 210L,
                rejectionReason = "",
                accepted = true
            )
        )

        val history = manager.utteranceHistory.value
        assertEquals(2, history.size)
        assertEquals("u2", history[0].id)
        assertEquals("u1", history[1].id)
        assertEquals("EXECUTE_ACTIVE", history[0].wakeResult)
        assertEquals(0.89f, history[0].speakerScore)
        assertEquals(0.72f, history[0].speakerThreshold)
        assertEquals("Bluetooth SCO (Earbuds)", history[0].audioRoute)
        assertEquals(980L, history[0].vadAudioDurationMs)

        val snap = manager.getSnapshot()
        assertEquals("Bluetooth SCO (Earbuds)", snap.audioRoute)
        assertEquals(980L, snap.vadAudioDurationMs)
        assertEquals(0.89f, snap.speakerScore)
        assertEquals(0.72f, snap.speakerThreshold)

        manager.clearUtteranceHistory()
        assertTrue(manager.utteranceHistory.value.isEmpty())
    }

    @Test
    fun `AudioRouteResolver describes common input routes clearly`() {
        assertEquals("Built-in Mic", AudioRouteResolver.formatDevice(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertEquals("Bluetooth SCO (Buds)", AudioRouteResolver.formatDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "Buds"))
        assertEquals("Wired Headset", AudioRouteResolver.formatDevice(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals("USB Headset", AudioRouteResolver.formatDevice(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertEquals("BLE Headset", AudioRouteResolver.formatDevice(26))
    }

    @Test
    fun `CommandVerificationGate propagates speaker score and threshold on both accept and reject`() {
        val dir = Files.createTempDirectory("voxyn-gate-diag").toFile()
        try {
            val repo = SpeakerProfileRepository(baseDir = dir)
            val verifier = SpeakerVerifier(repo)
            val gate = CommandVerificationGate(verifier, repo)

            val ownerTone = ShortArray(16000) { i ->
                (kotlin.math.sin(2.0 * Math.PI * 240.0 * i / 16000.0) * 8000).toInt().toShort()
            }
            val intruderTone = ShortArray(16000) { i ->
                (kotlin.math.sin(2.0 * Math.PI * 1900.0 * i / 16000.0) * 8000).toInt().toShort()
            }
            repo.enrollProfile(
                SpeakerProfile(
                    id = "owner",
                    name = "Surya",
                    isOwner = true,
                    voiceprint = verifier.extractVoiceprint(ownerTone)
                )
            )

            val ok = gate.verifyAndAuthorize(InputSource.VOICE, ownerTone, "open settings", isMediaActive = false)
            assertTrue(ok is GateResult.Authorized)
            ok as GateResult.Authorized
            assertNotNull(ok.score)
            assertEquals(SpeakerVerifier.SIMILARITY_THRESHOLD, ok.threshold)

            val denied = gate.verifyAndAuthorize(InputSource.VOICE, intruderTone, "open settings", isMediaActive = true)
            assertTrue(denied is GateResult.Denied)
            denied as GateResult.Denied
            assertEquals("UNKNOWN_SPEAKER", denied.reason)
            assertNotNull(denied.score)
            assertEquals(SpeakerVerifier.MEDIA_PLAYING_THRESHOLD, denied.threshold)
        } finally {
            dir.deleteRecursively()
        }
    }
}
