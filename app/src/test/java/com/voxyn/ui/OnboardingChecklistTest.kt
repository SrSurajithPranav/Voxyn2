package com.voxyn.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingChecklistTest {

    @Test
    fun `progress fraction and requiredComplete reflect item states`() {
        val summary = OnboardingSummary(
            listOf(
                OnboardingItem("mic", "Mic", "", required = true, granted = true),
                OnboardingItem("overlay", "Overlay", "", required = true, granted = false),
                OnboardingItem("a11y", "A11y", "", required = false, granted = true)
            )
        )

        assertEquals(2, summary.completedCount)
        assertEquals(3, summary.totalCount)
        assertFalse(summary.requiredComplete)
        assertEquals(2f / 3f, summary.progressFraction, 0.001f)
    }

    @Test
    fun `requiredComplete is true when only optional items are pending`() {
        val summary = OnboardingSummary(
            listOf(
                OnboardingItem("mic", "Mic", "", required = true, granted = true),
                OnboardingItem("overlay", "Overlay", "", required = true, granted = true),
                OnboardingItem("a11y", "A11y", "", required = false, granted = false)
            )
        )

        assertTrue(summary.requiredComplete)
    }
}
