package com.voxyn.proactive

/**
 * Lightweight student/deadline parser inspired by potlakai's Nūs Desktop & Companion.
 * Extracts upcoming deadlines from plain notes/voice reminders for MorningBriefingBuilder.
 */
data class StudyDeadline(
    val title: String,
    val dueLabel: String
)

object StudyScheduleHelper {

    private val DUE_REGEX = Regex(
        "(.+?)\\s+(?:is\\s+)?due\\s+(?:on\\s+|by\\s+|this\\s+)?([A-Za-z0-9\\s]{3,24})(?:[.,!?]|$)",
        RegexOption.IGNORE_CASE
    )

    fun parseDeadline(note: String): StudyDeadline? {
        val match = DUE_REGEX.find(note.trim()) ?: return null
        val title = match.groupValues[1].trim()
        val due = match.groupValues[2].trim()
        if (title.isBlank() || due.isBlank()) return null
        return StudyDeadline(title = title, dueLabel = due)
    }

    fun formatBriefingLine(deadlines: List<StudyDeadline>): String? {
        if (deadlines.isEmpty()) return null
        val first = deadlines.first()
        return if (deadlines.size == 1) {
            "Deadline: ${first.title} due ${first.dueLabel}."
        } else {
            "You have ${deadlines.size} deadlines; next is ${first.title} due ${first.dueLabel}."
        }
    }
}
