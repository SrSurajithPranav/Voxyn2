package com.voxyn.voice

/**
 * Optional HTTP contract for a user-hosted local neural TTS/cloning server
 * (e.g., self-hosted Piper, Kokoro, or VoiceStudio running on the user's own PC).
 *
 * Clean-room interface only — no AGPL/GPL libraries are bundled in VOXYN.
 */
interface ExternalVoiceServerClient {
    val serverName: String
    suspend fun isReachable(): Boolean
    suspend fun synthesize(text: String, voiceId: String? = null): ByteArray?
}
