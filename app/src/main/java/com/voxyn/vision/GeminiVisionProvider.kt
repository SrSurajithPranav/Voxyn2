package com.voxyn.vision

import com.voxyn.utils.SimpleJson
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/**
 * Free-tier BYOK multimodal vision provider powered by Google Gemini Flash
 * `generateContent` REST API. Uses [SimpleJson] so payload serialization and
 * parsing behave identically on Android and plain JVM unit tests.
 */
class GeminiVisionProvider(
    private val apiKey: String,
    private val model: String = "gemini-2.0-flash",
    private val endpointBase: String = DEFAULT_ENDPOINT_BASE
) : VisionProvider {

    override val name: String = "Gemini Vision ($model)"

    override suspend fun analyzeImage(
        imageBytes: ByteArray,
        mimeType: String,
        prompt: String
    ): VisionResult? = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank() || imageBytes.isEmpty() || imageBytes.size > MAX_IMAGE_BYTES) {
            return@withContext null
        }
        val cleanPrompt = prompt.trim().ifEmpty { "Describe what is on this screen concisely for a voice assistant." }
        val payload = buildRequestPayload(imageBytes, mimeType.ifBlank { "image/jpeg" }, cleanPrompt)
        val url = "$endpointBase/models/$model:generateContent?key=$cleanKey"

        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 25_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }

        try {
            OutputStreamWriter(conn.outputStream).use { it.write(payload) }
            val code = conn.responseCode
            if (code !in 200..299) {
                VoxynLogger.w("Gemini Vision HTTP $code", TAG)
                return@withContext null
            }
            val rawBody = conn.inputStream.bufferedReader().readText()
            parseGeminiResponse(rawBody)
        } catch (e: Exception) {
            VoxynLogger.w("Gemini Vision error: ${e.message}", TAG)
            null
        } finally {
            conn.disconnect()
        }
    }

    internal fun buildRequestPayload(
        imageBytes: ByteArray,
        mimeType: String,
        prompt: String
    ): String {
        val encoded = Base64.getEncoder().encodeToString(imageBytes)
        val body = mapOf(
            "contents" to listOf(
                mapOf(
                    "parts" to listOf(
                        mapOf("text" to "$SYSTEM_HINT\n\nRequest: $prompt"),
                        mapOf(
                            "inlineData" to mapOf(
                                "mimeType" to mimeType,
                                "data" to encoded
                            )
                        )
                    )
                )
            ),
            "generationConfig" to mapOf(
                "maxOutputTokens" to 220,
                "temperature" to 0.2
            )
        )
        return SimpleJson.stringify(body)
    }

    internal fun parseGeminiResponse(responseBody: String): VisionResult? {
        val root = runCatching { SimpleJson.parse(responseBody) }.getOrNull() as? Map<*, *> ?: return null
        val candidates = root["candidates"] as? List<*> ?: return null
        val first = candidates.firstOrNull() as? Map<*, *> ?: return null
        val content = first["content"] as? Map<*, *> ?: return null
        val parts = content["parts"] as? List<*> ?: return null
        val text = parts.mapNotNull { (it as? Map<*, *>)?.get("text")?.toString() }
            .joinToString(" ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (text.isBlank()) return null
        return VisionResult(answer = text, source = name)
    }

    companion object {
        private const val TAG = "VISION"
        const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
        private const val DEFAULT_ENDPOINT_BASE = "https://generativelanguage.googleapis.com/v1beta"
        private const val SYSTEM_HINT =
            "You are VOXYN's visual assistant. Answer concisely in 1-3 plain spoken sentences with exact visible text, prices, timings, or objects."
    }
}
