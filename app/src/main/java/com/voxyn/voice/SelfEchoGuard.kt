package com.voxyn.voice

/**
 * Prevents VOXYN from feeding its own spoken TTS output back into the
 * command pipeline as a user utterance.
 */
object SelfEchoGuard {

    private val NON_ALNUM = Regex("[^a-z0-9\\s']")
    private val MULTI_SPACE = Regex("\\s+")

    /**
     * Returns true when [transcript] was captured during/immediately after TTS playback
     * or closely echoes [lastSpokenText].
     */
    fun isSelfEcho(
        transcript: String,
        lastSpokenText: String,
        msSinceTtsEnded: Long,
        isTtsSpeaking: Boolean,
        echoWindowMs: Long = 550L
    ): Boolean {
        if (isTtsSpeaking) return true
        val normTranscript = normalize(transcript)
        if (normTranscript.isBlank()) return false

        val recentEchoWindow = msSinceTtsEnded in 0L until echoWindowMs
        if (recentEchoWindow) return true

        val normSpoken = normalize(lastSpokenText)
        if (normSpoken.isBlank()) return false

        // Within 3 seconds of TTS finishing, reject fragments that literally match
        // what VOXYN just spoke (e.g., "couldn't find", "can't find", "listening sir").
        if (msSinceTtsEnded in 0L..3_000L) {
            if (normSpoken.contains(normTranscript) && normTranscript.length >= 4) {
                return true
            }
            val tWords = normTranscript.split(" ").filter { it.length >= 2 }
            val sWords = normSpoken.split(" ").filter { it.length >= 2 }.toSet()
            if (tWords.size >= 2) {
                val overlap = tWords.count { it in sWords }.toFloat() / tWords.size
                if (overlap >= 0.65f) return true
            }
        }
        return false
    }

    private fun normalize(text: String): String =
        text.lowercase()
            .replace("couldn't", "could not")
            .replace("can't", "can not")
            .replace("i'm", "i am")
            .replace(NON_ALNUM, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
}
