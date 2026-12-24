package com.voxyn.memory

/**
 * Categories of personal facts extracted heuristically without invoking an LLM.
 */
enum class ExtractedMemoryCategory {
    IDENTITY,
    PREFERENCE,
    RELATIONSHIP,
    LOCATION,
    ROUTINE
}

data class ExtractedMemory(
    val category: ExtractedMemoryCategory,
    val note: String,
    val confidence: Float
)

/**
 * Zero-LLM heuristic extractor that captures high-confidence personal facts
 * shared casually during conversation (e.g., "my name is...", "I live in...",
 * "my favorite food is...").
 */
object ContextualMemoryExtractor {

    private data class PatternRule(
        val regex: Regex,
        val category: ExtractedMemoryCategory,
        val confidence: Float,
        val formatter: (MatchResult) -> String
    )

    private val rules = listOf(
        PatternRule(
            regex = Regex("\\bmy name is ([A-Za-z][A-Za-z\\s'-]{1,40})(?:[.,!?]|$)", RegexOption.IGNORE_CASE),
            category = ExtractedMemoryCategory.IDENTITY,
            confidence = 0.92f,
            formatter = { "User's name is ${it.groupValues[1].trim()}" }
        ),
        PatternRule(
            regex = Regex("\\bi live in ([A-Za-z][A-Za-z\\s'-]{1,50})(?:[.,!?]|$)", RegexOption.IGNORE_CASE),
            category = ExtractedMemoryCategory.LOCATION,
            confidence = 0.88f,
            formatter = { "User lives in ${it.groupValues[1].trim()}" }
        ),
        PatternRule(
            regex = Regex("\\bi am from ([A-Za-z][A-Za-z\\s'-]{1,50})(?:[.,!?]|$)", RegexOption.IGNORE_CASE),
            category = ExtractedMemoryCategory.LOCATION,
            confidence = 0.85f,
            formatter = { "User is from ${it.groupValues[1].trim()}" }
        ),
        PatternRule(
            regex = Regex("\\bmy favorite ([a-z\\s]{2,25}) is ([^.,!?]{2,50})(?:[.,!?]|$)", RegexOption.IGNORE_CASE),
            category = ExtractedMemoryCategory.PREFERENCE,
            confidence = 0.86f,
            formatter = {
                "User's favorite ${it.groupValues[1].trim().lowercase()} is ${it.groupValues[2].trim()}"
            }
        ),
        PatternRule(
            regex = Regex("\\bi (?:really )?(?:love|prefer|like) ([^.,!?]{2,50})(?:[.,!?]|$)", RegexOption.IGNORE_CASE),
            category = ExtractedMemoryCategory.PREFERENCE,
            confidence = 0.72f,
            formatter = { "User prefers ${it.groupValues[1].trim()}" }
        ),
        PatternRule(
            regex = Regex("\\bmy (mom|mother|dad|father|brother|sister|wife|husband|partner|boss|friend)'?s? name is ([A-Za-z][A-Za-z\\s'-]{1,40})(?:[.,!?]|$)", RegexOption.IGNORE_CASE),
            category = ExtractedMemoryCategory.RELATIONSHIP,
            confidence = 0.90f,
            formatter = {
                "User's ${it.groupValues[1].lowercase()} is named ${it.groupValues[2].trim()}"
            }
        ),
        PatternRule(
            regex = Regex("\\bi usually ([^.,!?]{3,60})(?:[.,!?]|$)", RegexOption.IGNORE_CASE),
            category = ExtractedMemoryCategory.ROUTINE,
            confidence = 0.75f,
            formatter = { "User usually ${it.groupValues[1].trim()}" }
        )
    )

    /**
     * Extracts candidate personal memories from [utterance] whose confidence is
     * at least [minConfidence].
     */
    fun extract(utterance: String, minConfidence: Float = 0.70f): List<ExtractedMemory> {
        val text = utterance.trim()
        if (text.length < 6) return emptyList()
        if (com.voxyn.security.SensitiveScreenGuard.containsSecret(text)) return emptyList()

        val results = mutableListOf<ExtractedMemory>()
        for (rule in rules) {
            if (rule.confidence < minConfidence) continue
            val match = rule.regex.find(text) ?: continue
            val note = rule.formatter(match).trim()
            if (note.isNotBlank()) {
                results.add(ExtractedMemory(rule.category, note, rule.confidence))
            }
        }
        return results
    }
}
