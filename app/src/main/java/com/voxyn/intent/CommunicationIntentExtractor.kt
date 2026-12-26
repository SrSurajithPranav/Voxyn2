package com.voxyn.intent

/**
 * Pure-Kotlin communication intent parameter extractor separated from IntentRouter.
 */
object CommunicationIntentExtractor {

    val COMMUNICATION_ACTIONS = setOf(
        "SEND_MESSAGE", "SEND_WHATSAPP_MESSAGE", "MESSAGE_GROUP",
        "CONTACT_LOOKUP", "SEND_UNSUPPORTED_CHANNEL"
    )

    fun extract(
        action: String,
        match: MatchResult,
        patternIndex: Int
    ): Map<String, String> = when (action) {
        "MESSAGE_GROUP" -> mapOf(
            "group" to (match.groupValues.getOrNull(1)?.trim()?.removePrefix("the ") ?: ""),
            "message" to (match.groupValues.getOrNull(2)?.trim() ?: "")
        )
        "SEND_WHATSAPP_MESSAGE" -> when (patternIndex) {
            5 -> mapOf(
                "channel" to "whatsapp",
                "message" to (match.groupValues.getOrNull(1)?.trim() ?: "")
            )
            else -> buildMap {
                put("channel", "whatsapp")
                (match.groupValues.getOrNull(1)?.trim() ?: "").takeIf { it.isNotEmpty() }?.let { put("recipient", it) }
                (match.groupValues.getOrNull(2)?.trim() ?: "").takeIf { it.isNotEmpty() }?.let { put("message", it) }
            }
        }
        "SEND_MESSAGE" -> when {
            match.groupValues.size == 2 && match.value.lowercase().let {
                it.startsWith("text saying") || it.startsWith("text that") ||
                    it.startsWith("message saying") || it.startsWith("message that")
            } -> mapOf("message" to (match.groupValues.getOrNull(1)?.trim() ?: ""))
            match.value.lowercase().startsWith("send this to ") -> mapOf(
                "channel" to "sms",
                "recipient" to (match.groupValues.getOrNull(1)?.trim() ?: ""),
                "message" to "<screen>"
            )
            else -> buildMap {
                put("channel", "sms")
                (match.groupValues.getOrNull(1)?.trim() ?: "").takeIf { it.isNotEmpty() }?.let { put("recipient", it) }
                (match.groupValues.getOrNull(2)?.trim() ?: "").takeIf { it.isNotEmpty() }?.let { put("message", it) }
            }
        }
        "SEND_UNSUPPORTED_CHANNEL" -> mapOf(
            "channel" to (match.groupValues.getOrNull(1)?.trim() ?: ""),
            "recipient" to (match.groupValues.getOrNull(2)?.trim() ?: ""),
            "message" to (match.groupValues.getOrNull(3)?.trim() ?: "")
        )
        "CONTACT_LOOKUP" -> mapOf(
            "contact" to (match.groupValues.getOrNull(1)?.trim() ?: "")
        )
        else -> emptyMap()
    }
}
