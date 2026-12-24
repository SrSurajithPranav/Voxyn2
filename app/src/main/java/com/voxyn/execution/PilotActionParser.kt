package com.voxyn.execution

/**
 * Parses the single next-step JSON command emitted by an AI planner into a
 * typed [PilotAction]. Tolerates markdown code fences and surrounding prose.
 *
 * Uses a self-contained pure-Kotlin parser so it behaves identically on Android
 * and in plain JVM unit tests (where `org.json.JSONObject` is stubbed out).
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
        val obj = parseFlatJsonObject(jsonText) ?: return ParsedStep.Invalid(rawResponse)
        val action = obj.string("action").trim().lowercase()

        return when (action) {
            "tap", "click" -> {
                val label = obj.string("label").ifBlank { obj.string("target") }.trim()
                if (label.isEmpty()) ParsedStep.Invalid(rawResponse)
                else ParsedStep.Action(
                    PilotAction.TapText(
                        label = label,
                        requiresApproval = obj.boolean("requires_approval", false)
                    )
                )
            }
            "type", "input" -> {
                val text = obj.string("text").trim()
                if (text.isEmpty()) ParsedStep.Invalid(rawResponse)
                else ParsedStep.Action(
                    PilotAction.TypeText(
                        text = text,
                        requiresApproval = obj.boolean("requires_approval", false)
                    )
                )
            }
            "scroll" -> {
                val dir = obj.string("direction", "down").trim().lowercase()
                ParsedStep.Action(PilotAction.Scroll(forward = dir != "up"))
            }
            "back" -> ParsedStep.Action(PilotAction.GoBack)
            "home" -> ParsedStep.Action(PilotAction.GoHome)
            "wait" -> ParsedStep.Action(PilotAction.WaitMs(obj.long("ms", 600L).coerceIn(100L, 3_000L)))
            "open_app" -> {
                val app = obj.string("app").ifBlank { obj.string("name") }.trim()
                if (app.isEmpty()) ParsedStep.Invalid(rawResponse) else ParsedStep.OpenApp(app)
            }
            "open_maps_route" -> {
                val stops = obj.string("stops").ifBlank { obj.string("places") }.trim()
                if (stops.isEmpty()) ParsedStep.Invalid(rawResponse) else ParsedStep.OpenMapsRoute(stops)
            }
            "ask", "confirm" -> {
                val summary = obj.string("summary").ifBlank { obj.string("message") }.trim()
                if (summary.isEmpty()) ParsedStep.Invalid(rawResponse)
                else ParsedStep.Action(PilotAction.RequestApproval(summary))
            }
            "done", "finish" -> {
                val msg = obj.string("message").ifBlank { "Done." }.trim()
                ParsedStep.Action(PilotAction.Done(msg))
            }
            else -> ParsedStep.Invalid(rawResponse)
        }
    }

    private fun Map<String, String>.string(key: String, default: String = ""): String =
        this[key] ?: default

    private fun Map<String, String>.boolean(key: String, default: Boolean): Boolean =
        when (this[key]?.trim()?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> default
        }

    private fun Map<String, String>.long(key: String, default: Long): Long =
        this[key]?.trim()?.toLongOrNull() ?: default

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

    private fun parseFlatJsonObject(json: String): Map<String, String>? {
        val result = mutableMapOf<String, String>()
        var i = 0
        val n = json.length
        fun skipWs() {
            while (i < n && json[i].isWhitespace()) i++
        }
        fun parseQuotedString(): String? {
            if (i >= n || json[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = json[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= n) return null
                        when (val esc = json[i++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                if (i + 4 > n) return null
                                val code = json.substring(i, i + 4).toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }

        skipWs()
        if (i >= n || json[i] != '{') return null
        i++
        while (true) {
            skipWs()
            if (i >= n) return null
            if (json[i] == '}') return result
            val key = parseQuotedString() ?: return null
            skipWs()
            if (i >= n || json[i] != ':') return null
            i++
            skipWs()
            if (i >= n) return null
            val value = if (json[i] == '"') {
                parseQuotedString() ?: return null
            } else {
                val start = i
                while (i < n && json[i] != ',' && json[i] != '}') i++
                json.substring(start, i).trim()
            }
            result[key] = value
            skipWs()
            if (i >= n) return null
            when (json[i]) {
                ',' -> i++
                '}' -> return result
                else -> return null
            }
        }
    }
}
