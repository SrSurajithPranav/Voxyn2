package com.voxyn.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.voxyn.utils.SimpleJson
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Clean-room HTTP client for a self-hosted neural voice/TTS server
 * (e.g. Piper HTTP, Kokoro-FastAPI, or VoiceStudio running on localhost / LAN).
 *
 * Compatible with OpenAI `/v1/audio/speech` and fallback `/synthesize` REST shapes,
 * returning standard 16-bit PCM WAV bytes with zero proprietary or GPL/AGPL dependencies.
 */
class HttpVoiceServerClient(
    private val baseUrlProvider: () -> String,
    override val serverName: String = "Local Voice Server"
) : ExternalVoiceServerClient {

    override suspend fun isReachable(): Boolean = withContext(Dispatchers.IO) {
        val base = normalizedBaseUrl() ?: return@withContext false
        for (path in listOf("/health", "/v1/models", "/")) {
            val ok = runCatching {
                val conn = (URL("$base$path").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1_500
                    readTimeout = 1_500
                }
                try {
                    conn.responseCode in 200..299
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(false)
            if (ok) return@withContext true
        }
        false
    }

    override suspend fun synthesize(text: String, voiceId: String?): ByteArray? = withContext(Dispatchers.IO) {
        val base = normalizedBaseUrl() ?: return@withContext null
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return@withContext null

        val openAiBody = buildSpeechPayload(cleanText, voiceId)
        val openAiBytes = postForAudio("$base/v1/audio/speech", openAiBody)
        if (openAiBytes != null) return@withContext openAiBytes

        // Fallback shape used by lightweight Piper / VoiceStudio servers
        postForAudio("$base/synthesize", openAiBody)
    }

    internal fun normalizedBaseUrl(): String? {
        val raw = baseUrlProvider().trim().trimEnd('/')
        if (raw.isBlank()) return null
        if (!raw.startsWith("http://") && !raw.startsWith("https://")) return null
        return raw
    }

    internal fun buildSpeechPayload(text: String, voiceId: String?): String = SimpleJson.stringify(
        buildMap {
            put("model", "kokoro")
            put("input", text)
            put("text", text)
            put("voice", voiceId?.takeIf { it.isNotBlank() } ?: "af_bella")
            put("response_format", "wav")
        }
    )

    private fun postForAudio(urlStr: String, jsonBody: String): ByteArray? = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 2_500
            readTimeout = 12_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            OutputStreamWriter(conn.outputStream).use { it.write(jsonBody) }
            if (conn.responseCode !in 200..299) {
                VoxynLogger.w("External voice server HTTP ${conn.responseCode} for $urlStr", TAG)
                return@runCatching null
            }
            val bytes = conn.inputStream.readBytes()
            bytes.takeIf { it.isNotEmpty() }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    /**
     * Plays an uncompressed 16-bit mono/stereo WAV payload received from [synthesize].
     */
    fun playWavBytes(wavBytes: ByteArray): Boolean {
        val parsed = parseWavHeader(wavBytes) ?: return false
        return runCatching {
            val channelConfig = if (parsed.channels == 1) {
                AudioFormat.CHANNEL_OUT_MONO
            } else {
                AudioFormat.CHANNEL_OUT_STEREO
            }
            val minBuf = AudioTrack.getMinBufferSize(
                parsed.sampleRate,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(parsed.pcmLength)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(parsed.sampleRate)
                        .setChannelMask(channelConfig)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(minBuf)
                .build()
            try {
                track.write(wavBytes, parsed.dataOffset, parsed.pcmLength)
                track.play()
                val durationMs = ((parsed.pcmLength.toLong() * 1000L) /
                    (parsed.sampleRate.toLong() * parsed.channels * 2L)).coerceIn(50L, 20_000L)
                Thread.sleep(durationMs)
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
            true
        }.getOrDefault(false)
    }

    internal data class WavInfo(val sampleRate: Int, val channels: Int, val dataOffset: Int, val pcmLength: Int)

    internal fun parseWavHeader(bytes: ByteArray): WavInfo? {
        if (bytes.size < 44) return null
        val riff = String(bytes, 0, 4, Charsets.US_ASCII)
        val wave = String(bytes, 8, 4, Charsets.US_ASCII)
        if (riff != "RIFF" || wave != "WAVE") return null
        val channels = ((bytes[23].toInt() and 0xFF) shl 8) or (bytes[22].toInt() and 0xFF)
        val sampleRate = ((bytes[27].toInt() and 0xFF) shl 24) or
            ((bytes[26].toInt() and 0xFF) shl 16) or
            ((bytes[25].toInt() and 0xFF) shl 8) or
            (bytes[24].toInt() and 0xFF)
        if (channels !in 1..2 || sampleRate !in 8_000..96_000) return null
        val offset = 44
        val pcmLength = bytes.size - offset
        if (pcmLength <= 0) return null
        return WavInfo(sampleRate, channels, offset, pcmLength)
    }

    companion object {
        private const val TAG = "VOICE_SERVER"
    }
}
