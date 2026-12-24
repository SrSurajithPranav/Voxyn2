package com.voxyn.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MorningBriefingBuilderTest {

    @Test
    fun `builds complete morning briefing from available signals`() {
        val briefing = MorningBriefingBuilder.build(
            BriefingContext(
                hourOfDay = 8,
                weatherSummary = "26 degrees and partly cloudy in Bengaluru",
                openTodoCount = 3,
                nextReminderTitle = "Standup at 10 AM",
                topHeadline = "ISRO announces new launch window"
            )
        )

        assertEquals("Good morning Briefing", briefing.title)
        assertTrue(briefing.spokenText.contains("Good morning, Sir."))
        assertTrue(briefing.spokenText.contains("26 degrees and partly cloudy in Bengaluru."))
        assertTrue(briefing.spokenText.contains("3 pending tasks."))
        assertTrue(briefing.spokenText.contains("Next up: Standup at 10 AM."))
        assertTrue(briefing.spokenText.contains("Top headline: ISRO announces new launch window."))
    }

    @Test
    fun `omits blank optional fields cleanly`() {
        val briefing = MorningBriefingBuilder.build(
            BriefingContext(
                hourOfDay = 14,
                weatherSummary = "  ",
                openTodoCount = 0,
                nextReminderTitle = null,
                topHeadline = null
            )
        )

        assertEquals("Good afternoon, Sir.", briefing.spokenText)
        assertFalse(briefing.spokenText.contains("pending task"))
    }

    @Test
    fun `uses singular phrasing for single task`() {
        val briefing = MorningBriefingBuilder.build(
            BriefingContext(hourOfDay = 19, openTodoCount = 1)
        )

        assertTrue(briefing.spokenText.contains("Good evening, Sir."))
        assertTrue(briefing.spokenText.contains("You have 1 pending task."))
    }
}
