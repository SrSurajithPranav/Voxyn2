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

    // Strong explicit greeting cues allowed to introduce wake targets.
    private val WAKE_CUES = setOf("hey", "hay", "hi", "ok", "okay", "hello", "he", "eh", "a", "hey,", "hi,")

    private val STRONG_WAKE_CUES = setOf("hey", "hay", "hi", "ok", "okay", "hello")

    private val OPTIONAL_FILLER_WORDS = setOf("um", "uh", "er", "ah", "oh")

    // Dedicated/non-dictionary tokens unambiguously representing "voxyn".
    private val STRICT_VOXYN_TOKENS = setOf(
        "voxyn", "voxin", "voxen", "voxon", "vaxin", "vaxon", "vauxin",
        "walkson", "walksin", "worksin",
        "woxen", "woxin", "woxon", "woxyn",
        "foxyn", "foxin", "foxen", "foxon", "fauxin",
        "boxyn", "boxin", "boxen", "boxon"
    )

    // Real English homophones emitted by Vosk/Parakeet when the user says "Hey VOXYN".
    // These NEVER trigger standalone without a wake prefix at the start of the utterance
    // and NEVER trigger wake+command inside arbitrary conversation.
    private val AMBIGUOUS_HOMOPHONE_TOKENS = setOf(
        "vaccine", "vixen", "oxygen", "boxing", "works", "walks", "walkin", "workin"
    )

    // Common English words that match phonetic distance-1 ("vksn") but are NOT VOXYN.
    private val ORDINARY_FALSE_POSITIVE_WORDS = setOf(
        "vaccine", "vaccines", "boxing", "oxygen", "watson", "voxel", "voxels", "vixen",
        "works", "walks", "walk", "work", "walking", "working", "vox", "fox", "box",
        "bison", "boston", "fix", "fixes", "mixin", "waxing", "wax", "waxes",
        "taxing", "fixing", "mixing", "person", "foster", "western"
    )

    // Exact standalone Parakeet transcripts captured on device for "Hey VOXYN" (no trailing speech).
    private val STANDALONE_WAKE_TRANSCRIPTS = setOf(
        "he walks in", "he works", "he works in",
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
     * Optional [confidence] (`0f..1f`) rejects low-confidence ambiguous homophone wakes.
     */
    fun evaluate(mode: ListeningMode, rawUtterance: String, confidence: Float = 1.0f): WakeDecision {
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
                    return if (confidence >= 0.45f) WakeDecision.WakeOnly else WakeDecision.IgnoreInStandby
                }

                // Single-token standalone wake only for unambiguous Voxyn phonetic tokens.
                if (tokens.size == 1 && isStrictVoxynTarget(tokens[0])) {
                    return WakeDecision.WakeOnly
                }

                val match = findWakeSpan(tokens) ?: return WakeDecision.IgnoreInStandby
                val (cueIndex, endIndex, strongCue, strictTarget) = match

                // Ignore wake cues buried mid-sentence unless preceded only by a brief filler ("um hey voxyn").
                val leadingOnlyFiller = (0 until cueIndex).all { tokens[it] in OPTIONAL_FILLER_WORDS }
                if (!leadingOnlyFiller) {
                    return WakeDecision.IgnoreInStandby
                }

                val remaining = tokens.drop(endIndex + 1).joinToString(" ").trim()

                // Weak cues ("he", "a", "eh") never trigger commands or non-initial phrases.
                if (!strongCue && (remaining.isNotEmpty() || cueIndex > 0)) {
                    return WakeDecision.IgnoreInStandby
                }

                // Ambiguous homophones ("hey vaccine", "hey boxing") only wake when spoken cleanly alone.
                if (!strictTarget) {
                    if (!strongCue || cueIndex > 0 || remaining.isNotEmpty() || confidence < 0.45f) {
                        return WakeDecision.IgnoreInStandby
                    }
                    return WakeDecision.WakeOnly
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
                if (match != null && match.cueIndex == 0 && match.strongCue && match.strictTarget) {
                    val remaining = tokens.drop(match.endIndex + 1).joinToString(" ").trim()
                    return if (remaining.isBlank()) WakeDecision.WakeOnly
                    else if (isSleepPhrase(remaining)) WakeDecision.EnterStandby
                    else WakeDecision.ExecuteActive(remaining)
                }
                WakeDecision.ExecuteActive(cleaned)
            }
        }
    }

    private data class WakeSpanMatch(
        val cueIndex: Int,
        val endIndex: Int,
        val strongCue: Boolean,
        val strictTarget: Boolean
    )

    /**
     * Finds `<wakeCue> <voxynLike>` (1 or 2 merged tokens, e.g. "hey voxyn", "hey walks in").
     */
    private fun findWakeSpan(tokens: List<String>): WakeSpanMatch? {
        for (i in 0 until tokens.size - 1) {
            val cue = tokens[i]
            if (cue !in WAKE_CUES) continue
            val isStrong = cue in STRONG_WAKE_CUES

            // Try 2-token merged form first (e.g. "walks in", "vox in", "box on", "work sin")
            if (i + 2 < tokens.size) {
                val pair = tokens[i + 1] + tokens[i + 2]
                if (isStrictVoxynTarget(pair)) {
                    return WakeSpanMatch(i, i + 2, isStrong, strictTarget = true)
                }
                if (isHomophoneTarget(pair)) {
                    return WakeSpanMatch(i, i + 2, isStrong, strictTarget = false)
                }
            }

            // Try 1-token form (e.g. "voxyn", "walkson", "woxen", "foxon", "vaccine")
            val single = tokens[i + 1]
            if (isStrictVoxynTarget(single)) {
                return WakeSpanMatch(i, i + 1, isStrong, strictTarget = true)
            }
            if (isHomophoneTarget(single)) {
                return WakeSpanMatch(i, i + 1, isStrong, strictTarget = false)
            }
        }
        return null
    }

    private fun isHomophoneTarget(rawToken: String): Boolean {
        val token = rawToken.lowercase().filter { it.isLetter() }
        return token in AMBIGUOUS_HOMOPHONE_TOKENS
    }

    /**
     * Unambiguous phonetic matcher for "voxyn" (excludes ordinary dictionary homophones).
     */
    internal fun isVoxynLike(rawToken: String): Boolean =
        isStrictVoxynTarget(rawToken) || isHomophoneTarget(rawToken)

    private fun isStrictVoxynTarget(rawToken: String): Boolean {
        val token = rawToken.lowercase().filter { it.isLetter() }
        if (token.length < 4 || token.length > 9) return false
        if (token in STRICT_VOXYN_TOKENS) return true
        if (token in ORDINARY_FALSE_POSITIVE_WORDS) return false

        val key = phoneticKey(token)
        if (key == "vksn" || key == "vksnm" || key == "vkn") return true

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
