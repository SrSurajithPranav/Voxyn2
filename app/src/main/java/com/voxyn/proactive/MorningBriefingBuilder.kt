package com.voxyn.proactive

/**
 * Snapshot of daily inputs assembled for VOXYN's proactive briefing.
 * Kept pure so it can be unit-tested and reused across Voice, Island, and Notifications.
 */
data class BriefingContext(
    val hourOfDay: Int,
    val userHonorific: String = "Sir",
    val weatherSummary: String? = null,
    val openTodoCount: Int = 0,
    val nextReminderTitle: String? = null,
    val topHeadline: String? = null
)

data class MorningBriefing(
    val title: String,
    val spokenText: String
)

/**
 * Formats a concise, natural spoken briefing from available local/web signals.
 * Missing signals are omitted cleanly instead of guessing or fabricating.
 */
object MorningBriefingBuilder {

    fun build(context: BriefingContext): MorningBriefing {
        val greeting = when (context.hourOfDay) {
            in 4..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..21 -> "Good evening"
            else -> "Hello"
        }

        val sentences = mutableListOf("$greeting, ${context.userHonorific}.")

        context.weatherSummary?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sentences.add(ensurePeriod(it))
        }

        when {
            context.openTodoCount == 1 -> sentences.add("You have 1 pending task.")
            context.openTodoCount > 1 -> sentences.add("You have ${context.openTodoCount} pending tasks.")
        }

        context.nextReminderTitle?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sentences.add("Next up: ${ensurePeriod(it)}")
        }

        context.topHeadline?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sentences.add("Top headline: ${ensurePeriod(it)}")
        }

        return MorningBriefing(
            title = "$greeting Briefing",
            spokenText = sentences.joinToString(" ")
        )
    }

    private fun ensurePeriod(text: String): String =
        if (text.endsWith('.') || text.endsWith('!') || text.endsWith('?')) text else "$text."
}
