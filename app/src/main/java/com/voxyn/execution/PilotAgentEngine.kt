package com.voxyn.execution

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.voxyn.ai.AiProvider
import com.voxyn.core.PhaseResult
import com.voxyn.overlay.IslandApprovalRequest
import com.voxyn.overlay.IslandSurfaceStore
import com.voxyn.overlay.OverlayService
import com.voxyn.perception.VoxynAccessibilityService
import com.voxyn.security.SensitiveScreenGuard
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.delay

/**
 * Autonomous multi-step Android Pilot agent inspired by OpenUltron Pilot and
 * google/artemis (Apache 2.0).
 *
 * Loop: snapshot active screen (redacted) -> ask AI (or deterministic offline planner)
 * for ONE next JSON action -> check [PilotSafetyPolicy] -> execute via Accessibility / Intents ->
 * repeat until Done, NeedsApproval (resumable), Blocked, cancelled, or MAX_STEPS reached.
 */
data class PausedPilotSession(
    val goal: String,
    val nextStepIndex: Int,
    val history: MutableList<String>,
    val pendingAction: PilotAction?,
    val reason: String,
    val expiresAtMs: Long = System.currentTimeMillis() + IslandApprovalRequest.DEFAULT_TIMEOUT_MS
)

class PilotAgentEngine(
    private val context: Context,
    private val appLaunchResolver: AppLaunchResolver,
    private val plannerProviderFactory: () -> AiProvider?,
    private val islandSurfaceStore: IslandSurfaceStore? = null
) {

    @Volatile private var cancelled = false
    @Volatile private var pausedSession: PausedPilotSession? = null

    fun cancel() {
        cancelled = true
        pausedSession = null
        islandSurfaceStore?.setPilotProgress(null)
    }

    fun hasPausedSession(nowMs: Long = System.currentTimeMillis()): Boolean =
        pausedSession?.let { nowMs <= it.expiresAtMs } == true

    fun currentApprovalSummary(): String? = pausedSession?.reason

    suspend fun runGoal(goal: String): PhaseResult<String> {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) {
            return PhaseResult.Failure("Please tell me what you want Pilot to do.")
        }

        val service = VoxynAccessibilityService.instance
            ?: return PhaseResult.Failure("Enable Accessibility Service in Setup Checklist so Pilot can control apps.")

        pausedSession = null
        cancelled = false
        val history = mutableListOf<String>()
        val planner = plannerProviderFactory()
        VoxynLogger.i("Pilot started goal=\"$cleanGoal\" planner=${planner?.name ?: "offline"}", TAG)

        return executeLoop(
            cleanGoal = cleanGoal,
            startStep = 1,
            history = history,
            service = service,
            planner = planner
        )
    }

    suspend fun resumeAfterApproval(approved: Boolean): PhaseResult<String> {
        val session = pausedSession
        pausedSession = null
        islandSurfaceStore?.setPendingApproval(null)
        if (session == null) {
            return PhaseResult.Failure("No pending Pilot action to resume.")
        }
        if (System.currentTimeMillis() > session.expiresAtMs) {
            islandSurfaceStore?.setPilotProgress(null)
            return PhaseResult.Failure("Pilot approval timed out.", canFallback = false)
        }
        if (!approved) {
            islandSurfaceStore?.setPilotProgress(null)
            return PhaseResult.Success("Pilot stopped after your rejection.")
        }

        val service = VoxynAccessibilityService.instance
            ?: return PhaseResult.Failure("Accessibility Service disconnected before resuming Pilot.")
        val (pkg, snap) = service.captureScreenSnapshot()
        if (SensitiveScreenGuard.isBlockedAutomationPackage(pkg)) {
            islandSurfaceStore?.setPilotProgress(null)
            return PhaseResult.Failure("Pilot stopped for safety inside sensitive app ($pkg).", canFallback = false)
        }
        val beforeSig = computeScreenSignature(pkg, snap)

        when (val pending = session.pendingAction) {
            is PilotAction.TapText -> {
                val ok = service.performClickByText(pending.label)
                val transitioned = if (ok) awaitScreenTransition(service, beforeSig, 900L) else false
                session.history.add("approved_tap(${pending.label}) -> ${if (ok) "ok" else "not_found"} (${if (transitioned) "screen_changed" else "screen_unchanged"})")
            }
            is PilotAction.TypeText -> {
                val ok = service.performInputText(pending.text)
                val transitioned = if (ok) awaitScreenTransition(service, beforeSig, 650L) else false
                session.history.add("approved_type -> ${if (ok) "ok" else "no_input"} (${if (transitioned) "screen_changed" else "screen_unchanged"})")
            }
            else -> session.history.add("user_approved(${session.reason})")
        }

        if (session.nextStepIndex > MAX_STEPS) {
            islandSurfaceStore?.setPilotProgress(null)
            return PhaseResult.Success("Completed approved step.")
        }

        return executeLoop(
            cleanGoal = session.goal,
            startStep = session.nextStepIndex,
            history = session.history,
            service = service,
            planner = plannerProviderFactory()
        )
    }

    private suspend fun executeLoop(
        cleanGoal: String,
        startStep: Int,
        history: MutableList<String>,
        service: VoxynAccessibilityService,
        planner: AiProvider?
    ): PhaseResult<String> {
        var consecutiveUnchanged = 0
        try {
            for (stepIndex in startStep..MAX_STEPS) {
                if (cancelled) {
                    OverlayService.instance?.setState("IDLE", "Pilot stopped")
                    return PhaseResult.Failure("Pilot stopped.", canFallback = false)
                }

                islandSurfaceStore?.setPilotProgress("Step $stepIndex/$MAX_STEPS: Reading screen")
                OverlayService.instance?.setState("EXECUTING", "Pilot $stepIndex/$MAX_STEPS")
                val (pkg, snapshot) = service.captureScreenSnapshot()
                if (SensitiveScreenGuard.isBlockedAutomationPackage(pkg)) {
                    return PhaseResult.Failure(
                        "Pilot stopped for safety inside sensitive app ($pkg).",
                        canFallback = false
                    )
                }

                val beforeSignature = computeScreenSignature(pkg, snapshot)
                val parsed: PilotActionParser.ParsedStep = if (planner != null) {
                    val prompt = buildPlannerPrompt(cleanGoal, history, snapshot)
                    val response = runCatching { planner.answer(prompt, "") }.getOrNull()
                    if (response != null) {
                        PilotActionParser.parse(response.text)
                    } else {
                        planOfflineStep(cleanGoal, pkg, snapshot, history)
                            ?: return PhaseResult.Failure("Pilot could not reach an AI planner or match an offline step.")
                    }
                } else {
                    planOfflineStep(cleanGoal, pkg, snapshot, history)
                        ?: return PhaseResult.Failure(
                            "Pilot needs a free AI key (Groq, OpenRouter, or Gemini) in AI Keys (BYOK) or a downloaded local model for complex multi-app goals."
                        )
                }

                VoxynLogger.i("Pilot step $stepIndex parsed=$parsed", TAG)

                when (parsed) {
                    is PilotActionParser.ParsedStep.Invalid -> {
                        history.add("step $stepIndex: invalid planner output")
                        if (stepIndex >= 3 && history.takeLast(3).all { it.contains("invalid") }) {
                            return PhaseResult.Failure("Pilot got confused planning the next step: ${parsed.raw.take(80)}")
                        }
                    }

                    is PilotActionParser.ParsedStep.OpenApp -> {
                        islandSurfaceStore?.setPilotProgress("Step $stepIndex/$MAX_STEPS: Opening ${parsed.appName}")
                        val launch = appLaunchResolver.launch(parsed.appName)
                        val ok = launch is PhaseResult.Success
                        val transitioned = if (ok) awaitScreenTransition(service, beforeSignature, 1_100L) else false
                        history.add(
                            "step $stepIndex: open_app(${parsed.appName}) -> ${if (ok) "ok" else "failed"} (${if (transitioned) "screen_changed" else "screen_unchanged"})"
                        )
                        consecutiveUnchanged = if (transitioned) 0 else consecutiveUnchanged + 1
                    }

                    is PilotActionParser.ParsedStep.OpenMapsRoute -> {
                        islandSurfaceStore?.setPilotProgress("Step $stepIndex/$MAX_STEPS: Opening Maps route")
                        val opened = openMapsRoute(parsed.stops)
                        val transitioned = if (opened) awaitScreenTransition(service, beforeSignature, 1_300L) else false
                        history.add(
                            "step $stepIndex: open_maps_route(${parsed.stops}) -> ${if (opened) "ok" else "failed"} (${if (transitioned) "screen_changed" else "screen_unchanged"})"
                        )
                        consecutiveUnchanged = if (transitioned) 0 else consecutiveUnchanged + 1
                    }

                    is PilotActionParser.ParsedStep.Action -> {
                        val verdict = PilotSafetyPolicy.evaluate(pkg, parsed.action)
                        when (verdict) {
                            is PilotSafetyVerdict.Blocked -> {
                                return PhaseResult.Failure("Pilot stopped: ${verdict.reason}", canFallback = false)
                            }
                            is PilotSafetyVerdict.NeedsApproval -> {
                                val req = IslandApprovalRequest(
                                    id = "pilot_step_$stepIndex",
                                    title = "Pilot Approval",
                                    detail = verdict.reason
                                )
                                pausedSession = PausedPilotSession(
                                    goal = cleanGoal,
                                    nextStepIndex = stepIndex + 1,
                                    history = history.toMutableList(),
                                    pendingAction = parsed.action,
                                    reason = verdict.reason,
                                    expiresAtMs = req.createdAtMs + req.timeoutMs
                                )
                                islandSurfaceStore?.setPendingApproval(req)
                                OverlayService.instance?.setState("CONFIRMATION", verdict.reason)
                                return PhaseResult.Success(
                                    "Paused for your approval: ${verdict.reason}. Tap Confirm or say yes to proceed."
                                )
                            }
                            PilotSafetyVerdict.Allowed -> {
                                when (val act = parsed.action) {
                                    is PilotAction.Done -> {
                                        VoxynLogger.i("Pilot finished: ${act.message}", TAG)
                                        return PhaseResult.Success(act.message)
                                    }
                                    is PilotAction.TapText -> {
                                        islandSurfaceStore?.setPilotProgress("Step $stepIndex/$MAX_STEPS: Tapping ${act.label}")
                                        val ok = service.performClickByText(act.label)
                                        val transitioned = if (ok) awaitScreenTransition(service, beforeSignature, 900L) else false
                                        history.add(
                                            "step $stepIndex: tap(${act.label}) -> ${if (ok) "ok" else "not_found"} (${if (transitioned) "screen_changed" else "screen_unchanged"})"
                                        )
                                        consecutiveUnchanged = if (ok && transitioned) 0 else consecutiveUnchanged + 1
                                    }
                                    is PilotAction.TypeText -> {
                                        islandSurfaceStore?.setPilotProgress("Step $stepIndex/$MAX_STEPS: Typing text")
                                        val ok = service.performInputText(act.text)
                                        val transitioned = if (ok) awaitScreenTransition(service, beforeSignature, 650L) else false
                                        history.add(
                                            "step $stepIndex: type(${act.text.take(30)}) -> ${if (ok) "ok" else "no_input"} (${if (transitioned) "screen_changed" else "screen_unchanged"})"
                                        )
                                        consecutiveUnchanged = if (ok && transitioned) 0 else consecutiveUnchanged + 1
                                    }
                                    is PilotAction.Scroll -> {
                                        islandSurfaceStore?.setPilotProgress("Step $stepIndex/$MAX_STEPS: Scrolling ${if (act.forward) "down" else "up"}")
                                        val ok = if (act.forward) service.performScrollDown() else service.performScrollUp()
                                        val transitioned = if (ok) awaitScreenTransition(service, beforeSignature, 700L) else false
                                        history.add(
                                            "step $stepIndex: scroll(${if (act.forward) "down" else "up"}) -> ${if (ok) "ok" else "failed"} (${if (transitioned) "screen_changed" else "screen_unchanged"})"
                                        )
                                        consecutiveUnchanged = if (ok && transitioned) 0 else consecutiveUnchanged + 1
                                    }
                                    PilotAction.GoBack -> {
                                        service.performGoBack()
                                        val transitioned = awaitScreenTransition(service, beforeSignature, 750L)
                                        history.add("step $stepIndex: back -> ok (${if (transitioned) "screen_changed" else "screen_unchanged"})")
                                        consecutiveUnchanged = if (transitioned) 0 else consecutiveUnchanged + 1
                                    }
                                    PilotAction.GoHome -> {
                                        service.performGoHome()
                                        val transitioned = awaitScreenTransition(service, beforeSignature, 750L)
                                        history.add("step $stepIndex: home -> ok (${if (transitioned) "screen_changed" else "screen_unchanged"})")
                                        consecutiveUnchanged = if (transitioned) 0 else consecutiveUnchanged + 1
                                    }
                                    is PilotAction.WaitMs -> {
                                        delay(act.millis)
                                        history.add("step $stepIndex: wait(${act.millis}ms)")
                                    }
                                    is PilotAction.RequestApproval -> {
                                        val req = IslandApprovalRequest(
                                            id = "pilot_req_$stepIndex",
                                            title = "Pilot Approval",
                                            detail = act.summary
                                        )
                                        pausedSession = PausedPilotSession(
                                            goal = cleanGoal,
                                            nextStepIndex = stepIndex + 1,
                                            history = history.toMutableList(),
                                            pendingAction = act,
                                            reason = act.summary,
                                            expiresAtMs = req.createdAtMs + req.timeoutMs
                                        )
                                        islandSurfaceStore?.setPendingApproval(req)
                                        OverlayService.instance?.setState("CONFIRMATION", act.summary)
                                        return PhaseResult.Success("Paused for your approval: ${act.summary}. Tap Confirm or say yes to proceed.")
                                    }
                                }
                            }
                        }
                    }
                }

                if (consecutiveUnchanged >= MAX_STUCK_STEPS) {
                    VoxynLogger.w("Pilot stopping early after $consecutiveUnchanged unchanged screen actions", TAG)
                    return PhaseResult.Failure(
                        "Pilot couldn't make further progress on the current screen after $stepIndex steps."
                    )
                }
            }

            return PhaseResult.Success("Pilot completed $MAX_STEPS steps. Check your screen to confirm the final state.")
        } finally {
            if (pausedSession == null) {
                islandSurfaceStore?.setPilotProgress(null)
            }
        }
    }

    internal fun planOfflineStep(
        goal: String,
        pkg: String?,
        snapshot: String,
        history: List<String>
    ): PilotActionParser.ParsedStep? {
        val g = goal.trim()
        val lower = g.lowercase()
        val snapLower = snapshot.lowercase()

        // Step 1 Maps multi-stop or route planning
        if ((lower.contains("trip") || lower.contains("stops") || lower.contains("route") || lower.contains("distance")) &&
            history.none { it.contains("open_maps_route") }
        ) {
            val stopPart = g.replace(Regex("^(?:plan a trip to|plan trip to|route to|distance to|visit)\\s*", RegexOption.IGNORE_CASE), "").trim()
            if (stopPart.isNotBlank()) return PilotActionParser.ParsedStep.OpenMapsRoute(stopPart)
        }
        if (pkg?.contains("maps", ignoreCase = true) == true && history.any { it.contains("open_maps_route") }) {
            val summary = Regex("(\\d+\\s*(?:min|hr|hour|km|mi)[^\\n]{0,40})", RegexOption.IGNORE_CASE)
                .find(snapshot)?.groupValues?.get(1)
            return if (summary != null) {
                PilotActionParser.ParsedStep.Action(PilotAction.Done("Maps route is ready: $summary."))
            } else {
                PilotActionParser.ParsedStep.Action(PilotAction.Done("Opened your route in Maps."))
            }
        }

        // Direct UI actions without cloud dependency
        Regex("^(?:tap|click|press)\\s+[\"']?(.+?)[\"']?$", RegexOption.IGNORE_CASE).find(g)?.let { match ->
            if (history.none { it.contains("tap(") }) {
                return PilotActionParser.ParsedStep.Action(PilotAction.TapText(match.groupValues[1].trim()))
            }
            return PilotActionParser.ParsedStep.Action(PilotAction.Done("Tapped ${match.groupValues[1].trim()}."))
        }

        if (lower.contains("scroll down")) {
            return if (history.isEmpty()) PilotActionParser.ParsedStep.Action(PilotAction.Scroll(forward = true))
            else PilotActionParser.ParsedStep.Action(PilotAction.Done("Scrolled down."))
        }
        if (lower.contains("scroll up")) {
            return if (history.isEmpty()) PilotActionParser.ParsedStep.Action(PilotAction.Scroll(forward = false))
            else PilotActionParser.ParsedStep.Action(PilotAction.Done("Scrolled up."))
        }
        if (lower == "go back" || lower == "back") {
            return if (history.isEmpty()) PilotActionParser.ParsedStep.Action(PilotAction.GoBack)
            else PilotActionParser.ParsedStep.Action(PilotAction.Done("Went back."))
        }
        if (lower == "go home" || lower == "home") {
            return if (history.isEmpty()) PilotActionParser.ParsedStep.Action(PilotAction.GoHome)
            else PilotActionParser.ParsedStep.Action(PilotAction.Done("Returned to home screen."))
        }

        // Open named app fallback
        Regex("^(?:open|launch)\\s+([A-Za-z0-9\\s]+?)(?:\\s+(?:and|then)\\s+.+)?$", RegexOption.IGNORE_CASE).find(g)?.let { match ->
            val app = match.groupValues[1].trim()
            if (history.none { it.contains("open_app(") } && app.isNotBlank()) {
                return PilotActionParser.ParsedStep.OpenApp(app)
            }
            if (snapLower.isNotBlank()) {
                return PilotActionParser.ParsedStep.Action(PilotAction.Done("Opened $app."))
            }
        }
        return null
    }

    private suspend fun awaitScreenTransition(
        service: VoxynAccessibilityService,
        beforeSignature: String,
        timeoutMs: Long
    ): Boolean {
        val stepDelay = 150L
        var elapsed = 0L
        while (elapsed < timeoutMs && !cancelled) {
            delay(stepDelay)
            elapsed += stepDelay
            val (pkg, snap) = service.captureScreenSnapshot()
            if (isScreenChanged(beforeSignature, computeScreenSignature(pkg, snap))) {
                return true
            }
        }
        return false
    }

    private fun openMapsRoute(stopsRaw: String): Boolean {
        val stops = stopsRaw.split(Regex("\\s*(?:,|\\||\\band\\b|\\bthen\\b)\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (stops.isEmpty()) return false

        val uri = if (stops.size >= 2) {
            val destination = stops.last()
            val waypoints = stops.dropLast(1).joinToString("|") { Uri.encode(it) }
            Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(destination)}&waypoints=$waypoints")
        } else {
            Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(stops.first())}")
        }
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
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
        const val MAX_STUCK_STEPS = 4

        internal fun computeScreenSignature(pkg: String?, snapshot: String): String {
            val normalizedLines = snapshot.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(35)
                .joinToString("\n")
            return "${pkg.orEmpty()}::${normalizedLines.hashCode()}:${normalizedLines.length}"
        }

        internal fun isScreenChanged(beforeSignature: String, afterSignature: String): Boolean =
            beforeSignature != afterSignature
    }
}
