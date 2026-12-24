package com.voxyn.execution

import org.json.JSONObject

/**
 * Parses the single next-step JSON command emitted by an AI planner into a
 * typed [PilotAction]. Tolerates markdown code fences and surrounding prose.
 */
object PilotActionParser {

    sealed class ParsedStep {
        data class Action(val action: PilotAction) : ParsedStep()
        data class OpenApp(val appName: String) : ParsedStep()
        data class OpenMapsRoute(val stops: String) : ParsedStep()
        data class Invalid(val raw: String) : ParsedStep()
    }

    fun parse(rawResponse: String): ParsedStep {
        val jsonText = extractJsonObject(rawResponse) ?: return ParsedStep.Invalid(rawResponse)
        val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return ParsedStep.Invalid(rawResponse)
        val action = obj.optString("action").trim().lowercase()

        return when (action) {
            "tap", "click" -> {
                val label = obj.optString("label").ifBlank { obj.optString("target") }.trim()
                if (label.isEmpty()) ParsedStep.Invalid(rawResponse)
                else ParsedStep.Action(
                    PilotAction.TapText(
                        label = label,
                        requiresApproval = obj.optBoolean("requires_approval", false)
                    )
                )
            }
            "type", "input" -> {
                val text = obj.optString("text").trim()
                if (text.isEmpty()) ParsedStep.Invalid(rawResponse)
                else ParsedStep.Action(
                    PilotAction.TypeText(
                        text = text,
                        requiresApproval = obj.optBoolean("requires_approval", false)
                    )
                )
            }
            "scroll" -> {
                val dir = obj.optString("direction", "down").trim().lowercase()
                ParsedStep.Action(PilotAction.Scroll(forward = dir != "up"))
            }
            "back" -> ParsedStep.Action(PilotAction.GoBack)
            "home" -> ParsedStep.Action(PilotAction.GoHome)
            "wait" -> ParsedStep.Action(PilotAction.WaitMs(obj.optLong("ms", 600L).coerceIn(100L, 3_000L)))
            "open_app" -> {
                val app = obj.optString("app").ifBlank { obj.optString("name") }.trim()
                if (app.isEmpty()) ParsedStep.Invalid(rawResponse) else ParsedStep.OpenApp(app)
            }
            "open_maps_route" -> {
                val stops = obj.optString("stops").ifBlank { obj.optString("places") }.trim()
                if (stops.isEmpty()) ParsedStep.Invalid(rawResponse) else ParsedStep.OpenMapsRoute(stops)
            }
            "ask", "confirm" -> {
                val summary = obj.optString("summary").ifBlank { obj.optString("message") }.trim()
                if (summary.isEmpty()) ParsedStep.Invalid(rawResponse)
                else ParsedStep.Action(PilotAction.RequestApproval(summary))
            }
            "done", "finish" -> {
                val msg = obj.optString("message").ifBlank { "Done." }.trim()
                ParsedStep.Action(PilotAction.Done(msg))
            }
            else -> ParsedStep.Invalid(rawResponse)
        }
    }

    private fun extractJsonObject(raw: String): String? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return cleaned.substring(start, end + 1)
    }
}
