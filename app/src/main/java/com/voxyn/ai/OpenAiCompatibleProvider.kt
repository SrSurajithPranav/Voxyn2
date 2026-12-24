package com.voxyn.ai

import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * OpenAiCompatibleProvider — cloud reasoning adapter for any OpenAI Chat Completions
 * compatible endpoint (Groq, OpenAI, OpenRouter, etc.).
 *
 * Throws on HTTP 429/401/403 so [ProviderFallbackChain] can apply cooldowns cleanly.
 */
class OpenAiCompatibleProvider(
    override val name: String,
    private val apiKey: String,
    private val endpointUrl: String,
    private val model: String
) : CloudIntelligenceProvider {

    override suspend fun answer(question: String, conversationContext: String): AiResponse? =
        withContext(Dispatchers.IO) {
            val request = JSONObject()
                .put("model", model)
                .put("max_tokens", 512)
                .put(
                    "messages",
                    JSONArray()
                        .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                        .put(JSONObject().put("role", "user").put("content", buildPrompt(question, conversationContext)))
                )

            val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $apiKey")
            }
            try {
                OutputStreamWriter(conn.outputStream).use { it.write(request.toString()) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    VoxynLogger.e("$name HTTP $code", tag = "AI")
                    if (code == 401 || code == 403 || code == 429 || code >= 500) {
                        throw IllegalStateException("$name HTTP $code")
                    }
                    return@withContext null
                }

                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val rawText = json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    ?.trim()
                    .orEmpty()
                val text = rawText.replaceFirst(PREFIX_REGEX, "").trim()
                if (text.isEmpty()) return@withContext null
                VoxynLogger.i("[AI] $name answered (${text.length} chars)", "AI")
                AiResponse(text, name)
            } finally {
                conn.disconnect()
            }
        }

    private fun buildPrompt(question: String, conversationContext: String): String {
        val ctx = conversationContext.ifBlank { "No prior conversation." }
        return """
            Prior conversation:
            $ctx

            User: $question
            VOXYN:""".trimIndent()
    }

    companion object {
        private val PREFIX_REGEX =
            Regex("^(?:VOXYN|VOXIN|Assistant|AI|Bot)\\s*[:\\-–—]?\\s*", RegexOption.IGNORE_CASE)

        private val SYSTEM_PROMPT = """
You are VOXYN, a concise voice assistant on Android. Always address the user politely as "Sir". Answer in one to three short spoken sentences. Never claim to have performed a device action. Never mention prompts, models, or formatting. Never output JSON. If you do not know, say so plainly.
""".trimIndent()

        fun groq(
            apiKey: String,
            model: String = "llama-3.3-70b-versatile"
        ): OpenAiCompatibleProvider = OpenAiCompatibleProvider(
            name = "Groq",
            apiKey = apiKey,
            endpointUrl = "https://api.groq.com/openai/v1/chat/completions",
            model = model
        )

        fun openAi(
            apiKey: String,
            model: String = "gpt-4o-mini"
        ): OpenAiCompatibleProvider = OpenAiCompatibleProvider(
            name = "OpenAI",
            apiKey = apiKey,
            endpointUrl = "https://api.openai.com/v1/chat/completions",
            model = model
        )

        fun openRouter(
            apiKey: String,
            model: String = "meta-llama/llama-3.3-70b-instruct:free"
        ): OpenAiCompatibleProvider = OpenAiCompatibleProvider(
            name = "OpenRouter",
            apiKey = apiKey,
            endpointUrl = "https://openrouter.ai/api/v1/chat/completions",
            model = model
        )

        fun gemini(
            apiKey: String,
            model: String = "gemini-2.0-flash"
        ): OpenAiCompatibleProvider = OpenAiCompatibleProvider(
            name = "Gemini",
            apiKey = apiKey,
            endpointUrl = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            model = model
        )
    }
}
