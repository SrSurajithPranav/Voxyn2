package com.voxyn.communication

/**
 * Deterministic safety guardrail preventing hallucinated or prompt-injected
 * outgoing message content.
 *
 * Before any consequential communication action executes, [isOwnWords] checks
 * that the message text actually originates from the user's raw utterance
 * rather than being fabricated or rewritten by a language model.
 */
object MessageGrounding {

    /**
     * Actions whose execution status must be spoken directly from the capability
     * result and never paraphrased or summarized by an LLM.
     */
    val SAYS_ITSELF_ACTIONS = setOf(
        "SEND_MESSAGE",
        "SEND_WHATSAPP_MESSAGE",
        "CALL_CONTACT"
    )

    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}\\s]")
    private val MULTI_SPACE = Regex("\\s+")

    /**
     * Returns true when every meaningful word in [messageText] appears in
     * [rawUserPrompt] (normalized case-insensitively with punctuation stripped).
     *
     * Blank messages return false. Short single-token or punctuation-only
     * differences are tolerated as long as every token is grounded.
     */
    fun isOwnWords(messageText: String, rawUserPrompt: String): Boolean {
        val messageTokens = tokenize(messageText)
        if (messageTokens.isEmpty()) return false
        val promptTokens = tokenize(rawUserPrompt).toSet()
        if (promptTokens.isEmpty()) return false
        return messageTokens.all { it in promptTokens }
    }

    /**
     * Returns the tokens from [messageText] that do not appear in [rawUserPrompt].
     * Useful for logging and explaining why a message was rejected.
     */
    fun ungroundedTokens(messageText: String, rawUserPrompt: String): List<String> {
        val promptTokens = tokenize(rawUserPrompt).toSet()
        return tokenize(messageText).filterNot { it in promptTokens }.distinct()
    }

    fun requiresDirectResultSpeech(action: String): Boolean =
        action.trim().uppercase() in SAYS_ITSELF_ACTIONS

    private fun tokenize(text: String): List<String> =
        text.lowercase()
            .replace(NON_ALNUM, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
            .split(" ")
            .filter { it.isNotBlank() }
}
