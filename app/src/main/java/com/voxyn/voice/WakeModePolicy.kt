package com.voxyn.voice

import kotlin.math.min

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

    private val WAKE_CUES = setOf("hey", "hay", "hi", "ok", "okay", "hello", "he", "eh", "a", "hey,", "hi,")

    private val STRONG_WAKE_CUES = setOf("hey", "hay", "hi", "ok", "okay", "hello")

    // Exact fast-path tokens known to represent "voxyn" across Vosk/Parakeet.
    private val KNOWN_VOXYN_TOKENS = setOf(
        "voxyn", "voxin", "voxen", "voxon", "vaxin", "vaxon", "vauxin",
        "walkson", "walksin", "walkin", "walks", "works", "worksin", "workin",
        "woxen", "woxin", "woxon", "woxyn",
        "foxyn", "foxin", "foxen", "foxon", "fauxin",
        "boxyn", "boxin", "boxen", "boxon", "boxing",
        "vaccine", "vixen", "voxel", "oxygen", "watson", "vox"
    )

    // Real standalone Parakeet transcripts captured on device for "Hey VOXYN".
    private val STANDALONE_WAKE_TRANSCRIPTS = setOf(
        "he walks in", "he walk in", "he works", "he works in", "he work in",
        "he box in", "he fox in", "he vox in", "he voxyn", "he walkson",
        "eh voxyn", "a voxyn", "hey works", "hey walkson"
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

    private val NON_ALNUM = Regex("[^a-z0-9\\s]")
    private val MULTI_SPACE = Regex("\\s+")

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
        val tokens = normalized.split(" ").filter { it.isNotBlank() }
        if (tokens.isEmpty()) {
            return if (mode == ListeningMode.STANDBY) WakeDecision.IgnoreInStandby
            else WakeDecision.ExecuteActive("")
        }

        return when (mode) {
            ListeningMode.STANDBY -> {
                if (normalized in STANDALONE_WAKE_TRANSCRIPTS) {
                    return WakeDecision.WakeOnly
                }

                // Check standalone "voxyn" (1 token) or "hey/hi/ok + <voxyn-like>" (1–2 tokens after cue)
                if (tokens.size == 1 && isVoxynLike(tokens[0])) {
                    return WakeDecision.WakeOnly
                }

                val match = findWakeSpan(tokens) ?: return WakeDecision.IgnoreInStandby
                val (cueIndex, endIndex, strongCue) = match

                // Weak cues ("he", "a", "eh") only wake when the whole utterance is just the wake phrase.
                val remaining = tokens.drop(endIndex + 1).joinToString(" ").trim()
                if (!strongCue && remaining.isNotEmpty()) {
                    return WakeDecision.IgnoreInStandby
                }
                if (cueIndex > 0 && !strongCue) {
                    return WakeDecision.IgnoreInStandby
                }

                if (remaining.isBlank()) {
                    WakeDecision.WakeOnly
                } else if (isSleepPhrase(remaining)) {
                    WakeDecision.EnterStandby
                } else {
                    WakeDecision.WakeAndExecute(remaining)
                }
            }

            ListeningMode.ACTIVE -> {
                if (isSleepPhrase(normalized)) {
                    return WakeDecision.EnterStandby
                }
                // Strip optional repeated "hey voxyn <command>" prefix while already active.
                val match = findWakeSpan(tokens)
                if (match != null && match.first == 0 && match.third) {
                    val remaining = tokens.drop(match.second + 1).joinToString(" ").trim()
                    return if (remaining.isBlank()) WakeDecision.WakeOnly
                    else if (isSleepPhrase(remaining)) WakeDecision.EnterStandby
                    else WakeDecision.ExecuteActive(remaining)
                }
                WakeDecision.ExecuteActive(cleaned)
            }
        }
    }

    /**
     * Finds `<wakeCue> <voxynLike>` (where the target can be 1 or 2 merged tokens,
     * e.g. "hey voxyn", "hey walkson", "hey walks in", "he works in").
     * Returns Triple(cueIndex, lastMatchedTokenIndex, isStrongCue).
     */
    private fun findWakeSpan(tokens: List<String>): Triple<Int, Int, Boolean>? {
        for (i in 0 until tokens.size - 1) {
            val cue = tokens[i]
            if (cue !in WAKE_CUES) continue
            val isStrong = cue in STRONG_WAKE_CUES

            // Try 2-token merged form first (e.g. "walks in", "vox in", "box on", "work sin")
            if (i + 2 < tokens.size) {
                val pair = tokens[i + 1] + tokens[i + 2]
                if (isVoxynLike(pair)) {
                    return Triple(i, i + 2, isStrong)
                }
            }

            // Try 1-token form (e.g. "voxyn", "walkson", "woxen", "foxon", "vaccine")
            if (isVoxynLike(tokens[i + 1])) {
                return Triple(i, i + 1, isStrong)
            }
        }
        return null
    }

    /**
     * Phonetic fuzzy matcher for "voxyn" (v/w/f/b + short vowel + k/ks/x + optional s + n/m).
     * Eliminates whack-a-mole hardcoding across Vosk, Parakeet, and Indian/US accents.
     */
    internal fun isVoxynLike(rawToken: String): Boolean {
        val token = rawToken.lowercase().filter { it.isLetter() }
        if (token.length < 3 || token.length > 9) return false
        if (token in KNOWN_VOXYN_TOKENS) return true

        val key = phoneticKey(token)
        // Canonical key for "voxyn" is "vksn" (also matches "vks", "wksn" -> normalized to "vksn")
        if (key == "vksn" || key == "vks" || key == "vksnm" || key == "vkn") return true

        // Allow edit distance 1 against canonical phonetic form for 4+ char words starting with v/w/f/b
        val first = token[0]
        if (first in setOf('v', 'w', 'f', 'b') && key.length in 3..5) {
            if (levenshtein(key, "vksn") <= 1) return true
        }
        return false
    }

    private fun phoneticKey(word: String): String {
        val normalized = word
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("x", "ks")
            .replace("z", "s")
            .replace("c", "k")
            .replace("q", "k")
            .replace("l", "") // drops silent 'l' in "walkson" / "walks"
            .replace("r", "") // softens 'r' in "works"

        val sb = StringBuilder()
        for (i in normalized.indices) {
            val ch = normalized[i]
            val mapped = when {
                i == 0 && ch in setOf('v', 'w', 'f', 'b') -> 'v'
                ch in setOf('a', 'e', 'i', 'o', 'u', 'y', 'h') -> continue
                ch == 'm' -> 'n'
                else -> ch
            }
            if (sb.isEmpty() || sb.last() != mapped) {
                sb.append(mapped)
            }
        }
        return sb.toString()
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            curr.copyInto(prev)
        }
        return prev[b.length]
    }

    internal fun isSleepPhrase(normalized: String): Boolean {
        val text = normalized.trim()
        return SLEEP_PHRASES.any { phrase ->
            text == phrase || text == "ok $phrase" || text == "please $phrase" || text == "hey voxyn $phrase"
        }
    }

    private fun normalizeForMatch(text: String): String =
        text.lowercase()
            .replace(NON_ALNUM, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
}
