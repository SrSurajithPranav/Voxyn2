package com.voxyn.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderFallbackChainTest {

    @Test
    fun `falls back to second provider when first returns null`() = runBlocking {
        val first = object : AiProvider {
            override val name = "First"
            override suspend fun answer(question: String, conversationContext: String): AiResponse? = null
        }
        val second = object : AiProvider {
            override val name = "Second"
            override suspend fun answer(question: String, conversationContext: String): AiResponse =
                AiResponse("hello from second", "Second")
        }

        val chain = ProviderFallbackChain(listOf(first, second))
        val res = chain.answer("hi", "")
        assertEquals("hello from second", res?.text)
        assertEquals("Second", res?.source)
    }

    @Test
    fun `rate limited provider is skipped until cooldown expires`() = runBlocking {
        var now = 1_000L
        var firstCalls = 0
        val first = object : AiProvider {
            override val name = "Groq"
            override suspend fun answer(question: String, conversationContext: String): AiResponse? {
                firstCalls++
                if (firstCalls == 1) throw RuntimeException("HTTP 429 rate limit exceeded")
                return AiResponse("recovered", "Groq")
            }
        }
        val backup = object : AiProvider {
            override val name = "Claude"
            override suspend fun answer(question: String, conversationContext: String): AiResponse =
                AiResponse("from backup", "Claude")
        }

        val chain = ProviderFallbackChain(listOf(first, backup), clockMs = { now })

        // First call trips 429 on Groq and falls back to Claude
        assertEquals("from backup", chain.answer("q1", "")?.text)
        assertTrue(chain.isCoolingDown("Groq"))
        assertEquals(1, firstCalls)

        // Second call within 60s skips Groq completely
        now += 30_000L
        assertEquals("from backup", chain.answer("q2", "")?.text)
        assertEquals(1, firstCalls)

        // After cooldown expires, Groq is retried and succeeds
        now += 31_000L
        assertFalse(chain.isCoolingDown("Groq"))
        assertEquals("recovered", chain.answer("q3", "")?.text)
        assertEquals(2, firstCalls)
    }

    @Test
    fun `auth error triggers one hour cooldown`() {
        val cooldown = ProviderFallbackChain.classifyCooldownMs(IllegalStateException("HTTP 401 Unauthorized"))
        assertEquals(ProviderFallbackChain.COOLDOWN_AUTH_MS, cooldown)
    }

    @Test
    fun `returns null when all providers fail`() = runBlocking {
        val failing = object : AiProvider {
            override val name = "Down"
            override suspend fun answer(question: String, conversationContext: String): AiResponse? {
                throw RuntimeException("timeout")
            }
        }
        val chain = ProviderFallbackChain(listOf(failing))
        assertNull(chain.answer("hi", ""))
    }
}
