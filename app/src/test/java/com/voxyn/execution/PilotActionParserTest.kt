package com.voxyn.execution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PilotActionParserTest {

    @Test
    fun `parses fenced json tap action`() {
        val raw = """
            ```json
            {"action":"tap","label":"Directions"}
            ```
        """.trimIndent()
        val parsed = PilotActionParser.parse(raw)
        assertTrue(parsed is PilotActionParser.ParsedStep.Action)
        val act = (parsed as PilotActionParser.ParsedStep.Action).action
        assertEquals(PilotAction.TapText("Directions", requiresApproval = false), act)
    }

    @Test
    fun `parses multi stop maps route action`() {
        val parsed = PilotActionParser.parse("""{"action":"open_maps_route","stops":"Marina Beach, Kapaleeshwarar Temple, Guindy Park"}""")
        assertTrue(parsed is PilotActionParser.ParsedStep.OpenMapsRoute)
        assertTrue((parsed as PilotActionParser.ParsedStep.OpenMapsRoute).stops.contains("Guindy Park"))
    }

    @Test
    fun `parses done message with surrounding prose`() {
        val parsed = PilotActionParser.parse("""Sure! {"action":"done","message":"The distance is 6.4 km, about 18 min."}""")
        assertTrue(parsed is PilotActionParser.ParsedStep.Action)
        val act = (parsed as PilotActionParser.ParsedStep.Action).action
        assertEquals(PilotAction.Done("The distance is 6.4 km, about 18 min."), act)
    }

    @Test
    fun `returns invalid on non-json output`() {
        assertTrue(PilotActionParser.parse("I don't know what to tap.") is PilotActionParser.ParsedStep.Invalid)
    }
}
