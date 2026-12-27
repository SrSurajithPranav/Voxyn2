package com.voxyn.utils

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxynLoggerTest {

    @After
    fun tearDown() {
        VoxynLogger.configure(isDebugBuild = false, context = null)
    }

    @Test
    fun `release build blocks downloads file sink and localhost http sink even if toggled on`() {
        VoxynLogger.configure(isDebugBuild = false, context = null)
        assertFalse(VoxynLogger.isDebugMode())
        assertFalse(VoxynLogger.isFileSinkEnabled())
        assertFalse(VoxynLogger.isHttpSinkEnabled())

        assertFalse(VoxynLogger.setFileSinkEnabled(null, true))
        assertFalse(VoxynLogger.setHttpSinkEnabled(null, true))
        assertFalse(VoxynLogger.isFileSinkEnabled())
        assertFalse(VoxynLogger.isHttpSinkEnabled())
    }

    @Test
    fun `debug build keeps external sinks disabled until explicitly opted in`() {
        VoxynLogger.configure(isDebugBuild = true, context = null)
        assertTrue(VoxynLogger.isDebugMode())
        assertFalse(VoxynLogger.isFileSinkEnabled())
        assertFalse(VoxynLogger.isHttpSinkEnabled())

        assertTrue(VoxynLogger.setFileSinkEnabled(null, true))
        assertTrue(VoxynLogger.isFileSinkEnabled())
        assertFalse(VoxynLogger.isHttpSinkEnabled())

        assertTrue(VoxynLogger.setHttpSinkEnabled(null, true))
        assertTrue(VoxynLogger.isHttpSinkEnabled())

        assertFalse(VoxynLogger.setFileSinkEnabled(null, false))
        assertFalse(VoxynLogger.setHttpSinkEnabled(null, false))
        assertFalse(VoxynLogger.isFileSinkEnabled())
        assertFalse(VoxynLogger.isHttpSinkEnabled())
    }

    @Test
    fun `release log formatter redacts transcripts and command params while preserving debug logs`() {
        val samples = listOf(
            """Transcript: "send whatsapp to amma i am late"""" to """Transcript: "[REDACTED]"""",
            """ASR: transcript = "open youtube"""" to """ASR: transcript = "[REDACTED]"""",
            """[REQUEST] "turn on bluetooth"""" to """[REQUEST] "[REDACTED]"""",
            """[NORM] "you tube" → "youtube"""" to """[NORM] "[REDACTED]" → "[REDACTED]"""",
            """No intent matched: 'secret passphrase'""" to """No intent matched: '[REDACTED]'""",
            """Intent: SEND_MESSAGE (0.9) params={contact=Amma, message=buy milk}""" to """Intent: SEND_MESSAGE (0.9) params={[REDACTED]}""",
            """[AI] General query: "what is my bank balance" (WEB)""" to """[AI] General query: "[REDACTED]" (WEB)""",
            """✓ Conversational response: "Your OTP is 1234"""" to """✓ Conversational response: "[REDACTED]"""",
            """Dropped self-echo transcript: "can't find contact"""" to """Dropped self-echo transcript: "[REDACTED]"""",
            """Executing command (mode=ACTIVE): "call dad"""" to """Executing command (mode=ACTIVE): "[REDACTED]""""
        )

        samples.forEach { (raw, expectedRedacted) ->
            assertEquals(raw, VoxynLogger.formatForLogcat(raw, isDebug = true))
            assertEquals(expectedRedacted, VoxynLogger.formatForLogcat(raw, isDebug = false))
        }
    }

    @Test
    fun `VoxynLogger regexes compile cleanly under strict Android ICU rules`() {
        val sample = """Intent: OPEN (1.0) params={app=YouTube} [NORM] "foo" -> "bar""""
        val redacted = VoxynLogger.formatForLogcat(sample, isDebug = false)
        assertTrue(redacted.contains("params={[REDACTED]}"))
    }
}
