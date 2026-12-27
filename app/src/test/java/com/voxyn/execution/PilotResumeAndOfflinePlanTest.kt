package com.voxyn.execution

import android.content.ContextWrapper
import com.voxyn.apps.AppCatalog
import com.voxyn.core.PhaseResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PilotResumeAndOfflinePlanTest {

    private fun engine(): PilotAgentEngine {
        val ctx = ContextWrapper(null)
        return PilotAgentEngine(
            context = ctx,
            appLaunchResolver = AppLaunchResolver(ctx, AppCatalog(ctx)),
            plannerProviderFactory = { null }
        )
    }

    @Test
    fun `offline planner produces multi stop maps route on first step and finishes when route appears`() {
        val pilot = engine()
        val step1 = pilot.planOfflineStep(
            goal = "plan a trip to Lalbagh, Cubbon Park, ISKCON Temple",
            pkg = "com.voxyn",
            snapshot = "",
            history = emptyList()
        )
        assertTrue(step1 is PilotActionParser.ParsedStep.OpenMapsRoute)
        assertEquals("Lalbagh, Cubbon Park, ISKCON Temple", (step1 as PilotActionParser.ParsedStep.OpenMapsRoute).stops)

        val step2 = pilot.planOfflineStep(
            goal = "plan a trip to Lalbagh, Cubbon Park",
            pkg = "com.google.android.apps.maps",
            snapshot = "Fastest route 24 min (8.4 km)",
            history = listOf("step 1: open_maps_route(Lalbagh, Cubbon Park) -> ok")
        )
        assertTrue(step2 is PilotActionParser.ParsedStep.Action)
        val act = (step2 as PilotActionParser.ParsedStep.Action).action
        assertTrue(act is PilotAction.Done)
        assertTrue((act as PilotAction.Done).message.contains("24 min"))
    }

    @Test
    fun `offline planner maps direct tap and scroll commands without cloud planner`() {
        val pilot = engine()
        val tapStep = pilot.planOfflineStep("tap Confirm", "com.example.app", "", emptyList())
        assertTrue(tapStep is PilotActionParser.ParsedStep.Action)
        val tapAct = (tapStep as PilotActionParser.ParsedStep.Action).action
        assertTrue(tapAct is PilotAction.TapText)
        assertEquals("Confirm", (tapAct as PilotAction.TapText).label)

        val scrollStep = pilot.planOfflineStep("scroll down please", "com.example.app", "", emptyList())
        assertNotNull(scrollStep)
        assertTrue((scrollStep as PilotActionParser.ParsedStep.Action).action is PilotAction.Scroll)
    }

    @Test
    fun `resumeAfterApproval without paused session fails honestly`() = runBlocking {
        val pilot = engine()
        assertFalse(pilot.hasPausedSession())
        val res = pilot.resumeAfterApproval(true)
        assertTrue(res is PhaseResult.Failure)
    }
}
