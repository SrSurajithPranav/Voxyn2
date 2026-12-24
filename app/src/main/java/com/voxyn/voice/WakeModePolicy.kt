package com.voxyn.voice

/**
 * Google-Voice-Access-style listening mode:
 * - [STANDBY]: microphone stays open quietly waiting for "Hey VOXYN".
 * - [ACTIVE]: every spoken command runs immediately without repeating the wake phrase,
 *   staying active until the user says a turn-off/sleep phrase.
 */
enum class ListeningMode {
    STANDBY,
    ACTIVE
}

sealed class WakeDecision {
    /** Stay in STANDBY and ignore this utterance. */
    object IgnoreInStandby : WakeDecision()

    /** Transition STANDBY -> ACTIVE (wake phrase heard without a trailing command). */
    object WakeOnly : WakeDecision()

    /** Transition STANDBY -> ACTIVE and immediately execute [command]. */
    data class WakeAndExecute(val command: String) : WakeDecision()

    /** Execute [command] directly while staying in ACTIVE mode. */
    data class ExecuteActive(val command: String) : WakeDecision()

    /** Transition ACTIVE -> STANDBY (user asked to turn off / sleep). */
    object EnterStandby : WakeDecision()
}

object WakeModePolicy {

    // Covers exact "hey voxyn" plus real English dictionary sound-alikes Vosk/Parakeet emit.
    private val WAKE_TOKEN =
        "(?:voxyn|voxin|voxen|vox\\s*in|vox\\s*on|vox\\s*sin|vax\\s*in|vaccine|boxing|box\\s*in|box\\s*on|boxyn|fox\\s*in|fox\\s*on|foxyn|faux\\s*in|vixen|voxel|oxygen|walks?\\s*in|walk\\s*sin|works?\\s*in|work\\s*sin)"

    private val WAKE_PHRASE_REGEX = Regex(
        "^(?:hey|hay|hi|ok|okay|hello)?\\s*$WAKE_TOKEN\\b[\\s,.:;!?-]*",
        RegexOption.IGNORE_CASE
    )

    private val WAKE_PHRASE_ANYWHERE_REGEX = Regex(
        "\\b(?:hey|hay|hi|ok|okay)\\s+$WAKE_TOKEN\\b[\\s,.:;!?-]*",
        RegexOption.IGNORE_CASE
    )

    // Real Parakeet transcripts captured on device for standalone "Hey VOXYN"
    // (only trigger when spoken alone so normal sentences like "he works at Google" are ignored).
    private val STANDALONE_WAKE_TRANSCRIPTS = setOf(
        "he walks in",
        "he walk in",
        "he works",
        "he works in",
        "he work in",
        "he box in",
        "he fox in",
        "he vox in",
        "he voxyn",
        "eh voxyn",
        "a voxyn",
        "hey works"
    )

    private val SLEEP_PHRASES = listOf(
        "turn off",
        "turn off voxyn",
        "turn off listening",
        "stop listening",
        "go to sleep",
        "sleep voxyn",
        "voxyn sleep",
        "voxyn stop",
        "voxyn off",
        "pause listening",
        "mute yourself",
        "bye voxyn",
        "goodbye voxyn",
        "good night voxyn"
    )

    private val NORMALIZE_SPACE = Regex("\\s+")
    private val TRAILING_PUNCT = Regex("[.,!?]+$")

    /**
     * Evaluates an utterance against the current [mode] and returns the next transition.
     */
    fun evaluate(mode: ListeningMode, rawUtterance: String): WakeDecision {
        val cleaned = rawUtterance.trim()
        if (cleaned.isEmpty()) {
            return if (mode == ListeningMode.STANDBY) WakeDecision.IgnoreInStandby
            else WakeDecision.ExecuteActive("")
        }

        val normalized = normalizeForMatch(cleaned)

        return when (mode) {
            ListeningMode.STANDBY -> {
                if (normalized in STANDALONE_WAKE_TRANSCRIPTS) {
                    return WakeDecision.WakeOnly
                }
                val match = WAKE_PHRASE_ANYWHERE_REGEX.find(cleaned)
                    ?: WAKE_PHRASE_REGEX.find(cleaned)
                    ?: return WakeDecision.IgnoreInStandby

                // Require an explicit wake cue unless the user literally said just "voxyn".
                val hasWakeCue = match.value.contains(Regex("\\b(?:hey|hay|hi|ok|okay|hello)\\b", RegexOption.IGNORE_CASE))
                val trailing = cleaned.substring(match.range.last + 1).trim().trimStart(',', ':', ';', '-', ' ')
                if (!hasWakeCue && trailing.isNotEmpty()) {
                    return WakeDecision.IgnoreInStandby
                }
                if (!hasWakeCue && normalized !in setOf("voxyn", "voxin", "voxen", "vox in")) {
                    return WakeDecision.IgnoreInStandby
                }

                if (trailing.isBlank()) {
                    WakeDecision.WakeOnly
                } else {
                    val trailingNorm = normalizeForMatch(trailing)
                    if (isSleepPhrase(trailingNorm)) WakeDecision.EnterStandby
                    else WakeDecision.WakeAndExecute(trailing)
                }
            }

            ListeningMode.ACTIVE -> {
                if (isSleepPhrase(normalized)) {
                    return WakeDecision.EnterStandby
                }
                // If user repeats "hey voxyn <command>" while already active, strip the prefix cleanly.
                val prefixMatch = WAKE_PHRASE_REGEX.find(cleaned)
                if (prefixMatch != null && prefixMatch.range.first == 0) {
                    val hasCue = prefixMatch.value.contains(Regex("\\b(?:hey|hay|hi|ok|okay|hello)\\b", RegexOption.IGNORE_CASE))
                    if (hasCue) {
                        val stripped = cleaned.substring(prefixMatch.range.last + 1).trim()
                        return if (stripped.isBlank()) WakeDecision.WakeOnly
                        else if (isSleepPhrase(normalizeForMatch(stripped))) WakeDecision.EnterStandby
                        else WakeDecision.ExecuteActive(stripped)
                    }
                }
                WakeDecision.ExecuteActive(cleaned)
            }
        }
    }

    internal fun isSleepPhrase(normalized: String): Boolean {
        val text = normalized.trim()
        return SLEEP_PHRASES.any { phrase ->
            text == phrase || text == "ok $phrase" || text == "please $phrase" || text == "hey voxyn $phrase"
        }
    }

    private fun normalizeForMatch(text: String): String =
        text.lowercase()
            .replace(TRAILING_PUNCT, "")
            .replace(NORMALIZE_SPACE, " ")
            .trim()
}
