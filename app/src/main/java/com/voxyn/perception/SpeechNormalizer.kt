package com.voxyn.perception

import com.voxyn.utils.VoxynLogger

/**
 * SpeechNormalizationLayer — turns raw STT transcripts into a canonical request.
 *
 * Vosk's small offline model and user pronunciation patterns (such as rhotacism,
 * where "R" sounds can be softened or confused with "W" or "D", e.g. "you do" for YouTube,
 * "hunger books" for HungerBox, "chat jeep tee" for ChatGPT) require a deterministic,
 * context-aware normalization before intent routing.
 *
 * Pipeline: raw STT → text cleanup → phonetic/rhotacism normalization → app/entity matching → canonical request.
 */
class SpeechNormalizer(private val appNameResolver: AppNameResolver) {

    data class PhoneticRule(
        val canonical: String,
        val patterns: List<Regex>
    )

    data class ScopedRewriteRule(
        val pattern: Regex,
        val replacement: String
    )

    data class NormalizationResult(
        val rawCleaned: String,
        val canonical: String,
        val alternatives: List<String> = emptyList()
    )

    companion object {
        // Phonetic/ASR errors that have no ordinary unrelated English meaning in voice commands.
        private val UNAMBIGUOUS_PHONETIC_RULES = listOf(
            PhoneticRule(
                canonical = "chatgpt",
                patterns = listOf(
                    Regex("\\bchat\\s*(?:gee\\s*pee\\s*tee|jeep\\s*tee|gp\\s*tea|gbt|gpt|g\\s*p\\s*t)\\b"),
                    Regex("\\bchad\\s*gpt\\b"),
                    Regex("\\bchatgpt\\b")
                )
            ),
            PhoneticRule(
                canonical = "youtube",
                patterns = listOf(
                    Regex("\\b(?:you\\s*tube|u\\s*tube|you\\s*toob|yeetube|youdou|youto|yodo)\\b"),
                    Regex("\\byoutube\\b")
                )
            ),
            PhoneticRule(
                canonical = "whatsapp",
                patterns = listOf(
                    Regex("\\b(?:whats\\s*app|what\\s*sap|watts?\\s*app|wasapp|watsapp)\\b"),
                    Regex("^what's\\s+app$"),
                    Regex("\\bwhatsapp\\b")
                )
            ),
            PhoneticRule(
                canonical = "hungerbox",
                patterns = listOf(
                    Regex("\\b(?:hunger\\s*books|hungry\\s*box|hunger\\s*box|hungerbooks|hungrybox)\\b"),
                    Regex("\\bhungerbox\\b")
                )
            ),
            PhoneticRule(
                canonical = "instagram",
                patterns = listOf(
                    Regex("\\b(?:instagaram|istagram|insta\\s*gram|in\\s*stagram|in\\s*sta|insta|instag)\\b"),
                    Regex("^in\\s+settlement$"),
                    Regex("^(open|launch|start|go\\s+to)\\s+(?:instant|in\\s+settlement|in\\s+star|in\\s+store)$"),
                    Regex("\\binstagram\\b")
                )
            ),
            PhoneticRule(
                canonical = "location",
                patterns = listOf(
                    Regex("\\b(?:lo\\s*cation|low\\s*cation|no\\s*cation|locate\\s*in|loca\\s*tion)\\b")
                )
            ),
            PhoneticRule(
                canonical = "mobile data",
                patterns = listOf(
                    Regex("\\b(?:mobile\\s*date|mobile\\s*day\\s*ta|mob\\s*data|cellular\\s*date|mobile\\s*deta)\\b")
                )
            ),
            PhoneticRule(
                canonical = "hotspot",
                patterns = listOf(
                    Regex("\\b(?:hot\\s*spot|hot\\s*sport|heart\\s*spot|pots\\s*pot)\\b")
                )
            ),
            PhoneticRule(
                canonical = "airplane mode",
                patterns = listOf(
                    Regex("\\b(?:aero\\s*plane\\s*mode|aeroplane\\s*mode|air\\s*plane\\s*mode|flight\\s*mode)\\b")
                )
            ),
            PhoneticRule(
                canonical = "do not disturb",
                patterns = listOf(
                    Regex("\\b(?:dnd|d\\s*and\\s*d|d\\s*n\\s*d|don't\\s*disturb)\\b")
                )
            ),
            PhoneticRule(
                canonical = "auto rotate",
                patterns = listOf(
                    Regex("\\b(?:auto\\s*rotation|screen\\s*rotation|rotate\\s*screen|auto\\s*rotate)\\b")
                )
            ),
            PhoneticRule(
                canonical = "battery saver",
                patterns = listOf(
                    Regex("\\b(?:power\\s*saver|power\\s*saving|battery\\s*saving)\\b")
                )
            ),
            PhoneticRule(
                canonical = "wifi",
                patterns = listOf(
                    Regex("\\b(?:wi\\s*fi|why\\s*fi|why\\s*fly)\\b")
                )
            ),
            PhoneticRule(
                canonical = "bluetooth",
                patterns = listOf(
                    Regex("\\b(?:blue\\s*tooth|blue\\s*truth|blue\\s*to)\\b")
                )
            ),
            PhoneticRule(
                canonical = "flashlight",
                patterns = listOf(
                    Regex("\\b(?:flash\\s*light|flashing\\s*light)\\b")
                )
            )
        )

        // Context-aware rewrites: ONLY apply when governed by an app/messaging/toggle verb
        // so normal conversational speech ("I like your job", "lock up the door", "hey wassup") stays intact.
        private val CONTEXT_SCOPED_RULES = listOf(
            // "open your job" / "play on you do" -> YouTube
            ScopedRewriteRule(
                pattern = Regex("\\b(open|launch|start|go\\s+to|close|play|watch|search|find|check|on|in|via|using)\\s+(?:your\\s*job|ur\\s*job|you\\s*do|your\\s*do|your\\s*due|your\\s*dew)\\b"),
                replacement = "$1 youtube"
            ),
            // "open wassup" / "send on wassup" -> WhatsApp
            ScopedRewriteRule(
                pattern = Regex("\\b(open|launch|start|go\\s+to|close|send|message|msg|text|call|reply|check|on|in|via|using)\\s+(?:wassup|whatsup|what's\\s+up)\\b"),
                replacement = "$1 whatsapp"
            ),
            // "open twitter" / "post on tweeter" -> X
            ScopedRewriteRule(
                pattern = Regex("\\b(open|launch|start|go\\s+to|close|post|search|check|on|in|via|using)\\s+(?:twitter|tweeter|twatter)\\b"),
                replacement = "$1 x"
            ),
            // "turn on lock up" / "disable lock up" -> location (never "lock up the house")
            ScopedRewriteRule(
                pattern = Regex("\\b(turn\\s+on|turn\\s+off|switch\\s+on|switch\\s+off|enable|disable|toggle|activate|deactivate|check|my)\\s+lock\\s*up\\b"),
                replacement = "$1 location"
            )
        )
    }

    fun normalizeWithAlternatives(raw: String): NormalizationResult {
        val original = raw.trim().lowercase()
        var t = original

        // Stage 1: Safe cleanup & wake residue removal
        t = t.replace("[unk]", " ").replace(Regex("\\s+"), " ").trim()
        t = t.trimEnd('.', '?', '!', ',', ';').trim()
        t = t.replace(Regex("^\\s*(hey|hi|okay)\\s+voxyn[,.!]?\\s*"), "")
        t = t.replace(Regex("^\\s*voxyn[,.!]?\\s*"), "")
        val rawCleaned = t

        // Vosk hears "opening/opened" for "open"
        t = t.replace(Regex("^opening\\s+"), "open ")
        t = t.replace(Regex("^opened\\s+"), "open ")

        // Stage 2: Unambiguous phonetic cleanup
        for (rule in UNAMBIGUOUS_PHONETIC_RULES) {
            for (pattern in rule.patterns) {
                t = t.replace(pattern, rule.canonical)
            }
        }

        // Stage 3: Intent-scoped phonetic rewrites
        for (rule in CONTEXT_SCOPED_RULES) {
            t = t.replace(rule.pattern, rule.replacement)
        }

        // Spoken numbers to digits
        t = t.replace(Regex("\\bzero\\b"), "0")
            .replace(Regex("\\bten\\b"), "10")
            .replace(Regex("\\btwenty\\b"), "20")
            .replace(Regex("\\bthirty\\b"), "30")
            .replace(Regex("\\bforty\\b"), "40")
            .replace(Regex("\\bfifty\\b"), "50")
            .replace(Regex("\\bsixty\\b"), "60")
            .replace(Regex("\\bseventy\\b"), "70")
            .replace(Regex("\\beighty\\b"), "80")
            .replace(Regex("\\bninety\\b"), "90")
            .replace(Regex("\\bhundred\\b"), "100")

        // "open the/a X" and trailing politeness
        t = t.replace(Regex("^open\\s+(?:the|a|an)\\s+"), "open ")
        t = t.replace(Regex("^open\\s+(.+?)\\s+(?:please|pls|for\\s+me)\\s*$"), "open $1")

        // Toggle words usually mean the system setting, not an app
        t = t.replace(Regex("^open\\s+(wifi|wi\\s*fi)$"), "turn on wifi")
        t = t.replace(Regex("^open\\s+bluetooth$"), "turn on bluetooth")
        t = t.replace(Regex("^open\\s+flashlight$"), "turn on flashlight")
        t = t.replace(Regex("^open\\s+torch$"), "turn on flashlight")

        // "when/and/in instagram" is usually a mis-heard "open instagram".
        val altOpen = Regex("^(when|and|in|wanna|want to)\\s+(.+)$").find(t)
        if (altOpen != null) {
            val spoken = altOpen.groupValues[2].trim()
            val label = appNameResolver.resolveLabel(spoken)
            if (label != null) {
                t = "open $label"
            }
        }

        // Guess app names against the catalog of installed apps before routing.
        val open = Regex("^(open|launch|start|go to)\\s+(.+)$").find(t)
        if (open != null) {
            val spoken = open.groupValues[2].trim()
            val label = appNameResolver.resolveLabel(spoken)
            if (label != null) {
                val prefix = open.groupValues[1].trim()
                t = if (prefix == "go to") "go to $label" else "$prefix $label"
            }
        }

        // A bare app name ("whatsapp") means "open whatsapp".
        if (!t.contains(" ")) {
            val label = appNameResolver.resolveLabel(t)
            if (label != null) {
                t = "open $label"
            }
        }

        val canonical = t.trim()
        val alts = if (canonical != rawCleaned && rawCleaned.isNotEmpty()) listOf(rawCleaned) else emptyList()
        return NormalizationResult(rawCleaned = rawCleaned, canonical = canonical, alternatives = alts)
    }

    fun normalize(raw: String): String {
        val original = raw.trim().lowercase()
        val result = normalizeWithAlternatives(raw).canonical
        if (result != original) {
            VoxynLogger.i("[NORM] \"$original\" → \"$result\"", "NORM")
        }
        return result
    }
}
