package com.voxyn.engine

import android.content.Context
import android.content.Intent
import com.voxyn.ai.ClaudeIntentResolver
import com.voxyn.ai.ClaudeResult
import com.voxyn.ai.GeneralQueryResolver
import com.voxyn.ai.LocalKnowledgeProvider
import com.voxyn.ai.WorldTimeProvider
import com.voxyn.communication.ContactResolution
import com.voxyn.communication.ContactResolver
import com.voxyn.core.*
import com.voxyn.execution.ExecutionController
import com.voxyn.intent.IntentRouter
import com.voxyn.memory.MemoryRepository
import com.voxyn.mode.ModeEngine
import com.voxyn.overlay.OverlayService
import com.voxyn.overlay.IslandApprovalRequest
import com.voxyn.overlay.IslandState
import com.voxyn.overlay.IslandSurfaceStore
import com.voxyn.overlay.islandStateFromPipeline
import com.voxyn.perception.SpeechNormalizer
import com.voxyn.router.RequestRouter
import com.voxyn.router.RouteDecision
import com.voxyn.router.RouteType
import com.voxyn.utils.VoxynLogger
import com.voxyn.voice.ConversationSession
import com.voxyn.voice.TextToSpeechManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.ThreadContextElement
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.CoroutineContext

private val pipelineGenerationContext = ThreadLocal<Long?>()
private class PipelineGenerationElement(private val value: Long) : ThreadContextElement<Long?>,
    CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<PipelineGenerationElement>
    override val key: CoroutineContext.Key<PipelineGenerationElement> get() = Key
    override fun updateThreadContext(context: CoroutineContext): Long? = pipelineGenerationContext.get().also { pipelineGenerationContext.set(value) }
    override fun restoreThreadContext(context: CoroutineContext, oldState: Long?) { pipelineGenerationContext.set(oldState) }
}

private data class ContactClarificationState(
    val intent: IntentResult,
    val candidates: List<Pair<String, String>>,
    val askedFor: String,
    val attempts: Int = 0
)

private data class MessageDraftState(
    val recipient: String?,
    val phone: String?,
    val message: String?,
    val channel: String,
    val action: String,
    val attempts: Int = 0
)

private data class ExecutedStep(val step: ActionStep, val result: String)
private data class ExecutionTrace(val plan: ExecutionPlan, val steps: List<ExecutedStep>)

class VoxynEngine(
    private val scope          : CoroutineScope,
    private val context        : Context,
    private val memory         : MemoryRepository,
    private val intentRouter   : IntentRouter,
    private val executor       : ExecutionController,
    private val tts            : TextToSpeechManager,
    private val conversationSession : ConversationSession,
    private val speechNormalizer : SpeechNormalizer,
    private val requestRouter    : RequestRouter,
    private val worldTimeProvider: WorldTimeProvider,
    private val generalQuery     : GeneralQueryResolver,
    private val localKnowledge   : LocalKnowledgeProvider,
    private val claudeResolver : ClaudeIntentResolver? = null,
    private val modeEngine     : ModeEngine? = null,
    private val contactResolver: ContactResolver,
    private val islandSurfaceStore: IslandSurfaceStore? = null,
    private val phaseTimeoutMs : Long = 10_000L,
    private val learnedCommands: com.voxyn.memory.LearnedCommandStore? = null,
    private val contextEngine: com.voxyn.perception.ContextEngine? = null,
    private val todoRepository: com.voxyn.overlay.IslandTodoRepository? = null,
    private val activityRepository: com.voxyn.overlay.IslandActivityRepository? = null,
    private val weatherProvider: com.voxyn.web.WeatherProvider? = null,
    private val newsProvider: com.voxyn.web.NewsSearchProvider? = null,
    private val pilotAgent: com.voxyn.execution.PilotAgentEngine? = null,
    private val petPreferencesRepository: com.voxyn.pet.PetPreferencesRepository? = null
) {
    private val _events = MutableSharedFlow<PipelineEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<PipelineEvent> = _events

    private var activeJob    : Job? = null
    private var pendingInput : String? = null
    @Volatile private var lastPerceivedInput : String? = null
    private var pendingIntent : IntentResult? = null
    @Volatile private var pendingPilotApproval : Boolean = false
    private var pendingConfirmationExpiresAtMs : Long = 0L
    private var pendingClarification : ContactClarificationState? = null
    private var pendingDraft : MessageDraftState? = null
    private var pendingClockIntent : IntentResult? = null
    private var pipelineGen  = 0L

    @Volatile
    private var processing = false

    fun isProcessing(): Boolean = processing

    @Synchronized
    fun process(input: String) {
        val gen = ++pipelineGen
        islandSurfaceStore?.beginPipeline(gen)
        activeJob?.cancel()
        processing = true
        activeJob = scope.launch(PipelineGenerationElement(gen)) {
            try {
                runPipeline(input)
            } finally {
                if (gen == pipelineGen) processing = false
            }
        }
    }

    @Synchronized
    fun interrupt(reason: String = "Interrupted") {
        val gen = ++pipelineGen
        islandSurfaceStore?.beginPipeline(gen)
        activeJob?.cancel()
        pendingInput = null
        lastPerceivedInput = null
        pendingIntent = null
        pendingPilotApproval = false
        pendingConfirmationExpiresAtMs = 0L
        pendingClarification = null
        pendingDraft = null
        pendingClockIntent = null
        islandSurfaceStore?.setPendingApproval(null, gen)
        emit(PipelineEvent.EngineInterrupted(reason))
        tts.speak("Cancelled.")
        setOverlay("IDLE")
    }

    fun resumePending() { pendingInput?.let { process(it) } }

    @Synchronized
    fun resolvePendingApproval(approved: Boolean) {
        if (pendingPilotApproval) {
            pendingPilotApproval = false
            pendingConfirmationExpiresAtMs = 0L
            val gen = ++pipelineGen
            islandSurfaceStore?.beginPipeline(gen)
            islandSurfaceStore?.setPendingApproval(null, gen)
            activeJob?.cancel()
            processing = true
            activeJob = scope.launch(PipelineGenerationElement(gen)) {
                try {
                    runPilotApproval(approved)
                } finally {
                    if (gen == pipelineGen) processing = false
                }
            }
            return
        }
        if (pendingIntent == null) {
            islandSurfaceStore?.setPendingApproval(null, pipelineGen)
            return
        }
        if (pendingConfirmationExpiresAtMs > 0L && System.currentTimeMillis() > pendingConfirmationExpiresAtMs) {
            expirePendingConfirmation()
            return
        }
        val gen = ++pipelineGen
        islandSurfaceStore?.beginPipeline(gen)
        islandSurfaceStore?.setPendingApproval(null, gen)
        activeJob?.cancel()
        processing = true
        activeJob = scope.launch(PipelineGenerationElement(gen)) {
            try {
                if (approved) runConfirmedIntent() else cancelPendingConfirmation()
            } finally {
                if (gen == pipelineGen) processing = false
            }
        }
    }

    // ─── Pipeline ─────────────────────────────────────────────────────

    private suspend fun runPipeline(raw: String) {
        VoxynLogger.i("▶ Starting pipeline for: \"$raw\"", "ENGINE")
        emit(PipelineEvent.PhaseStarted(PipelinePhase.INPUT))
        emit(PipelineEvent.PhaseCompleted(PipelinePhase.INPUT, raw))

        // SpeechRecognizer has already handed the microphone to the pipeline.
        setOverlay("PROCESSING")

        val perceived = phase(PipelinePhase.PERCEPTION) { perceive(raw) } ?: return
        lastPerceivedInput = perceived
        setOverlay("THINKING")

        // ─── Pending conversational flows (confirmation / clarification / draft) ─
        if (pendingPilotApproval) {
            when {
                isYesVariant(perceived) -> {
                    pendingPilotApproval = false
                    runPilotApproval(true)
                    return
                }
                isNoVariant(perceived) -> {
                    pendingPilotApproval = false
                    runPilotApproval(false)
                    return
                }
            }
        }
        if (pendingIntent != null) {
            if (pendingConfirmationExpiresAtMs > 0L && System.currentTimeMillis() > pendingConfirmationExpiresAtMs) {
                expirePendingConfirmation()
            } else {
                when {
                    isYesVariant(perceived) -> { runConfirmedIntent(); return }
                    isNoVariant(perceived) -> { cancelPendingConfirmation(); return }
                }
            }
        }
        if (pendingClockIntent != null) {
            continueClockClarification(perceived)
            return
        }
        if (pendingClarification != null) {
            runContactClarification(perceived)
            return
        }
        if (pendingDraft != null) {
            runMessageDraft(perceived)
            return
        }

        if (isBriefingRequest(perceived)) {
            handleMorningBriefing()
            return
        }
        if (isDeadlineQuery(perceived)) {
            handleDeadlineQuery()
            return
        }

        // Hybrid routing: memory / current information / web / knowledge first.
        val route = requestRouter.route(perceived)
        VoxynLogger.i("[ROUTER] ${route.type} confidence=${route.confidence}", "ROUTER")
        if (route.type !in setOf(RouteType.MEMORY_SAVE, RouteType.MEMORY_FORGET, RouteType.MEMORY_RECALL)) {
            extractContextualMemoriesIfEnabled(perceived)
        }
        when (route.type) {
            RouteType.MEMORY_SAVE -> { handleMemorySave(route); return }
            RouteType.MEMORY_RECALL -> { handleMemoryRecall(route); return }
            RouteType.MEMORY_FORGET -> { handleMemoryForget(route); return }
            RouteType.WEB_REQUIRED -> { handleGeneralQuery(route, perceived); return }
            RouteType.CONVERSATIONAL -> { handleGeneralQuery(route, perceived); return }
            RouteType.WEATHER -> { handleGeneralQuery(route, perceived); return }
            RouteType.DISTANCE -> { handleGeneralQuery(route, perceived); return }
            RouteType.CURRENT_INFORMATION -> {
                if (route.params.containsKey("city")) { handleWorldTime(route); return }
                handleGeneralQuery(route, perceived); return
            }
            else -> Unit
        }

        var intent = phase(PipelinePhase.INTENT) { resolveIntent(perceived) } ?: return
        var claudeSpeak: String? = null

        if (handleConversational(intent, perceived)) return

        if (intent.action == "UNKNOWN") {
            val enrichedContext = buildEnrichedContext()
            // Hybrid general intelligence: local LLM → web → cloud, then the
            // optional cloud intent parser, then a graceful unknown response.
            val general = runCatching {
                withTimeout(60_000L) { generalQuery.resolve(perceived, enrichedContext) }
            }.getOrNull()
            if (general != null) {
                if (general.sourceUrl != null || general.route == com.voxyn.ai.IntelligenceRoute.WEB) {
                    islandSurfaceStore?.setAnswerProvenance(general.source, general.sourceUrl, general.retrievedAtEpochMs)
                }
                completeConversational("GENERAL", general.text, general.params)
                return
            }

            if (claudeResolver != null) {
                VoxynLogger.i("Local router returned UNKNOWN — invoking Claude AI fallback", "ENGINE")
                setOverlay("THINKING", "Thinking...")
                acknowledge()
                val result: ClaudeResult? = try {
                    withTimeout(12_000L) { claudeResolver.resolve("$perceived\n\nConversation context:\n$enrichedContext") }
                } catch (e: Exception) {
                    VoxynLogger.e("Claude error: ${e.message}", tag = "ENGINE"); null
                }
                if (result != null && result.intent.action != "UNKNOWN") {
                    intent = result.intent
                    claudeSpeak = result.speakOverride
                    VoxynLogger.i("Claude resolved intent: ${intent.action}", "ENGINE")
                    if (handleConversational(intent, perceived)) return
                    continuePipeline(intent, claudeSpeak, perceived)
                    return
                }
            }

            val phrase = unknownResponse()
            conversationSession.updateLastTurn("UNKNOWN", phrase)
            emit(PipelineEvent.ClarificationRequired(listOf("Unknown command")))
            setOverlay("ERROR", "Unknown command")
            delay(1500L)
            setOverlay("IDLE")
            return
        }

        continuePipeline(intent, claudeSpeak, perceived)
    }

    /**
     * Decision → execution tail of the pipeline. Shared by the normal path and
     * by clarified/confirmed intents after contact resolution or a "yes".
     */
    private suspend fun continuePipeline(originalIntent: IntentResult, claudeSpeak: String?, perceived: String) {
        var intent = originalIntent
        // ─── Communication flows (resolution, drafts, group seam) ─────────
        when {
            intent.action == "MESSAGE_GROUP" -> { respondGroupUnsupported(intent); return }
            intent.action == "CONTACT_LOOKUP" -> { handleContactLookup(intent); return }
            intent.action == "SEND_UNSUPPORTED_CHANNEL" -> { respondUnsupportedChannel(intent); return }
            intent.action in CONTACT_INTENTS -> {
                val resolved = resolveContactsForIntent(intent) ?: return
                if (resolved.action in SEND_INTENTS && !resolved.params.containsKey("message")) {
                    startMessageDraft(resolved)
                    return
                }
                if (resolved.action in SEND_INTENTS && resolved.params["recipient"].isNullOrBlank()) {
                    startRecipientDraft(resolved)
                    return
                }
                intent = resolved
            }
        }

        val confidence = phase(PipelinePhase.CONFIDENCE) { scoreConfidence(intent) } ?: return
        val risk       = phase(PipelinePhase.RISK)       { assessRisk(intent) }       ?: return
        val decision   = phase(PipelinePhase.DECISION)   { decide(intent, confidence, risk) } ?: return

        emit(PipelineEvent.DecisionMade(decision))

        when (decision) {
            is DecisionState.AwaitingConfirmation -> {
                pendingInput = perceived
                pendingIntent = intent
                val createdAt = System.currentTimeMillis()
                pendingConfirmationExpiresAtMs = createdAt + IslandApprovalRequest.DEFAULT_TIMEOUT_MS
                val promptText = "Confirm ${friendlyAction(intent.action)}?"
                val approvalReq = IslandApprovalRequest(
                    id = "confirm_${intent.action}_$createdAt",
                    title = promptText,
                    detail = confirmApprovalDetail(intent),
                    createdAtMs = createdAt
                )
                islandSurfaceStore?.setPendingApproval(approvalReq, pipelineGenerationContext.get())
                setOverlay("CONFIRMATION", promptText)
                tts.speak("Just to confirm — should I ${confirmActionPhrase(intent)}? Say yes.")
                emit(PipelineEvent.ConfirmationRequired(decision.intent))
                return
            }
            is DecisionState.AwaitingClarification -> {
                pendingInput = perceived
                if (intent.action == "SET_ALARM" || intent.action == "SET_TIMER") pendingClockIntent = intent
                val msg = when (intent.params["needs_clarification"]) {
                    "time" -> "What time should I set the alarm for?"
                    "AM or PM" -> "Is that AM or PM?"
                    "duration" -> "How long should I set the timer for?"
                    "unit" -> "Is that seconds, minutes, or hours?"
                    else -> decision.missing.firstOrNull() ?: "Please clarify."
                }
                setOverlay("ERROR", msg)
                tts.speak(msg)
                emit(PipelineEvent.ClarificationRequired(listOf(msg)))
                delay(1500L)
                setOverlay("IDLE")
                return
            }
            is DecisionState.Rejected -> {
                setOverlay("ERROR", "Action rejected")
                tts.speak("Action rejected.")
                delay(1500L)
                setOverlay("IDLE")
                return
            }
            is DecisionState.Execute -> Unit
        }

        acknowledge()

        // ─── Handling Smart Chain Commands ───────────────────────────
        if (intent.action == "CHAIN" || intent.params.containsKey("steps")) {
            val stepsStr = intent.params["steps"] ?: "[]"
            runChainExecution(intent.action, stepsStr, claudeSpeak)
            return
        }

        executeIntent(intent, claudeSpeak)
    }

    /** Executes a single, already-decided intent through plan → verify → learn. */
    private suspend fun executeIntent(intent: IntentResult, claudeSpeak: String?) {
        val actionText = friendlyAction(intent.action)
        setOverlay("PLANNING", "Planning $actionText")
        val plan = phase(PipelinePhase.PLAN) { buildPlan(intent) } ?: run {
            islandSurfaceStore?.setVerificationResult(intent.action, "Planning failed", pipelineGenerationContext.get())
            return
        }
        setOverlay("EXECUTING", actionText)
        val executed = executeWithRecovery(plan) ?: run {
            islandSurfaceStore?.setVerificationResult(intent.action, "Execution failed before verification", pipelineGenerationContext.get())
            return
        }
        setOverlay("VERIFYING", "Verifying $actionText")
        val outcome  = phase(PipelinePhase.VERIFY) { verify(executed) }  ?: return

        emit(PipelineEvent.VerificationResult(outcome))
        islandSurfaceStore?.setVerificationResult(
            intent.action,
            when (outcome) {
                VerificationOutcome.Success -> "Verified"
                VerificationOutcome.PartialSuccess -> "Partially verified"
                VerificationOutcome.Failure -> "Failed verification"
                VerificationOutcome.NeedsRollback -> "Rollback required"
                VerificationOutcome.Unverified -> "Handed off"
            },
            pipelineGenerationContext.get()
        )

        val stepOutput = executed.steps.lastOrNull()?.result?.takeIf { it.isNotBlank() }
        if (intent.action == "PILOT_GOAL" && pilotAgent?.hasPausedSession() == true) {
            pendingPilotApproval = true
            pendingConfirmationExpiresAtMs = System.currentTimeMillis() + IslandApprovalRequest.DEFAULT_TIMEOUT_MS
            val promptText = pilotAgent.currentApprovalSummary() ?: "Confirm Pilot action?"
            setOverlay("CONFIRMATION", promptText)
            val speech = stepOutput ?: promptText
            tts.speak(speech)
            conversationSession.updateLastTurn(intent.action, speech)
            emit(PipelineEvent.ConfirmationRequired(intent))
            return
        }

        val isSuccess = outcome is VerificationOutcome.Success || outcome is VerificationOutcome.Unverified
        setOverlay(if (isSuccess) "SUCCESS" else "ERROR", if (outcome == VerificationOutcome.Success) "Completed" else if (outcome == VerificationOutcome.Unverified) "Opened" else "Failed")

        val speech = when {
            intent.action in RESULT_SPEECH_ACTIONS && stepOutput != null -> stepOutput
            outcome == VerificationOutcome.Success -> claudeSpeak ?: friendlySuccess(intent.action, intent.params, outcome)
            else -> friendlySuccess(intent.action, intent.params, outcome)
        }
        val appSwitchingAction = intent.action in APP_SWITCHING_ACTIONS
        if (appSwitchingAction) {
            tts.speak(speech)
            delay(800L)
        } else {
            setOverlay("SPEAKING", speech)
            tts.speakAndWait(speech)
        }
        conversationSession.updateLastTurn(intent.action, speech)

        phase(PipelinePhase.LEARN) { learn(intent, outcome) }
        pendingInput = null
        pendingIntent = null
        pendingConfirmationExpiresAtMs = 0L
        emit(PipelineEvent.PipelineComplete)
        VoxynLogger.i("✓ Pipeline complete", "ENGINE")

        setOverlay("IDLE")
    }

    // ─── Confirmation (yes / no) ───────────────────────────────────────

    private suspend fun runPilotApproval(approved: Boolean) {
        val agent = pilotAgent
        if (agent == null) {
            setOverlay("IDLE")
            emit(PipelineEvent.PipelineComplete)
            return
        }
        setOverlay(if (approved) "EXECUTING" else "IDLE", if (approved) "Resuming Pilot" else "Pilot cancelled")
        val res = agent.resumeAfterApproval(approved)
        if (agent.hasPausedSession()) {
            pendingPilotApproval = true
            pendingConfirmationExpiresAtMs = System.currentTimeMillis() + IslandApprovalRequest.DEFAULT_TIMEOUT_MS
            val msg = (res as? PhaseResult.Success)?.value ?: agent.currentApprovalSummary() ?: "Confirm next Pilot step?"
            setOverlay("CONFIRMATION", agent.currentApprovalSummary() ?: msg)
            tts.speak(msg)
            emit(PipelineEvent.ConfirmationRequired(IntentResult("PILOT_GOAL", emptyMap(), 1.0f, msg)))
            return
        }
        val speech = when (res) {
            is PhaseResult.Success -> {
                setOverlay("SUCCESS", "Completed")
                res.value
            }
            is PhaseResult.Failure -> {
                setOverlay("ERROR", "Failed")
                res.error
            }
        }
        tts.speak(speech)
        conversationSession.updateLastTurn("PILOT_GOAL", speech)
        emit(PipelineEvent.PipelineComplete)
        delay(800L)
        setOverlay("IDLE")
    }

    private suspend fun runConfirmedIntent() {
        val intent = pendingIntent ?: return
        pendingIntent = null
        pendingInput = null
        pendingConfirmationExpiresAtMs = 0L
        islandSurfaceStore?.setPendingApproval(null, pipelineGenerationContext.get())
        val confirmedParams = intent.params.toMutableMap().apply { put("confirmed", "true") }
        val confirmedIntent = intent.copy(params = confirmedParams)
        VoxynLogger.i("Confirmed: ${confirmedIntent.action} — executing", "ENGINE")
        acknowledge()
        executeIntent(confirmedIntent, null)
    }

    private fun cancelPendingConfirmation() {
        pendingIntent = null
        pendingInput = null
        pendingConfirmationExpiresAtMs = 0L
        islandSurfaceStore?.setPendingApproval(null, pipelineGenerationContext.get())
        val speech = "Okay, cancelled."
        tts.speak(speech)
        conversationSession.updateLastTurn("CANCELLED", speech)
        setOverlay("IDLE")
        emit(PipelineEvent.PipelineComplete)
        VoxynLogger.i("✓ Confirmation cancelled", "ENGINE")
    }

    private fun expirePendingConfirmation() {
        pendingIntent = null
        pendingPilotApproval = false
        pendingInput = null
        pendingConfirmationExpiresAtMs = 0L
        islandSurfaceStore?.setPendingApproval(null, pipelineGen)
        val speech = "That confirmation timed out, Sir."
        tts.speak(speech)
        conversationSession.updateLastTurn("EXPIRED", speech)
        setOverlay("IDLE")
        emit(PipelineEvent.PipelineComplete)
    }

    // ─── Contact resolution & message drafts ───────────────────────────

    private suspend fun resolveContactsForIntent(intent: IntentResult): IntentResult? {
        val name = (intent.params["recipient"] ?: intent.params["contact"] ?: "").trim()
        if (name.isBlank()) return intent
        var resolution = contactResolver.resolve(name)
        var resolvedIntent = intent

        // If "send whatsapp to Sri Ram" split a multi-word contact name into recipient="Sri", message="Ram",
        // try resolving the combined phrase as the contact before failing.
        val trailingMsg = intent.params["message"]?.trim().orEmpty()
        if (resolution is ContactResolution.NotFound && trailingMsg.isNotEmpty() && !trailingMsg.contains(' ')) {
            val combined = "$name $trailingMsg"
            val combinedRes = contactResolver.resolve(combined)
            if (combinedRes !is ContactResolution.NotFound) {
                resolution = combinedRes
                val trimmedParams = intent.params.toMutableMap()
                trimmedParams.remove("message")
                if (trimmedParams.containsKey("recipient")) trimmedParams["recipient"] = combined
                else trimmedParams["contact"] = combined
                resolvedIntent = intent.copy(params = trimmedParams)
            }
        }

        return when (resolution) {
            is ContactResolution.Unique -> {
                val params = resolvedIntent.params.toMutableMap()
                params["contact"] = resolution.displayName
                params["phone"] = resolution.phoneNumber
                if (params.containsKey("recipient")) params["recipient"] = resolution.displayName
                VoxynLogger.i(
                    "COMMUNICATION: recipient=${resolution.displayName} phone=${resolution.phoneNumber} action=${resolvedIntent.action} status=RESOLVED",
                    "ENGINE"
                )
                resolvedIntent.copy(params = params)
            }
            is ContactResolution.Ambiguous -> {
                pendingClarification = ContactClarificationState(resolvedIntent, resolution.candidates, name)
                val prompt = "I found ${resolution.candidates.size} contacts named $name. Which one?"
                tts.speak(prompt)
                conversationSession.updateLastTurn(resolvedIntent.action, prompt)
                setOverlay("CLARIFICATION", "Which contact?")
                emit(PipelineEvent.ClarificationRequired(resolution.candidates.map { it.first }))
                null
            }
            ContactResolution.NotFound -> {
                val prompt = "I couldn't find a contact named $name."
                tts.speak(prompt)
                conversationSession.updateLastTurn(resolvedIntent.action, prompt)
                setOverlay("ERROR", "Contact not found")
                emit(PipelineEvent.ClarificationRequired(listOf("Contact not found: $name")))
                null
            }
        }
    }

    private suspend fun runContactClarification(perceived: String) {
        val state = pendingClarification ?: return
        val normalized = perceived.trim().lowercase()
        if (isNoVariant(normalized) || normalized == "forget it") {
            pendingClarification = null
            val prompt = "Cancelled."
            tts.speak(prompt)
            conversationSession.updateLastTurn("CANCELLED", prompt)
            setOverlay("IDLE")
            emit(PipelineEvent.PipelineComplete)
            return
        }
        val ordinalIndex = when (normalized) {
            "1", "one", "first", "the first one", "first one" -> 0
            "2", "two", "second", "the second one", "second one" -> 1
            "3", "three", "third", "the third one", "third one" -> 2
            else -> null
        }
        val matched = ordinalIndex?.let { state.candidates.getOrNull(it) } ?: state.candidates.firstOrNull {
            it.first.lowercase() == normalized ||
                it.first.lowercase().contains(normalized) ||
                normalized.contains(it.first.lowercase())
        }
        if (matched != null) {
            pendingClarification = null
            if (!state.askedFor.equals(matched.first, ignoreCase = true) && state.askedFor.length in 2..32) {
                memory.saveContactAlias(state.askedFor, matched.first)
            }
            continuePipeline(buildResolvedIntent(state.intent, matched.first, matched.second), null, perceived)
            return
        }
        when (val res = contactResolver.resolve(perceived)) {
            is ContactResolution.Unique -> {
                pendingClarification = null
                if (!state.askedFor.equals(res.displayName, ignoreCase = true) && state.askedFor.length in 2..32) {
                    memory.saveContactAlias(state.askedFor, res.displayName)
                }
                continuePipeline(buildResolvedIntent(state.intent, res.displayName, res.phoneNumber), null, perceived)
            }
            is ContactResolution.Ambiguous -> {
                pendingClarification = ContactClarificationState(state.intent, res.candidates, perceived, attempts = state.attempts + 1)
                val prompt = "I found ${res.candidates.size} contacts named $perceived. Which one?"
                tts.speak(prompt)
                conversationSession.updateLastTurn(state.intent.action, prompt)
                setOverlay("CLARIFICATION", "Which contact?")
                emit(PipelineEvent.ClarificationRequired(res.candidates.map { it.first }))
            }
            ContactResolution.NotFound -> {
                if (state.attempts >= 1) {
                    pendingClarification = null
                    val prompt = "I couldn't find a contact named $perceived. Contact lookup cancelled."
                    tts.speak(prompt)
                    conversationSession.updateLastTurn(state.intent.action, prompt)
                    setOverlay("IDLE")
                    emit(PipelineEvent.PipelineComplete)
                } else {
                    pendingClarification = state.copy(attempts = state.attempts + 1)
                    val prompt = "I still couldn't find a contact named $perceived. Say the full name, or say cancel."
                    tts.speak(prompt)
                    conversationSession.updateLastTurn(state.intent.action, prompt)
                    setOverlay("ERROR", "Contact not found")
                    emit(PipelineEvent.ClarificationRequired(listOf("Contact not found: $perceived")))
                }
            }
        }
    }

    private fun buildResolvedIntent(intent: IntentResult, name: String, phone: String): IntentResult {
        val params = intent.params.toMutableMap()
        params["contact"] = name
        params["phone"] = phone
        if (params.containsKey("recipient")) params["recipient"] = name
        return intent.copy(params = params)
    }

    private fun startMessageDraft(intent: IntentResult) {
        val recipient = intent.params["recipient"] ?: intent.params["contact"] ?: ""
        pendingDraft = MessageDraftState(
            recipient = recipient.takeIf { it.isNotBlank() },
            phone = intent.params["phone"],
            message = null,
            channel = intent.params["channel"] ?: "sms",
            action = intent.action
        )
        val prompt = "What should I say to $recipient?"
        tts.speak(prompt)
        conversationSession.updateLastTurn(intent.action, prompt)
        setOverlay("LISTENING", "Awaiting message")
        emit(PipelineEvent.ClarificationRequired(listOf("Message body")))
    }

    private fun startRecipientDraft(intent: IntentResult) {
        pendingDraft = MessageDraftState(
            recipient = null,
            phone = null,
            message = intent.params["message"],
            channel = intent.params["channel"] ?: "sms",
            action = intent.action
        )
        val prompt = "Who should I send it to?"
        tts.speak(prompt)
        conversationSession.updateLastTurn(intent.action, prompt)
        setOverlay("LISTENING", "Awaiting contact")
        emit(PipelineEvent.ClarificationRequired(listOf("Recipient")))
    }

    private suspend fun runMessageDraft(perceived: String) {
        val draft = pendingDraft ?: return
        val normalized = perceived.trim().lowercase()
        if (isNoVariant(normalized) || normalized == "forget it") {
            pendingDraft = null
            val prompt = "Cancelled."
            tts.speak(prompt)
            conversationSession.updateLastTurn("CANCELLED", prompt)
            setOverlay("IDLE")
            emit(PipelineEvent.PipelineComplete)
            return
        }
        if (draft.recipient == null) {
            when (val res = contactResolver.resolve(perceived)) {
                is ContactResolution.Unique -> {
                    pendingDraft = null
                    continuePipeline(buildDraftIntent(draft.copy(recipient = res.displayName, phone = res.phoneNumber)), null, perceived)
                }
                is ContactResolution.Ambiguous -> {
                    pendingClarification = ContactClarificationState(buildDraftIntent(draft), res.candidates, perceived)
                    pendingDraft = null
                    val prompt = "I found ${res.candidates.size} contacts named $perceived. Which one?"
                    tts.speak(prompt)
                    conversationSession.updateLastTurn("SEND_MESSAGE", prompt)
                    setOverlay("CLARIFICATION", "Which contact?")
                    emit(PipelineEvent.ClarificationRequired(res.candidates.map { it.first }))
                }
                ContactResolution.NotFound -> {
                    if (draft.attempts >= 1) {
                        pendingDraft = null
                        val prompt = "I couldn't find a contact named $perceived. Message cancelled."
                        tts.speak(prompt)
                        conversationSession.updateLastTurn("SEND_MESSAGE", prompt)
                        setOverlay("IDLE")
                        emit(PipelineEvent.PipelineComplete)
                    } else {
                        pendingDraft = draft.copy(attempts = draft.attempts + 1)
                        val prompt = "I couldn't find a contact named $perceived. Say the name again or say cancel."
                        tts.speak(prompt)
                        conversationSession.updateLastTurn("SEND_MESSAGE", prompt)
                        setOverlay("ERROR", "Contact not found")
                        emit(PipelineEvent.ClarificationRequired(listOf("Contact not found: $perceived")))
                    }
                }
            }
            return
        }
        pendingDraft = null
        continuePipeline(buildDraftIntent(draft.copy(message = perceived)), null, perceived)
    }

    private fun buildDraftIntent(draft: MessageDraftState): IntentResult {
        val params = mutableMapOf<String, String>()
        params["channel"] = draft.channel
        draft.recipient?.let {
            params["recipient"] = it
            params["contact"] = it
        }
        draft.phone?.let { params["phone"] = it }
        draft.message?.let { params["message"] = it }
        return IntentResult(
            action = draft.action,
            params = params,
            confidence = 0.95f,
            rawInput = ""
        )
    }

    // ─── Communication responses ───────────────────────────────────────

    private fun respondGroupUnsupported(intent: IntentResult) {
        val group = intent.params["group"] ?: ""
        val prompt = "I can't send to groups yet. Group messaging support is coming."
        tts.speak(prompt)
        conversationSession.updateLastTurn(intent.action, prompt)
        VoxynLogger.w("COMMUNICATION: group=$group action=MESSAGE_GROUP status=UNSUPPORTED", "ENGINE")
        setOverlay("ERROR", "Groups not supported")
        emit(PipelineEvent.PipelineComplete)
    }

    private fun respondUnsupportedChannel(intent: IntentResult) {
        val channel = intent.params["channel"] ?: ""
        val prompt = "I can only send messages through SMS or WhatsApp."
        tts.speak(prompt)
        conversationSession.updateLastTurn(intent.action, prompt)
        VoxynLogger.w("COMMUNICATION: channel=$channel action=SEND_MESSAGE status=UNSUPPORTED_CHANNEL", "ENGINE")
        setOverlay("ERROR", "Unsupported app")
        emit(PipelineEvent.PipelineComplete)
    }

    private suspend fun handleContactLookup(intent: IntentResult) {
        val name = intent.params["contact"] ?: ""
        when (val res = contactResolver.resolve(name)) {
            is ContactResolution.Unique -> {
                val prompt = "${res.displayName.replaceFirstChar { it.uppercase() }}'s number is ${res.phoneNumber}."
                tts.speak(prompt)
                conversationSession.updateLastTurn(intent.action, prompt)
                VoxynLogger.i(
                    "COMMUNICATION: recipient=${res.displayName} phone=${res.phoneNumber} action=CONTACT_LOOKUP status=SUCCESS",
                    "ENGINE"
                )
            }
            is ContactResolution.Ambiguous -> {
                pendingClarification = ContactClarificationState(intent, res.candidates, name)
                val prompt = "I found ${res.candidates.size} contacts named $name. Which one?"
                tts.speak(prompt)
                conversationSession.updateLastTurn(intent.action, prompt)
                emit(PipelineEvent.ClarificationRequired(res.candidates.map { it.first }))
            }
            ContactResolution.NotFound -> {
                val prompt = "I couldn't find a contact named $name."
                tts.speak(prompt)
                conversationSession.updateLastTurn(intent.action, prompt)
                emit(PipelineEvent.ClarificationRequired(listOf("Contact not found: $name")))
            }
        }
        setOverlay("IDLE")
        emit(PipelineEvent.PipelineComplete)
    }

    // ─── Smart Chain Execution ────────────────────────────────────────

    private suspend fun runChainExecution(action: String, stepsJsonStr: String, claudeSpeak: String?) {
        VoxynLogger.i("Executing Smart Chain sequence: $stepsJsonStr", "ENGINE")
        setOverlay("PLANNING", "Planning sequence")
        val stepsList = mutableListOf<String>()
        runCatching {
            val arr = JSONArray(stepsJsonStr)
            for (i in 0 until arr.length()) {
                stepsList.add(arr.getString(i))
            }
        }.onFailure {
            stepsList.addAll(stepsJsonStr.replace("[", "").replace("]", "").replace("\"", "").split(","))
        }

        val chainPlanSteps = mutableListOf<ActionStep>()
        stepsList.forEachIndexed { idx, rawStep ->
            val clean = rawStep.trim()
            val (act, params) = if (clean.contains(":")) {
                val parts = clean.split(":")
                parts[0] to mapOf("app_name" to parts[1], "contact" to parts[1], "destination" to parts[1])
            } else {
                clean to emptyMap()
            }
            chainPlanSteps.add(ActionStep("step_$idx", act, act, params))
        }

        val plan = ExecutionPlan(chainPlanSteps)
        emit(PipelineEvent.PhaseCompleted(PipelinePhase.PLAN, "Chain plan built (${chainPlanSteps.size} steps)"))

        var cur = plan
        val executionResults = mutableListOf<Pair<ActionStep, String>>()
        while (!cur.isComplete) {
            val step = cur.currentAction ?: break
            emit(PipelineEvent.ExecutionStepStarted(step))

            val friendly = friendlyAction(step.actionType)
            setOverlay("SPEAKING", friendly)
            tts.speakAndWait(friendly)
            setOverlay("EXECUTING", friendly)

            val result = executor.execute(step)
            if (result is PhaseResult.Failure) {
                islandSurfaceStore?.setVerificationResult(action, "Execution failed at ${step.actionType}", pipelineGenerationContext.get())
                setOverlay("ERROR", "Chain failed at ${step.actionType}")
                tts.speak("Failed to ${step.actionType}")
                emit(PipelineEvent.PhaseFailed(PipelinePhase.EXECUTE, result.error, false))
                delay(1500L)
                setOverlay("IDLE")
                return
            }

            val value = (result as PhaseResult.Success).value
            executionResults += step to value
            emit(PipelineEvent.ExecutionStepCompleted(step, value))
            cur = cur.advance()
            delay(500L) // 500ms gap between steps
        }

        setOverlay("VERIFYING", "Verifying sequence")
        val outcomes = executionResults.map { (step, result) -> executor.verify(step, result) }
        val outcome = combineVerification(outcomes)
        emit(PipelineEvent.VerificationResult(outcome))
        islandSurfaceStore?.setVerificationResult(
            action,
            when (outcome) {
                VerificationOutcome.Success -> "Verified"
                VerificationOutcome.PartialSuccess -> "Partially verified"
                VerificationOutcome.Failure -> "Failed verification"
                VerificationOutcome.NeedsRollback -> "Rollback required"
                VerificationOutcome.Unverified -> "Outcome unverified"
            },
            pipelineGenerationContext.get()
        )
        val chainResponse = when (outcome) {
            VerificationOutcome.Success -> "Sequence completed."
            VerificationOutcome.PartialSuccess -> "Sequence completed, but some steps were only partly verified."
            VerificationOutcome.Unverified -> "Sequence ran, but I couldn't verify every step."
            VerificationOutcome.NeedsRollback -> "A step needs to be undone. Please check the device."
            VerificationOutcome.Failure -> "The sequence ran, but verification failed."
        }
        setOverlay(if (outcome == VerificationOutcome.Success) "SUCCESS" else "ERROR", "Chain result")
        val finalResponse = if (outcome == VerificationOutcome.Success) claudeSpeak ?: chainResponse else chainResponse
        setOverlay("SPEAKING", finalResponse)
        tts.speakAndWait(finalResponse)
        setOverlay(if (outcome == VerificationOutcome.Success) "SUCCESS" else "ERROR", "Chain result")
        conversationSession.updateLastTurn(action, finalResponse)
        pendingInput = null
        emit(PipelineEvent.PipelineComplete)
        VoxynLogger.i("✓ Chain execution completed successfully", "ENGINE")

        delay(1500L)
        setOverlay("IDLE")
    }

    // ─── Recovery ─────────────────────────────────────────────────────

    private suspend fun executeWithRecovery(plan: ExecutionPlan): ExecutionTrace? {
        val first = executeAttempt(plan)
        if (first is PhaseResult.Success) return first.value
        val firstFailure = first as? PhaseResult.Failure ?: return null
        val retrySafe = plan.steps.size == 1 && plan.steps.all { step ->
            executor.capabilityRegistry.find(step)?.retrySafe == true
        }
        if (!firstFailure.canFallback || !retrySafe) {
            reportExecutionFailure(firstFailure.error)
            return null
        }
        VoxynLogger.w("Attempt 1 failed — retrying", "ENGINE")
        val second = executeAttempt(plan)
        if (second is PhaseResult.Success) return second.value
        val lastError = (second as? PhaseResult.Failure)?.error ?: firstFailure.error
        VoxynLogger.w("Both attempts failed", "ENGINE")
        reportExecutionFailure(lastError)
        return null
    }

    private fun reportExecutionFailure(error: String) {
        val reason = error.takeIf { it.isNotBlank() } ?: "I couldn't complete that action."
        tts.speak(reason)
        emit(PipelineEvent.ClarificationRequired(listOf(reason)))
        setOverlay("ERROR", "Failed")
    }

    private suspend fun executeAttempt(plan: ExecutionPlan): PhaseResult<ExecutionTrace> {
        emit(PipelineEvent.PhaseStarted(PipelinePhase.EXECUTE))
        return try {
            withTimeout(phaseTimeoutMs) { executePlan(plan) }.also { r ->
                when (r) {
                    is PhaseResult.Success -> {
                        emit(PipelineEvent.PhaseCompleted(PipelinePhase.EXECUTE, "${r.value.steps.size} step(s) executed"))
                    }
                    is PhaseResult.Failure -> {
                        emit(PipelineEvent.PhaseFailed(PipelinePhase.EXECUTE, r.error, r.canFallback))
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            emit(PipelineEvent.PhaseFailed(PipelinePhase.EXECUTE, "Timeout", false))
            PhaseResult.Failure("That took too long. Try again.", false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(PipelineEvent.PhaseFailed(PipelinePhase.EXECUTE, e.message ?: "Error", true))
            PhaseResult.Failure(e.message ?: "Execution failed", true)
        }
    }

    // ─── Phase runner ─────────────────────────────────────────────────

    private suspend fun <T> phase(p: PipelinePhase, block: suspend () -> PhaseResult<T>): T? {
        if (activeJob?.isActive != true) return null
        emit(PipelineEvent.PhaseStarted(p))
        return try {
            when (val r = withTimeout(phaseTimeoutMs) { block() }) {
                is PhaseResult.Success -> {
                    emit(PipelineEvent.PhaseCompleted(p, r.value.toString().take(80)))
                    r.value
                }
                is PhaseResult.Failure -> {
                    emit(PipelineEvent.PhaseFailed(p, r.error, r.canFallback))
                    null
                }
            }
        } catch (e: TimeoutCancellationException) {
            emit(PipelineEvent.PhaseFailed(p, "Timeout", false)); null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            emit(PipelineEvent.PhaseFailed(p, e.message ?: "Error", true)); null
        }
    }

    // ─── Phase implementations ────────────────────────────────────────

    private fun perceive(raw: String): PhaseResult<String> {
        VoxynLogger.i("[REQUEST] \"$raw\"", "ENGINE")
        val c = speechNormalizer.normalize(raw)
        return if (c.isEmpty()) PhaseResult.Failure("Empty input") else PhaseResult.Success(c)
    }

    // ─── Hybrid conversational handlers ────────────────────────────────

    private fun handleMemorySave(route: RouteDecision) {
        val note = route.params["note"]
        if (note.isNullOrBlank()) {
            unknownResponse()
            setOverlay("IDLE")
            return
        }
        setOverlay("THINKING", "Remembering...")
        scope.launch { memory.saveNote(note) }
        completeConversational("MEMORY_SAVE", "Got it. I'll remember that.")
    }

    private suspend fun handleMemoryRecall(route: RouteDecision) {
        val topic = route.params["topic"] ?: ""
        var notes = memory.recallNotes(topic)
        if (notes.isEmpty() && topic.isNotBlank()) {
            val words = topic.split(Regex("[^a-zA-Z0-9]+")).filter { it.length >= 3 }
            val fallback = words.flatMap { memory.recallNotes(it) }.distinct()
            if (fallback.isNotEmpty()) {
                notes = fallback
            }
        }
        if (notes.isEmpty()) {
            val raw = route.params["raw"] ?: topic
            if (raw.startsWith("when is", ignoreCase = true) || raw.startsWith("where is", ignoreCase = true)) {
                handleGeneralQuery(route, raw)
                return
            }
            val speech = if (topic.isBlank()) "I don't remember anything yet." else "I don't have any notes about $topic."
            completeConversational("MEMORY_RECALL", speech)
        } else {
            val speech = "You told me: ${notes.joinToString(" And also: ")}"
            completeConversational("MEMORY_RECALL", speech)
        }
    }

    private suspend fun handleMemoryForget(route: RouteDecision) {
        val topic = route.params["topic"] ?: ""
        if (topic.isBlank() || topic == "that" || topic == "it") {
            val removed = memory.forgetLast()
            val speech = if (removed) "I've forgotten that." else "I don't have any notes to forget."
            completeConversational("MEMORY_FORGET", speech)
        } else {
            val count = memory.forgetNotes(topic)
            val speech = if (count > 0) "I've forgotten what you told me about $topic." else "I didn't find any notes about $topic."
            completeConversational("MEMORY_FORGET", speech)
        }
    }

    private suspend fun handleWorldTime(route: RouteDecision) {
        val city = route.params["city"] ?: return
        val speech = worldTimeProvider.timeIn(city)
        if (speech != null) {
            completeConversational("WORLD_TIME", speech, mapOf("kind" to "time", "location" to city))
        } else {
            completeConversational("WORLD_TIME", "I don't know the time zone for $city.")
        }
    }

    /**
     * Single entry point for every non-deterministic route
     * (WEB_REQUIRED / CONVERSATIONAL / WEATHER / DISTANCE). The hybrid resolver
     * owns the local → web → cloud decision; here we only speak the result.
     */
    private suspend fun handleGeneralQuery(route: RouteDecision, perceived: String) {
        val query = route.params["query"] ?: perceived
        setOverlay("THINKING", "Thinking...")
        VoxynLogger.i("[AI] General query: \"$query\" (${route.type})", "AI")
        val enrichedContext = buildEnrichedContext()
        val result = runCatching {
            withTimeout(60_000L) {
                generalQuery.resolve(
                    query = query,
                    conversationContext = enrichedContext,
                    forceWeb = route.type == RouteType.WEB_REQUIRED || route.type == RouteType.CURRENT_INFORMATION
                )
            }
        }.getOrNull()
        if (result != null) {
            val params = result.params + buildMap {
                result.sourceUrl?.let { put("source_url", it) }
                put("source", result.source)
                put("retrieved_at", result.retrievedAtEpochMs.toString())
            }
            if (result.sourceUrl != null || result.route == com.voxyn.ai.IntelligenceRoute.WEB) {
                islandSurfaceStore?.setAnswerProvenance(result.source, result.sourceUrl, result.retrievedAtEpochMs)
                emit(PipelineEvent.AnswerProvenance(result.source, result.sourceUrl, result.retrievedAtEpochMs))
            }
            completeConversational(route.type.name, result.text, params)
        } else {
            val fallback = if (route.type == RouteType.WEB_REQUIRED || route.type == RouteType.CURRENT_INFORMATION) {
                "I couldn't verify that with a current web source just now."
            } else localKnowledge.cantFind()
            completeConversational(route.type.name, fallback)
        }
    }

    private suspend fun extractContextualMemoriesIfEnabled(perceived: String) {
        runCatching {
            if (!memory.isAutoMemoryEnabled()) return
            val extracted = com.voxyn.memory.ContextualMemoryExtractor.extract(perceived)
            for (item in extracted) {
                memory.saveNote(item.note)
            }
        }
    }

    private suspend fun buildEnrichedContext(): String {
        val base = conversationSession.getContext()
        val deviceCtx = runCatching { contextEngine?.getContextSummary() }.getOrNull()?.takeIf { it.isNotBlank() && it != "No active context" }
        val notes = runCatching { memory.notesList().takeLast(6) }.getOrDefault(emptyList())
        val prefs = runCatching { memory.getAllPreferences() }.getOrDefault(emptyMap())
        return buildString {
            if (base.isNotBlank()) appendLine(base)
            if (deviceCtx != null) appendLine("Device context: $deviceCtx")
            if (notes.isNotEmpty()) appendLine("Known user facts: ${notes.joinToString("; ")}")
            if (prefs.isNotEmpty()) {
                val prefText = prefs.entries.take(5).joinToString(", ") { "${it.key}=${it.value}" }
                appendLine("User preferences: $prefText")
            }
        }.trim()
    }

    private fun isBriefingRequest(perceived: String): Boolean {
        val q = perceived.trim().lowercase().trimEnd('.', '!', '?')
        return q in setOf(
            "morning briefing", "daily briefing", "afternoon briefing", "evening briefing",
            "give me my briefing", "give me my morning briefing", "what is my briefing",
            "what's my briefing", "brief me"
        ) || Regex("^give me(?: a| my)? (?:morning |daily |evening )?briefing$").matches(q)
    }

    private fun isDeadlineQuery(perceived: String): Boolean {
        val q = perceived.trim().lowercase().trimEnd('.', '!', '?')
        return q.contains("deadline") || q.contains("deadlines") || q.contains("study schedule")
    }

    private suspend fun handleMorningBriefing() {
        setOverlay("THINKING", "Preparing briefing...")
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val notes = runCatching { memory.notesList() }.getOrDefault(emptyList())
        val todos = todoRepository?.items?.value?.filter { !it.completed } ?: emptyList()
        val activities = activityRepository?.activities?.value ?: emptyList()
        val nextReminder = activities.minByOrNull { it.dueAtMillis }?.title

        val city = runCatching { memory.getPreference("city") }.getOrNull()
            ?: notes.firstNotNullOfOrNull { note ->
                Regex("(?:lives in|from) ([A-Za-z\\s]{2,30})", RegexOption.IGNORE_CASE)
                    .find(note)?.groupValues?.get(1)?.trim()
            }
        val weatherSummary = if (!city.isNullOrBlank() && weatherProvider != null) {
            withTimeoutOrNull(2_500L) {
                runCatching { weatherProvider.forecast(city, 0)?.text }.getOrNull()
            }
        } else null
        val topHeadline = if (newsProvider != null) {
            withTimeoutOrNull(2_500L) {
                runCatching { newsProvider.search("top headlines")?.text?.substringBefore('.') }.getOrNull()
            }
        } else null

        val deadlines = (notes + todos.map { it.title }).mapNotNull {
            com.voxyn.proactive.StudyScheduleHelper.parseDeadline(it)
        }
        val deadlineLine = com.voxyn.proactive.StudyScheduleHelper.formatBriefingLine(deadlines)

        val briefing = com.voxyn.proactive.MorningBriefingBuilder.build(
            com.voxyn.proactive.BriefingContext(
                hourOfDay = hour,
                weatherSummary = weatherSummary,
                openTodoCount = todos.size,
                nextReminderTitle = nextReminder,
                topHeadline = topHeadline
            )
        )
        val finalSpeech = if (deadlineLine != null) "${briefing.spokenText} $deadlineLine" else briefing.spokenText
        completeConversational("MORNING_BRIEFING", finalSpeech)
    }

    private suspend fun handleDeadlineQuery() {
        val notes = runCatching { memory.notesList() }.getOrDefault(emptyList())
        val todos = todoRepository?.items?.value?.filter { !it.completed }?.map { it.title } ?: emptyList()
        val deadlines = (notes + todos).mapNotNull { com.voxyn.proactive.StudyScheduleHelper.parseDeadline(it) }
        val line = com.voxyn.proactive.StudyScheduleHelper.formatBriefingLine(deadlines)
            ?: "You have no saved study deadlines right now, Sir."
        completeConversational("STUDY_DEADLINES", line)
    }

    private fun completeConversational(action: String, speech: String, params: Map<String, String> = emptyMap()) {
        tts.speak(speech)
        conversationSession.updateLastTurn(action, speech, params)
        emit(PipelineEvent.PipelineComplete)
        VoxynLogger.i("✓ Conversational response: \"$speech\"", "ENGINE")
        setOverlay("IDLE")
    }

    /**
     * Natural conversational replies (time, date, greetings, small talk) so
     * VOXYN feels like a person rather than a command shell.
     */
    private fun handleConversational(intent: IntentResult, perceived: String): Boolean {
        val response: String? = when (intent.action) {
            "TIME" -> "It's ${SimpleDateFormat("h:mm a", Locale.US).format(Calendar.getInstance().time)}, Sir."
            "DATE" -> "Today is ${SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Calendar.getInstance().time)}, Sir."
            "GREETING" -> when {
                perceived.contains("good morning") -> "Good morning, Sir! How can I help?"
                perceived.contains("good afternoon") -> "Good afternoon, Sir! What do you need?"
                perceived.contains("good evening") -> "Good evening, Sir! What do you need?"
                else -> "Hey, Sir! What do you need?"
            }
            "THANKS" -> "Anytime, Sir."
            "CAPABILITIES" -> "I can open apps, control WiFi, Bluetooth, volume, flashlight, brightness, set timers and alarms, take screenshots, and more, Sir."
            "SMALLTALK" -> when {
                perceived.contains("how are you") -> "I'm doing great, Sir. What do you need?"
                perceived.contains("who are you") -> "I'm VOXYN, your personal assistant, Sir."
                perceived.contains("your name") -> "I'm VOXYN, Sir."
                perceived.contains("are you") -> "Always here for you, Sir."
                perceived.contains("what's that") || perceived.contains("what is that") -> "That's me — VOXYN, Sir."
                perceived.contains("what's up") || perceived.contains("what is up") -> "Not much, Sir. What do you need?"
                perceived.contains("good job") || perceived.contains("great") -> "Thanks, Sir! Happy to help."
                else -> null
            }
            else -> null
        }
        val resp = response ?: return false
        val params = when (intent.action) {
            "TIME" -> mapOf("kind" to "time")
            "DATE" -> mapOf("kind" to "date")
            else -> emptyMap()
        }
        tts.speak(resp)
        conversationSession.updateLastTurn(intent.action, resp, params)
        setOverlay("IDLE")
        emit(PipelineEvent.PipelineComplete)
        VoxynLogger.i("✓ Conversational response: \"$resp\"", "ENGINE")
        return true
    }

    private fun resolveIntent(perceived: String): PhaseResult<IntentResult> {
        val routed = intentRouter.route(perceived)
        if (routed.action != "UNKNOWN") return PhaseResult.Success(routed)
        val cached = learnedCommands?.lookup(perceived)
        return if (cached != null) {
            VoxynLogger.i("Matched learned shortcut '${cached.normalizedPhrase}' -> ${cached.action}", "ENGINE")
            PhaseResult.Success(IntentResult(cached.action, cached.params, confidence = 0.90f, rawInput = perceived))
        } else {
            PhaseResult.Success(routed)
        }
    }

    private suspend fun scoreConfidence(intent: IntentResult): PhaseResult<Float> {
        val trust = memory.getTrustScore(intent.action)
        return PhaseResult.Success((intent.confidence * 0.7f + trust * 0.3f).coerceIn(0f, 1f))
    }

    private fun assessRisk(intent: IntentResult): PhaseResult<Float> =
        PhaseResult.Success(if (intent.action in HIGH_RISK) 0.9f else 0.1f)

    private fun decide(intent: IntentResult, confidence: Float, risk: Float): PhaseResult<DecisionState> =
        PhaseResult.Success(when {
            intent.action in setOf("SET_ALARM", "SET_TIMER") && intent.params.containsKey("needs_clarification") ->
                DecisionState.AwaitingClarification(listOf(intent.params["needs_clarification"] ?: "time"))
            confidence < 0.25f -> DecisionState.AwaitingClarification(listOf("Low confidence"))
            risk > 0.8f        -> DecisionState.AwaitingConfirmation(intent)
            else               -> DecisionState.Execute
        })

    private suspend fun continueClockClarification(reply: String) {
        val pending = pendingClockIntent ?: return
        if (reply.trim().lowercase() in setOf("cancel", "stop", "never mind", "nevermind")) {
            pendingClockIntent = null
            tts.speak("Cancelled.")
            emit(PipelineEvent.EngineInterrupted("Clock action cancelled"))
            return
        }
        val clarification = pending.params["needs_clarification"] ?: "time"
        val parsed = when (pending.action) {
            "SET_ALARM" -> when (clarification) {
                "AM or PM" -> {
                    val period = reply.trim().lowercase().takeIf { it == "am" || it == "pm" }
                    val hour = pending.params["hour"]?.toIntOrNull()
                    val minute = pending.params["minutes"]?.toIntOrNull() ?: 0
                    if (period == null || hour == null) null
                    else intentRouter.alarmTimeParams("$hour:%02d $period".format(Locale.US, minute))
                }
                else -> intentRouter.alarmTimeParams(reply)
            }
            "SET_TIMER" -> if (clarification == "unit") {
                val amount = pending.params["duration_amount"]
                if (amount == null) intentRouter.timerDurationParams(reply)
                else intentRouter.timerDurationParams("$amount $reply")
            } else intentRouter.timerDurationParams(reply)
            else -> null
        }
        if (parsed == null || parsed.containsKey("needs_clarification")) {
            val updated = if (parsed != null) pending.copy(params = pending.params + parsed) else pending
            pendingClockIntent = updated
            val prompt = when {
                updated.action == "SET_ALARM" && updated.params["needs_clarification"] == "AM or PM" -> "Is that AM or PM?"
                updated.action == "SET_TIMER" && updated.params["needs_clarification"] == "unit" -> "Is that seconds, minutes, or hours?"
                updated.action == "SET_TIMER" -> "How long should I set the timer for?"
                else -> "What time should I set the alarm for?"
            }
            tts.speak(prompt)
            emit(PipelineEvent.ClarificationRequired(listOf(prompt)))
            return
        }
        pendingClockIntent = null
        val resolved = pending.copy(params = (pending.params + parsed) - "needs_clarification" - "duration_amount")
        continuePipeline(resolved, null, reply)
    }

    private fun buildPlan(intent: IntentResult): PhaseResult<ExecutionPlan> =
        PhaseResult.Success(ExecutionPlan(listOf(
            ActionStep("step_0", intent.action, intent.action, intent.params)
        )))

    private suspend fun executePlan(plan: ExecutionPlan): PhaseResult<ExecutionTrace> {
        var cur = plan
        val results = mutableListOf<ExecutedStep>()
        while (!cur.isComplete) {
            val step = cur.currentAction ?: break
            emit(PipelineEvent.ExecutionStepStarted(step))
            val result = executor.execute(step)
            if (result is PhaseResult.Failure) return result
            val value = (result as PhaseResult.Success).value
            results += ExecutedStep(step, value)
            emit(PipelineEvent.ExecutionStepCompleted(step, value))
            cur = cur.advance()
        }
        return PhaseResult.Success(ExecutionTrace(cur, results))
    }

    private suspend fun verify(trace: ExecutionTrace): PhaseResult<VerificationOutcome> {
        if (!trace.plan.isComplete || trace.steps.size != trace.plan.steps.size) {
            return PhaseResult.Success(VerificationOutcome.PartialSuccess)
        }
        val outcomes = trace.steps.map { executed -> executor.verify(executed.step, executed.result) }
        return PhaseResult.Success(combineVerification(outcomes))
    }

    private fun combineVerification(outcomes: List<VerificationOutcome>): VerificationOutcome = when {
        outcomes.isEmpty() -> VerificationOutcome.Unverified
        outcomes.any { it == VerificationOutcome.NeedsRollback } -> VerificationOutcome.NeedsRollback
        outcomes.any { it == VerificationOutcome.Failure } -> VerificationOutcome.Failure
        outcomes.any { it == VerificationOutcome.PartialSuccess } -> VerificationOutcome.PartialSuccess
        outcomes.any { it == VerificationOutcome.Unverified } -> VerificationOutcome.Unverified
        else -> VerificationOutcome.Success
    }

    private suspend fun learn(intent: IntentResult, outcome: VerificationOutcome): PhaseResult<Float> {
        memory.recordOutcome(intent.action, outcome is VerificationOutcome.Success)
        if (outcome is VerificationOutcome.Success) {
            runCatching {
                petPreferencesRepository?.recordCareActivity(xpGain = 10, countAsCompletedTask = true)
            }
        }
        if (outcome is VerificationOutcome.Success &&
            intent.action !in HIGH_RISK &&
            intent.action !in setOf("CHAIN", "PILOT_GOAL")
        ) {
            val spoken = lastPerceivedInput?.takeIf { it.isNotBlank() }
            if (spoken != null) {
                learnedCommands?.learn(spoken, intent.action, intent.params)
            }
        }
        lastPerceivedInput = null
        val score = memory.getTrustScore(intent.action)
        emit(PipelineEvent.TrustScoreUpdated(intent.action, score))
        return PhaseResult.Success(score)
    }

    private fun emit(event: PipelineEvent) { scope.launch { _events.emit(event) } }

    private fun setOverlay(state: String, text: String? = null) {
        val mapped = islandStateFromPipeline(state)
        if (mapped == null) {
            VoxynLogger.w("Ignoring unknown island state: $state", "OVERLAY")
            return
        }
        val generation = pipelineGenerationContext.get() ?: pipelineGen
        if (islandSurfaceStore?.setVoiceState(mapped, text, generation) == false) return
        // Use singleton directly to avoid startService latency and race conditions
        val overlay = OverlayService.instance
        if (overlay == null) {
            // Service not running yet — start it (state will be queued internally)
            try {
                context.startService(
                    Intent(context, OverlayService::class.java)
                )
            } catch (_: Exception) {}
        }
    }

    // ─── Friendly messages ────────────────────────────────────────────

    private fun friendlyAction(action: String) = when (action) {
        "WIFI_ON"              -> "turn on WiFi"
        "WIFI_OFF"             -> "turn off WiFi"
        "BLUETOOTH_ON"         -> "enable Bluetooth"
        "FLASHLIGHT_ON"        -> "turn on flashlight"
        "SILENT_MODE"          -> "enable silent mode"
        "SEND_CURRENT_MESSAGE" -> "send message"
        "LIKE_CURRENT"         -> "like current"
        "SCROLL_DOWN"          -> "scroll down"
        "SCROLL_UP"            -> "scroll up"
        "GO_BACK"              -> "go back"
        "GO_HOME"              -> "go home"
        "READ_NOTIFICATIONS"   -> "read notifications"
        "REMEMBER_THIS"        -> "remember this screen"
        "CALL_CONTACT"         -> "make call"
        "SEND_MESSAGE"         -> "send a message"
        "SEND_WHATSAPP_MESSAGE" -> "send a WhatsApp message"
        "MESSAGE_GROUP"        -> "message a group"
        "CONTACT_LOOKUP"       -> "look up a contact"
        "TAKE_PHOTO"           -> "take a photo"
        "RECORD_VIDEO"         -> "record video"
        "OPEN_CAMERA"          -> "open camera"
        else                   -> action.replace("_", " ").lowercase()
    }

    private fun friendlySuccess(action: String, params: Map<String, String>, outcome: VerificationOutcome): String {
        when (outcome) {
            VerificationOutcome.Unverified -> {
                val recipient = params["recipient"] ?: params["contact"]
                return when (action) {
                    "WIFI_ON", "WIFI_OFF", "OPEN_WIFI_SETTINGS" -> "Opened Wi-Fi settings, Sir."
                    "BLUETOOTH_ON", "BLUETOOTH_OFF", "OPEN_BLUETOOTH_SETTINGS" -> "Opened Bluetooth settings, Sir."
                    "LOCATION_ON", "LOCATION_OFF" -> "Opened location settings, Sir."
                    "MOBILE_DATA_ON", "MOBILE_DATA_OFF" -> "Opened mobile data settings, Sir."
                    "HOTSPOT_ON", "HOTSPOT_OFF" -> "Opened hotspot settings, Sir."
                    "AIRPLANE_ON", "AIRPLANE_OFF" -> "Opened airplane mode settings, Sir."
                    "BATTERY_SAVER_ON" -> "Opened battery saver settings, Sir."
                    "OPEN_SETTINGS" -> "Opened settings, Sir."
                    "SET_ALARM" -> "Alarm request sent to your clock app, Sir."
                    "SET_TIMER" -> "Timer request sent to your clock app, Sir."
                    "DISMISS_ALARM", "SNOOZE_ALARM", "SHOW_ALARMS" -> "Handled alarm request in your clock app, Sir."
                    "DISMISS_TIMER", "SHOW_TIMERS" -> "Handled timer request in your clock app, Sir."
                    "OPEN_CAMERA", "TAKE_PHOTO" -> "Camera opened and ready, Sir."
                    "RECORD_VIDEO" -> "Camera opened for video recording, Sir."
                    "SEND_WHATSAPP_MESSAGE" -> "Opened WhatsApp chat for ${recipient ?: "your contact"}. Tap send when ready, Sir."
                    "SEND_MESSAGE" -> if (com.voxyn.BuildConfig.DIRECT_SMS_ALLOWED && params["confirmed"] == "true") {
                        "Sent SMS request for ${recipient ?: "your contact"}, Sir."
                    } else {
                        "Opened SMS draft for ${recipient ?: "your contact"}, Sir."
                    }
                    "CALL_CONTACT" -> "Dialing ${recipient ?: "your contact"}, Sir."
                    "NAVIGATE" -> "Opened Maps navigation to ${params["destination"] ?: "your destination"}, Sir."
                    "MAPS_DISTANCE" -> "Opened Maps distance for ${params["destination"] ?: "your destination"}, Sir."
                    "PLAN_MULTI_STOP" -> "Opened your multi-stop route in Maps, Sir."
                    "GOOGLE_SEARCH" -> "Opened Google search for ${params["query"] ?: "that"}, Sir."
                    "BOOK_MOVIE" -> "Opened movie booking, Sir."
                    else -> "I requested that action, but couldn't verify the result, Sir."
                }
            }
            VerificationOutcome.PartialSuccess -> return "That action may be partly complete, Sir."
            VerificationOutcome.Failure -> return "That action did not pass verification, Sir."
            VerificationOutcome.NeedsRollback -> return "That action needs to be undone. Please check the device, Sir."
            VerificationOutcome.Success -> Unit
        }
        val base = when (action) {
            "WIFI_ON"              -> "Opening WiFi settings"
            "WIFI_OFF"             -> "Opening WiFi settings"
            "FLASHLIGHT_ON"        -> "Flashlight on"
            "FLASHLIGHT_OFF"       -> "Light's out"
            "VOLUME_UP"            -> "Turned it up"
            "VOLUME_DOWN"          -> "Turned it down"
            "SET_VOLUME"            -> "Volume set"
            "SILENT_MODE"          -> "Going silent"
            "VIBRATE_MODE"         -> "Vibrate on"
            "NORMAL_MODE"          -> "Ringer on"
            "BLUETOOTH_ON"         -> "Opening Bluetooth settings"
            "BLUETOOTH_OFF"        -> "Opening Bluetooth settings"
            "BATTERY_SAVER_ON"     -> "Battery saver on"
            "OPEN_APP"             -> "Opening ${params["app_name"] ?: "app"}"
            "CLOSE_APP"            -> "Closed ${params["app_name"] ?: "app"}"
            "DISMISS_ALARM"        -> "Alarm turned off"
            "SNOOZE_ALARM"         -> "Alarm snoozed"
            "SHOW_ALARMS"          -> "Alarms opened"
            "DISMISS_TIMER"        -> "Timer stopped"
            "SHOW_TIMERS"          -> "Timers opened"
            "RECENTS"              -> "Recent apps opened"
            "QUICK_SETTINGS"       -> "Quick settings opened"
            "SPLIT_SCREEN"         -> "Split screen toggled"
            "CLICK_ELEMENT"        -> "Clicked ${params["target"] ?: "item"}"
            "VOLUME_MAX"           -> "Volume set to maximum"
            "VOLUME_MIN"           -> "Volume set to minimum"
            "MUTE"                 -> "Volume muted"
            "OPEN_SETTINGS"        -> "Settings opened"
            "OPEN_WIFI_SETTINGS"   -> "WiFi settings opened"
            "OPEN_BLUETOOTH_SETTINGS" -> "Bluetooth settings opened"
            "CALL_CONTACT"         -> "Calling ${params["contact"] ?: "contact"} now"
            "SET_ALARM"            -> "Alarm set"
            "SET_TIMER"            -> "Timer's running"
            "NAVIGATE"             -> "Navigation started"
            "GOOGLE_SEARCH"        -> "Searching Google for ${params["query"] ?: "that"}"
            "MAPS_DISTANCE"        -> "Checking distance in Maps"
            "PLAN_MULTI_STOP"      -> "Opened your multi-stop route in Maps"
            "BOOK_MOVIE"           -> "Opened movie booking"
            "SCREENSHOT"           -> "Got it"
            "PLAY_MUSIC"           -> "Playing"
            "PAUSE_MUSIC"          -> "Paused"
            "NEXT_TRACK"           -> "Next track"
            "PREV_TRACK"           -> "Previous track"
            "BRIGHTNESS_UP"        -> "Brighter"
            "BRIGHTNESS_DOWN"      -> "Dimmed"
            "LOCK_PHONE"           -> "Locking"
            "MODE_ACTIVATE"        -> "${params["mode_name"]?.replaceFirstChar { it.uppercase() } ?: "Mode"} mode activated"
            "SEND_MESSAGE"         -> "Opening message draft to ${params["recipient"] ?: "contact"}"
            "SEND_WHATSAPP_MESSAGE" -> "Opened WhatsApp to ${params["recipient"] ?: "contact"}"
            "MESSAGE_GROUP"        -> "Done"
            "CONTACT_LOOKUP"       -> "Here's the contact"
            "SEND_CURRENT_MESSAGE" -> "Message sent"
            "LIKE_CURRENT"         -> "Liked"
            "SCROLL_DOWN"          -> "Scrolled down"
            "SCROLL_UP"            -> "Scrolled up"
            "GO_BACK"              -> "Going back"
            "GO_HOME"              -> "Going home"
            "READ_NOTIFICATIONS"   -> "Opening notifications"
            "REMEMBER_THIS"        -> "Saved to memory"
            "TAKE_PHOTO"           -> "Opening Camera to take photo"
            "RECORD_VIDEO"         -> "Opening Camera to record video"
            "OPEN_CAMERA"          -> "Opening Camera"
            else                   -> "Done"
        }
        return "$base, Sir."
    }

    private fun confirmActionPhrase(intent: IntentResult): String {
        val recipient = intent.params["recipient"] ?: intent.params["contact"]
        val bodySnippet = intent.params["message"]?.trim()?.take(80)
        return when (intent.action) {
            "CALL_CONTACT" -> "call ${recipient ?: "that contact"}"
            "SEND_MESSAGE" -> if (!bodySnippet.isNullOrBlank()) {
                "send an SMS to ${recipient ?: "them"} saying $bodySnippet"
            } else {
                "message ${recipient ?: "them"}"
            }
            "SEND_WHATSAPP_MESSAGE" -> if (!bodySnippet.isNullOrBlank()) {
                "open WhatsApp to ${recipient ?: "them"} with $bodySnippet"
            } else {
                "message ${recipient ?: "them"} on WhatsApp"
            }
            else -> friendlyAction(intent.action)
        }
    }

    private fun confirmApprovalDetail(intent: IntentResult): String {
        val recipient = intent.params["recipient"] ?: intent.params["contact"]
        val phone = intent.params["phone"]
        val message = intent.params["message"]?.trim()?.take(140)
        return when (intent.action) {
            "CALL_CONTACT" -> listOfNotNull(
                recipient?.let { "To: $it" },
                phone?.let { "Number: $it" }
            ).joinToString(" • ").ifBlank { "Confirm phone call" }
            "SEND_MESSAGE", "SEND_WHATSAPP_MESSAGE" -> buildString {
                val ch = if (intent.action == "SEND_WHATSAPP_MESSAGE") "WhatsApp" else "SMS"
                append("$ch to ${recipient ?: "contact"}")
                if (!phone.isNullOrBlank()) append(" ($phone)")
                if (!message.isNullOrBlank()) append("\n\"$message\"")
            }
            else -> "Confirm ${friendlyAction(intent.action)}"
        }
    }

    private fun isYesVariant(input: String): Boolean =
        input.trim().trimEnd('.', '!', '?').lowercase() in YES_VARIANTS

    private fun isNoVariant(input: String): Boolean =
        input.trim().trimEnd('.', '!', '?').lowercase() in NO_VARIANTS

    private fun acknowledge() {
        tts.speak(ACKNOWLEDGEMENTS.random())
    }

    private fun unknownResponse(): String {
        val phrase = UNKNOWN_RESPONSES.random()
        tts.speak(phrase)
        return phrase
    }

    companion object {
        private val HIGH_RISK = setOf(
            "SEND_MESSAGE", "SEND_WHATSAPP_MESSAGE", "CALL_CONTACT",
            "DELETE_FILE", "FACTORY_RESET"
        )
        private val CONTACT_INTENTS = setOf("CALL_CONTACT", "SEND_MESSAGE", "SEND_WHATSAPP_MESSAGE")
        private val RESULT_SPEECH_ACTIONS = setOf(
            "BATTERY_STATUS", "CONTACT_LOOKUP", "MAPS_DISTANCE", "PLAN_MULTI_STOP",
            "PILOT_GOAL", "READ_SCREEN", "ANALYZE_SCREEN"
        )
        private val APP_SWITCHING_ACTIONS = setOf(
            "OPEN_APP", "NAVIGATE", "GOOGLE_SEARCH", "MAPS_DISTANCE",
            "PLAN_MULTI_STOP", "BOOK_MOVIE", "CALL_CONTACT",
            "SEND_MESSAGE", "SEND_WHATSAPP_MESSAGE"
        )
        private val SEND_INTENTS = setOf("SEND_MESSAGE", "SEND_WHATSAPP_MESSAGE")
        private val YES_VARIANTS = setOf(
            "yes", "yeah", "yep", "yup", "sure", "okay", "ok", "okie",
            "go ahead", "do it", "go ahead and do it"
        )
        private val NO_VARIANTS = setOf(
            "no", "nope", "nah", "cancel", "stop",
            "never mind", "nevermind", "don't", "dont",
            "don't do it", "dont do it"
        )
        private val ACKNOWLEDGEMENTS = listOf(
            "On it, Sir.", "Give me a sec, Sir.", "Right away, Sir.", "Let me handle that, Sir.", "Sure thing, Sir."
        )
        private val UNKNOWN_RESPONSES = listOf(
            "Didn't catch that, Sir. Try again?",
            "Not sure what you mean, Sir. Say it differently?",
            "I missed that, Sir. What do you need?"
        )
    }
}
