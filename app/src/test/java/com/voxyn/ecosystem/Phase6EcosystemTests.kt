package com.voxyn.ecosystem

import android.content.ContextWrapper
import com.voxyn.core.ActionStep
import com.voxyn.core.PhaseResult
import com.voxyn.core.VerificationOutcome
import com.voxyn.execution.Capability
import com.voxyn.execution.CapabilityRisk
import com.voxyn.execution.CapabilityValidator
import com.voxyn.gesture.AccelerometerGestureDetector
import com.voxyn.gesture.GestureEvent
import com.voxyn.mesh.LanNsdMeshTransport
import com.voxyn.mesh.MeshPacket
import com.voxyn.voice.HttpVoiceServerClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase6EcosystemTests {

    private fun fakeCap(
        id: String,
        actions: Set<String>,
        risk: CapabilityRisk = CapabilityRisk.LOW
    ): Capability = object : Capability {
        override val id: String = id
        override val supportedActions: Set<String> = actions
        override val riskLevel: CapabilityRisk = risk
        override val requiredPermissions: Set<String> = emptySet()
        override val requiresNetwork: Boolean = false
        override suspend fun execute(step: ActionStep) = PhaseResult.Success("ok")
        override suspend fun verify(step: ActionStep, executionResult: String) = VerificationOutcome.Success
    }

    @Test
    fun `capability validator catches invalid ids, duplicate actions, and risky low-risk declarations`() {
        val valid = fakeCap("notes", setOf("CREATE_NOTE"))
        val invalidId = fakeCap("Bad-Id", setOf("badAction"))
        val riskyLow = fakeCap("payments", setOf("PAY_BILL"), CapabilityRisk.LOW)
        val duplicate = fakeCap("notes2", setOf("CREATE_NOTE"))

        val healthyReport = CapabilityValidator.validateAll(listOf(valid))
        assertTrue(healthyReport.isHealthy)
        assertTrue(healthyReport.warnings.isEmpty())

        val badReport = CapabilityValidator.validateAll(listOf(valid, invalidId, riskyLow, duplicate))
        assertFalse(badReport.isHealthy)
        assertTrue(badReport.errors.any { it.contains("Bad-Id") })
        assertTrue(badReport.errors.any { it.contains("badAction") })
        assertTrue(badReport.errors.any { it.contains("CREATE_NOTE") })
        assertTrue(badReport.warnings.any { it.contains("PAY_BILL") })
    }

    @Test
    fun `http voice server client validates urls, formats payload, and parses wav header`() {
        val client = HttpVoiceServerClient(baseUrlProvider = { " http://127.0.0.1:8880/ " })
        assertEquals("http://127.0.0.1:8880", client.normalizedBaseUrl())

        val invalidScheme = HttpVoiceServerClient(baseUrlProvider = { "ftp://example.com" })
        assertNull(invalidScheme.normalizedBaseUrl())

        val payload = client.buildSpeechPayload("Hello Sir", "af_bella")
        assertTrue(payload.contains("\"input\":\"Hello Sir\""))
        assertTrue(payload.contains("\"voice\":\"af_bella\""))

        // Minimal 46-byte RIFF/WAVE mono 16kHz PCM buffer
        val wav = ByteArray(46)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(wav, 0)
        "WAVE".toByteArray(Charsets.US_ASCII).copyInto(wav, 8)
        wav[22] = 1; wav[23] = 0 // 1 channel (little endian)
        // 16000 Hz = 0x00003E80 (little endian: 80 3E 00 00)
        wav[24] = 0x80.toByte(); wav[25] = 0x3E; wav[26] = 0; wav[27] = 0
        val info = client.parseWavHeader(wav)
        assertNotNull(info)
        assertEquals(16_000, info?.sampleRate)
        assertEquals(1, info?.channels)
        assertEquals(2, info?.pcmLength)
        assertNull(client.parseWavHeader(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `lan nsd mesh transport encrypts and decrypts packets with AES GCM and rejects wrong keys`() {
        val sender = LanNsdMeshTransport(ContextWrapper(null), "p1", "Phone A", sharedPassphrase = "secret-room-key")
        val receiver = LanNsdMeshTransport(ContextWrapper(null), "p2", "Phone B", sharedPassphrase = "secret-room-key")
        val intruder = LanNsdMeshTransport(ContextWrapper(null), "p3", "Phone C", sharedPassphrase = "wrong-room-key")

        val packet = MeshPacket(senderId = "p1", payloadUtf8 = "Ping from Phone A", timestampMs = 123456789L)
        val wire = sender.encryptEnvelope(packet)
        assertFalse(wire.contains("Ping from Phone A"))

        val decoded = receiver.decryptEnvelope(wire)
        assertNotNull(decoded)
        assertEquals("p1", decoded?.senderId)
        assertEquals("Ping from Phone A", decoded?.payloadUtf8)
        assertEquals(123456789L, decoded?.timestampMs)

        assertNull(intruder.decryptEnvelope(wire))
        assertNull(receiver.decryptEnvelope(wire.replace("a", "b")))
    }

    @Test
    fun `accelerometer gesture detector distinguishes double shake and flip sleep with cooldown`() {
        val detector = AccelerometerGestureDetector()

        // Single shake spike alone must not trigger
        assertNull(detector.onSample(25f, 0f, 0f, 1_000L))
        // Second shake inside window triggers SHAKE_TO_WAKE
        assertEquals(GestureEvent.SHAKE_TO_WAKE, detector.onSample(25f, 0f, 0f, 1_300L))
        // Cooldown suppresses immediate retrigger
        assertNull(detector.onSample(25f, 0f, 0f, 1_500L))

        // After cooldown, face-up followed by 2 face-down samples triggers sleep
        assertNull(detector.onSample(0f, 0f, 9.8f, 5_000L))
        assertNull(detector.onSample(0f, 0f, -9.5f, 5_200L))
        assertEquals(GestureEvent.FLIP_FACE_DOWN_SLEEP, detector.onSample(0f, 0f, -9.5f, 5_400L))
    }
}
