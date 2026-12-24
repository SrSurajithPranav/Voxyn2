package com.voxyn.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfEchoGuardTest {

    @Test
    fun `drops transcript captured while TTS is speaking`() {
        assertTrue(
            SelfEchoGuard.isSelfEcho(
                transcript = "can't find",
                lastSpokenText = "I couldn't find a contact named A.",
                msSinceTtsEnded = 0L,
                isTtsSpeaking = true
            )
        )
    }

    @Test
    fun `drops transcript inside immediate echo tail window`() {
        assertTrue(
            SelfEchoGuard.isSelfEcho(
                transcript = "anything",
                lastSpokenText = "Listening, Sir.",
                msSinceTtsEnded = 250L,
                isTtsSpeaking = false
            )
        )
    }

    @Test
    fun `drops recent high-overlap echo fragment of VOXYN response`() {
        assertTrue(
            SelfEchoGuard.isSelfEcho(
                transcript = "can't find",
                lastSpokenText = "I couldn't find a contact named A.",
                msSinceTtsEnded = 1_200L,
                isTtsSpeaking = false
            )
        )
        assertTrue(
            SelfEchoGuard.isSelfEcho(
                transcript = "couldn't find a contact named",
                lastSpokenText = "I couldn't find a contact named Amma.",
                msSinceTtsEnded = 1_500L,
                isTtsSpeaking = false
            )
        )
    }

    @Test
    fun `allows distinct user command after echo tail settles`() {
        assertFalse(
            SelfEchoGuard.isSelfEcho(
                transcript = "send a whatsapp message to amma",
                lastSpokenText = "Listening, Sir.",
                msSinceTtsEnded = 800L,
                isTtsSpeaking = false
            )
        )
    }
}
