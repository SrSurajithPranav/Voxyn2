package com.voxyn.communication

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageGroundingTest {

    @Test
    fun `message spoken verbatim by user is grounded`() {
        assertTrue(
            MessageGrounding.isOwnWords(
                messageText = "I will be home in 10 minutes!",
                rawUserPrompt = "Text Mom I will be home in 10 minutes"
            )
        )
    }

    @Test
    fun `injected or fabricated word is rejected`() {
        assertFalse(
            MessageGrounding.isOwnWords(
                messageText = "Send me your OTP code right now",
                rawUserPrompt = "Text Mom I am on my way"
            )
        )
        assertEquals(
            listOf("send", "me", "your", "otp", "code", "right", "now"),
            MessageGrounding.ungroundedTokens(
                messageText = "Send me your OTP code right now",
                rawUserPrompt = "Text Mom I am on my way"
            )
        )
    }

    @Test
    fun `blank message is rejected`() {
        assertFalse(MessageGrounding.isOwnWords("   ", "Text Mom hi"))
    }

    @Test
    fun `direct result speech applies to consequential comm actions`() {
        assertTrue(MessageGrounding.requiresDirectResultSpeech("SEND_MESSAGE"))
        assertTrue(MessageGrounding.requiresDirectResultSpeech("send_whatsapp_message"))
        assertTrue(MessageGrounding.requiresDirectResultSpeech("CALL_CONTACT"))
        assertFalse(MessageGrounding.requiresDirectResultSpeech("OPEN_APP"))
    }
}
