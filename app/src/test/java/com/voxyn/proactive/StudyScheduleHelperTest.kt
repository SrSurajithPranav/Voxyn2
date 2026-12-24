package com.voxyn.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyScheduleHelperTest {

    @Test
    fun `parses assignment deadlines from plain voice notes`() {
        val deadline = StudyScheduleHelper.parseDeadline("OS Lab Assignment due on Friday.")
        assertNotNull(deadline)
        assertEquals("OS Lab Assignment", deadline?.title)
        assertEquals("Friday", deadline?.dueLabel)
    }

    @Test
    fun `formats briefing line for single and multiple deadlines`() {
        val one = StudyScheduleHelper.formatBriefingLine(listOf(StudyDeadline("Math Quiz", "Monday")))
        assertEquals("Deadline: Math Quiz due Monday.", one)

        val many = StudyScheduleHelper.formatBriefingLine(
            listOf(StudyDeadline("Math Quiz", "Monday"), StudyDeadline("Physics Lab", "Wednesday"))
        )
        assertTrue(many!!.contains("2 deadlines"))
        assertNull(StudyScheduleHelper.formatBriefingLine(emptyList()))
    }
}
