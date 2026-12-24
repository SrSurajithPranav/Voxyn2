package com.voxyn.execution

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.voxyn.ai.AiProvider
import com.voxyn.core.PhaseResult
import com.voxyn.overlay.OverlayService
import com.voxyn.perception.VoxynAccessibilityService
import com.voxyn.security.SensitiveScreenGuard
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.delay

/**
 * Autonomous multi-step Android Pilot agent inspired by OpenUltron Pilot and
 * google/artemis (Apache 2.0).
 *
 * Loop: snapshot active screen (redacted) -> ask AI for ONE next JSON action ->
 * check [PilotSafetyPolicy] -> execute via Accessibility / Intents -> repeat until
 * Done, NeedsApproval, Blocked, cancelled, or MAX_STEPS reached.
 */
class PilotAgentEngine(
    private val context: Context,
    private val appLaunchResolver: AppLaunchResolver,
    private val plannerProviderFactory: () -> AiProvider?
) {

    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    suspend fun runGoal(goal: String): PhaseResult<String> {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) {
            return PhaseResult.Failure("Please tell me what you want Pilot to do.")
        }

        val service = VoxynAccessibilityService.instance
            ?: return PhaseResult.Failure("Enable Accessibility Service in Setup Checklist so Pilot can control apps.")

        val planner = plannerProviderFactory()
            ?: return PhaseResult.Failure(
                "Pilot needs a free AI key (Groq, OpenRouter, or Gemini) in AI Keys (BYOK) or a local model to plan multi-step actions."
            )

        cancelled = false
        val history = mutableListOf<String>()
        VoxynLogger.i("Pilot started goal=\"$cleanGoal\" using ${planner.name}", TAG)

        for (stepIndex in 1..MAX_STEPS) {
            if (cancelled) {
                OverlayService.instance?.setState("IDLE", "Pilot stopped")
                return PhaseResult.Failure("Pilot stopped.", canFallback = false)
            }

            OverlayService.instance?.setState("EXECUTING", "Pilot $stepIndex/$MAX_STEPS")
            val (pkg, snapshot) = service.captureScreenSnapshot()
            if (SensitiveScreenGuard.isBlockedAutomationPackage(pkg)) {
                return PhaseResult.Failure(
                    "Pilot stopped for safety inside sensitive app ($pkg).",
                    canFallback = false
                )
            }

            val prompt = buildPlannerPrompt(cleanGoal, history, snapshot)
            val response = runCatching { planner.answer(prompt, "") }.getOrNull()
                ?: return PhaseResult.Failure("Pilot could not reach an AI planner. Check your network or AI Keys.")

            val parsed = PilotActionParser.parse(response.text)
            VoxynLogger.i("Pilot step $stepIndex parsed=$parsed", TAG)

            when (parsed) {
                is PilotActionParser.ParsedStep.Invalid -> {
                    history.add("step $stepIndex: invalid planner output")
                    if (stepIndex >= 3 && history.takeLast(3).all { it.contains("invalid") }) {
                        return PhaseResult.Failure("Pilot got confused planning the next step: ${parsed.raw.take(80)}")
                    }
                }

                is PilotActionParser.ParsedStep.OpenApp -> {
                    val launch = appLaunchResolver.launch(parsed.appName)
                    val ok = launch is PhaseResult.Success
                    history.add("step $stepIndex: open_app(${parsed.appName}) -> ${if (ok) "ok" else "failed"}")
                    delay(900L)
                }

                is PilotActionParser.ParsedStep.OpenMapsRoute -> {
                    openMapsRoute(parsed.stops)
                    history.add("step $stepIndex: open_maps_route(${parsed.stops}) -> ok")
                    delay(1_200L)
                }

                is PilotActionParser.ParsedStep.Action -> {
                    val verdict = PilotSafetyPolicy.evaluate(pkg, parsed.action)
                    when (verdict) {
                        is PilotSafetyVerdict.Blocked -> {
                            return PhaseResult.Failure("Pilot stopped: ${verdict.reason}", canFallback = false)
                        }
                        is PilotSafetyVerdict.NeedsApproval -> {
                            OverlayService.instance?.setState("CONFIRMATION", verdict.reason)
                            return PhaseResult.Success(
                                "Paused for your approval: ${verdict.reason}. Tap it yourself or say 'send'/'click'."
                            )
                        }
                        PilotSafetyVerdict.Allowed -> {
                            when (val act = parsed.action) {
                                is PilotAction.Done -> {
                                    VoxynLogger.i("Pilot finished: ${act.message}", TAG)
                                    return PhaseResult.Success(act.message)
                                }
                                is PilotAction.TapText -> {
                                    val ok = service.performClickByText(act.label)
                                    history.add("step $stepIndex: tap(${act.label}) -> ${if (ok) "ok" else "not_found"}")
                                    delay(700L)
                                }
                                is PilotAction.TypeText -> {
                                    val ok = service.performInputText(act.text)
                                    history.add("step $stepIndex: type(${act.text.take(30)}) -> ${if (ok) "ok" else "no_input"}")
                                    delay(450L)
                                }
                                is PilotAction.Scroll -> {
                                    val ok = if (act.forward) service.performScrollDown() else service.performScrollUp()
                                    history.add("step $stepIndex: scroll(${if (act.forward) "down" else "up"}) -> ${if (ok) "ok" else "failed"}")
                                    delay(550L)
                                }
                                PilotAction.GoBack -> {
                                    service.performGoBack()
                                    history.add("step $stepIndex: back -> ok")
                                    delay(500L)
                                }
                                PilotAction.GoHome -> {
                                    service.performGoHome()
                                    history.add("step $stepIndex: home -> ok")
                                    delay(500L)
                                }
                                is PilotAction.WaitMs -> {
                                    delay(act.millis)
                                    history.add("step $stepIndex: wait(${act.millis}ms)")
                                }
                                is PilotAction.RequestApproval -> {
                                    return PhaseResult.Success("Paused for your approval: ${act.summary}")
                                }
                            }
                        }
                    }
                }
            }
        }

        return PhaseResult.Success("Pilot completed $MAX_STEPS steps. Check your screen to confirm the final state.")
    }

    private fun openMapsRoute(stopsRaw: String) {
        val stops = stopsRaw.split(Regex("\\s*(?:,|\\||\\band\\b|\\bthen\\b)\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (stops.isEmpty()) return

        val uri = if (stops.size >= 2) {
            val destination = stops.last()
            val waypoints = stops.dropLast(1).joinToString("|") { Uri.encode(it) }
            Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(destination)}&waypoints=$waypoints")
        } else {
            Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(stops.first())}")
        }
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun buildPlannerPrompt(goal: String, history: List<String>, snapshot: String): String {
        val histText = if (history.isEmpty()) "None yet." else history.takeLast(6).joinToString("\n")
        return """
You are VOXYN Pilot, an autonomous Android controller.
Goal: $goal
History:
$histText
Current screen:
$snapshot

Respond with STRICT JSON ONLY for the SINGLE next step. Valid actions:
{"action":"open_app","app":"Maps"}
{"action":"open_maps_route","stops":"Stop1, Stop2, Stop3"}
{"action":"tap","label":"exact visible button text"}
{"action":"type","text":"text to type"}
{"action":"scroll","direction":"down"}
{"action":"back"}
{"action":"home"}
{"action":"wait","ms":700}
{"action":"ask","summary":"reason user approval is required before sending/buying/deleting"}
{"action":"done","message":"concise spoken final answer with any distances, hours, or results found"}
""".trimIndent()
    }

    companion object {
        private const val TAG = "PILOT"
        const val MAX_STEPS = 12
    }
}
