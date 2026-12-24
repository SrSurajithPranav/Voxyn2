package com.voxyn.ai

import com.voxyn.utils.VoxynLogger
import java.util.concurrent.ConcurrentHashMap

/**
 * Wraps an ordered list of [AiProvider] instances with per-provider cooldowns
 * so rate-limited (429), unauthorized (401/403), or failing providers are
 * temporarily skipped instead of stalling every request.
 */
class ProviderFallbackChain(
    private val providers: List<AiProvider>,
    private val clockMs: () -> Long = System::currentTimeMillis
) : CloudIntelligenceProvider {

    override val name: String = "FallbackChain(${providers.joinToString("->") { it.name }})"

    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()

    override suspend fun answer(question: String, conversationContext: String): AiResponse? {
        val now = clockMs()
        for (provider in providers) {
            val blockedUntil = cooldownUntilMs[provider.name] ?: 0L
            if (now < blockedUntil) {
                VoxynLogger.i("[AI] Skipping '${provider.name}' (cooldown ${(blockedUntil - now) / 1000}s remaining)", TAG)
                continue
            }

            try {
                val response = provider.answer(question, conversationContext)
                if (response != null && response.text.isNotBlank()) {
                    cooldownUntilMs.remove(provider.name)
                    return response
                }
            } catch (e: Throwable) {
                val cooldownMs = classifyCooldownMs(e)
                cooldownUntilMs[provider.name] = now + cooldownMs
                VoxynLogger.w(
                    "[AI] Provider '${provider.name}' failed (${e.message}); cooling down for ${cooldownMs / 1000}s",
                    TAG
                )
            }
        }
        return null
    }

    fun isCoolingDown(providerName: String): Boolean {
        val blockedUntil = cooldownUntilMs[providerName] ?: return false
        return clockMs() < blockedUntil
    }

    fun clearCooldowns() {
        cooldownUntilMs.clear()
    }

    companion object {
        private const val TAG = "AI_FALLBACK"
        const val COOLDOWN_RATE_LIMIT_MS = 60_000L
        const val COOLDOWN_AUTH_MS = 3_600_000L
        const val COOLDOWN_TRANSIENT_MS = 15_000L

        internal fun classifyCooldownMs(error: Throwable): Long {
            val msg = error.message.orEmpty()
            return when {
                msg.contains("401") || msg.contains("403") || msg.contains("unauthorized", ignoreCase = true) ->
                    COOLDOWN_AUTH_MS
                msg.contains("429") || msg.contains("rate limit", ignoreCase = true) ->
                    COOLDOWN_RATE_LIMIT_MS
                else -> COOLDOWN_TRANSIENT_MS
            }
        }
    }
}
