package com.voxyn.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.pm.ServiceInfo
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.voxyn.MainActivity
import com.voxyn.core.VoxynConstants
import com.voxyn.engine.VoxynEngine
import com.voxyn.overlay.OverlayService
import com.voxyn.overlay.IslandSurfaceStore
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * VoiceInputService — two-stage continuous voice input loop:
 * - STANDBY: lightweight Vosk wake spotting waiting for "Hey VOXYN"
 * - ACTIVE: Parakeet-TDT offline transducer with multi-segment utterance aggregation
 *
 * The service owns the single hardware AudioEffect lifecycle (AEC/NS/AGC) via
 * [SpeechRecognizerEngine.Listener.onAudioSessionReady] and coordinates TTS/echo tails.
 */
class VoiceInputService : Service() {

    companion object {
        const val ACTION_START_LISTENING = "com.voxyn.voice.START_LISTENING"
        const val ACTION_STOP_LISTENING  = "com.voxyn.voice.STOP_LISTENING"
        const val ACTION_BOOT_RECOVERY = "com.voxyn.voice.BOOT_RECOVERY"
        const val EXTRA_SESSION_ID       = "com.voxyn.voice.SESSION_ID"
        const val EXTRA_ACTIVATE_MODE    = "com.voxyn.voice.ACTIVATE_MODE"
        const val CHANNEL_ID             = "voxyn_voice"
        const val NOTIFICATION_ID        = 3002
        private const val RECOGNIZER_STOP_TIMEOUT_MS = 1_500L
        private const val ECHO_TAIL_SETTLE_MS = 450L
    }

    private val scope       = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val engine: VoxynEngine by inject()
    private val session: ConversationSession by inject()
    private val tts: TextToSpeechManager by inject()
    private val engineProvider: SpeechRecognizerEngineProvider by inject()
    private val parakeetModelManager: ParakeetModelManager by inject()
    private val coordinator: VoiceSessionCoordinator by inject()
    private val diagnostics: VoiceDiagnosticsManager by inject()
    private val speakerProfileRepository: com.voxyn.security.SpeakerProfileRepository by inject()
    private val islandSurfaceStore: IslandSurfaceStore by inject()

    private var activeEngine      : SpeechRecognizerEngine? = null
    private var audioManager      : AudioManager? = null
    private var consecutiveFailures = 0
    private var currentSessionId  : String = ""
    private val captureCallbackEpoch = RecognizerCallbackEpoch()
    @Volatile private var activeCaptureId: String? = null
    private var wakeLock          : android.os.PowerManager.WakeLock? = null

    // ─── Phase 1: Audio hygiene effects (single owner via onAudioSessionReady) ──
    private var echoCanceler : AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var gainControl  : AutomaticGainControl? = null

    // ─── Phase 1: Call interruption ───────────────────────────────────────────
    private var callWatcher  : CallWatcher? = null
    @Volatile private var micPausedForCall = false

    @Volatile private var isListening = false
    @Volatile private var stopping    = false
    @Volatile private var terminalUnavailable = false
    @Volatile private var listeningMode: ListeningMode = ListeningMode.STANDBY

    private fun modeStatusLabel(): String =
        if (listeningMode == ListeningMode.ACTIVE) "Listening" else "Say Hey VOXYN"

    private fun modeNotificationText(): String =
        if (listeningMode == ListeningMode.ACTIVE) "VOXYN — Active (say 'turn off' to sleep)"
        else "VOXYN — Standby (say 'Hey VOXYN')"

    override fun onCreate() {
        super.onCreate()
        createChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification("VOXYN — Always On"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification("VOXYN — Always On"))
        }
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val powerManager = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        wakeLock = powerManager?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "voxyn:always_listening_wakelock")?.apply {
            setReferenceCounted(false)
            acquire(24 * 60 * 60 * 1000L) // 24-hour safe wake lock for 24x7 listening
        }

        // Phase 1: Register call watcher — pauses mic on incoming/active calls.
        callWatcher = CallWatcher(this) { shouldPause ->
            micPausedForCall = shouldPause
            if (shouldPause) {
                VoxynLogger.i("Call detected — pausing microphone", "VOICE")
                OverlayService.instance?.setState("RECOVERING", "Microphone paused for call")
                stopListeningInternal()
            } else {
                VoxynLogger.i("Call ended — resuming microphone", "VOICE")
                if (!stopping) mainHandler.postDelayed({ beginListening() }, VoxynConstants.MIC_SETTLE_MS)
            }
        }
        callWatcher?.register()

        VoxynLogger.i("VoiceInputService created (24x7 Always-Listening Mode)", "VOICE")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_LISTENING -> {
                stopping = true
                if (!VoiceBootState.explicitStop(this)) VoxynLogger.w("Could not persist listening disabled state", "VOICE")
                stopListeningInternal()
                OverlayService.instance?.setState("STOPPED")
                stopSelf()
            }
            ACTION_BOOT_RECOVERY -> {
                if (terminalUnavailable || !VoiceBootState.canRecover(this)) {
                    VoxynLogger.w("Boot recovery denied by persisted voice state", "BOOT")
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    VoxynLogger.w("Boot recovery rejected on Android 14+; user action is required", "BOOT")
                    stopSelf()
                    return START_NOT_STICKY
                }
                stopping = false
                currentSessionId = coordinator.onWakeDetected()
                mainHandler.postDelayed({ if (!terminalUnavailable && VoiceBootState.canRecover(this)) beginListening() }, VoxynConstants.START_DELAY_MS)
            }
            ACTION_START_LISTENING -> {
                if (!VoiceBootState.explicitStart(this)) {
                    VoxynLogger.e("Could not persist explicit listening start", tag = "VOICE")
                    stopSelf()
                    return START_NOT_STICKY
                }
                val activateNow = intent.getBooleanExtra(EXTRA_ACTIVATE_MODE, false)
                if (activateNow) {
                    listeningMode = ListeningMode.ACTIVE
                }
                terminalUnavailable = false
                stopping = false

                // Keep running in-place only if the current recognizer matches the requested mode.
                val needsEngineUpgrade = activateNow && activeEngine is VoskCommandRecognizer && engineProvider.isParakeetPreferred()
                if (isListening && activeEngine?.isRunning == true && !needsEngineUpgrade) {
                    updateNotification(modeNotificationText())
                    val islandState = if (listeningMode == ListeningMode.ACTIVE) com.voxyn.overlay.IslandState.LISTENING else com.voxyn.overlay.IslandState.IDLE
                    val overlayLabel = if (listeningMode == ListeningMode.ACTIVE) "LISTENING" else "IDLE"
                    islandSurfaceStore.setVoiceState(islandState, modeStatusLabel())
                    OverlayService.instance?.setState(overlayLabel, modeStatusLabel())
                    return START_STICKY
                }

                val previous = activeEngine
                stopListeningInternal()
                val sid = intent.getStringExtra(EXTRA_SESSION_ID)
                currentSessionId = if (!sid.isNullOrBlank()) sid else coordinator.onWakeDetected()
                VoxynLogger.i("ACTION_START_LISTENING received (session: $currentSessionId, active=$activateNow)", "VOICE")
                scope.launch {
                    previous?.let { awaitRecognizerRelease(it, RECOGNIZER_STOP_TIMEOUT_MS) }
                    awaitTtsAndEchoTail()
                    mainHandler.post {
                        if (!stopping && !micPausedForCall) beginListening()
                    }
                }
            }
            null -> {
                if (terminalUnavailable || !VoiceBootState.canRecover(this)) {
                    VoxynLogger.w("Sticky service restart denied by persisted voice state", "VOICE")
                    stopSelf()
                    return START_NOT_STICKY
                }
                stopping = false
                currentSessionId = coordinator.onWakeDetected()
                mainHandler.postDelayed({ if (!terminalUnavailable && VoiceBootState.canRecover(this)) beginListening() }, VoxynConstants.START_DELAY_MS)
            }
            else -> {
                VoxynLogger.w("Ignoring unknown VoiceInputService action: ${intent.action}", "VOICE")
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping = true
        stopListeningInternal()
        callWatcher?.unregister()
        callWatcher = null
        releaseAudioEffects()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null
        scope.cancel()
        VoxynLogger.i("VoiceInputService destroyed", "VOICE")
        super.onDestroy()
    }

    // ─── Listening ────────────────────────────────────────────────────

    private fun beginListening() {
        if (stopping || terminalUnavailable || isListening || micPausedForCall || !VoiceBootState.canRecover(this)) return
        if (tts.isSpeaking() || tts.msSinceSpeechEnded() < ECHO_TAIL_SETTLE_MS) {
            scope.launch {
                awaitTtsAndEchoTail()
                mainHandler.post {
                    if (!stopping && !micPausedForCall && !isListening) beginListening()
                }
            }
            return
        }
        isListening = true
        updateNotification(modeNotificationText())

        if (currentSessionId.isBlank() || coordinator.getState() == SessionState.IDLE) {
            currentSessionId = coordinator.onWakeDetected()
        }
        val sessionId = currentSessionId
        val captureGeneration = captureCallbackEpoch.advance()
        val captureId = "$sessionId:$captureGeneration"
        activeCaptureId = captureId
        islandSurfaceStore.beginCapture(captureId)
        val mayShowPartial = speakerProfileRepository.getAllProfiles().isEmpty()

        // First-time setup: if Parakeet isn't downloaded yet, fetch it in the
        // background (progressed in the notification) while Vosk handles commands.
        if (!parakeetModelManager.isModelPresent() && !parakeetModelManager.downloadState.value.downloading) {
            maybeDownloadAsrModel()
        }

        val modeAtStart = listeningMode
        val recognizerEngine = engineProvider.engineForMode(modeAtStart)
        val listener = createEngineListener(
            sessionId = sessionId,
            captureId = captureId,
            generation = captureGeneration,
            mayShowPartial = mayShowPartial,
            engineName = recognizerEngine::class.simpleName ?: "Unknown",
            modeAtStart = modeAtStart
        )
        activeEngine = recognizerEngine
        if (!recognizerEngine.start(listener)) {
            engineProvider.reportEngineFailure(recognizerEngine, "Engine start returned false")
            val fallbackGeneration = captureCallbackEpoch.advance()
            scope.launch {
                val releaseOutcome = awaitRecognizerRelease(recognizerEngine, RECOGNIZER_STOP_TIMEOUT_MS)
                mainHandler.post {
                    if (stopping || !captureCallbackEpoch.isCurrent(fallbackGeneration)) return@post
                    if (!releaseOutcome.released) {
                        failTerminalCapture(
                            captureId,
                            "Primary recognizer failed to release microphone within ${RECOGNIZER_STOP_TIMEOUT_MS}ms: ${releaseOutcome.reason}"
                        )
                        return@post
                    }
                    val fallbackEngine = engineProvider.getFallbackEngine()
                    val fallbackListener = createEngineListener(
                        sessionId = sessionId,
                        captureId = captureId,
                        generation = fallbackGeneration,
                        mayShowPartial = mayShowPartial,
                        engineName = fallbackEngine::class.simpleName ?: "Fallback",
                        modeAtStart = listeningMode
                    )
                    activeEngine = fallbackEngine
                    if (!fallbackEngine.start(fallbackListener)) {
                        failTerminalCapture(captureId, "Fallback recognizer startup failed", fallbackUsed = true)
                        return@post
                    }
                    coordinator.onListeningStarted(sessionId, fallbackEngine::class.simpleName ?: "Fallback")
                    val islandState = if (listeningMode == ListeningMode.ACTIVE) com.voxyn.overlay.IslandState.LISTENING else com.voxyn.overlay.IslandState.IDLE
                    val overlayLabel = if (listeningMode == ListeningMode.ACTIVE) "LISTENING" else "IDLE"
                    islandSurfaceStore.setVoiceState(islandState, modeStatusLabel())
                    OverlayService.instance?.setState(overlayLabel, modeStatusLabel())
                    diagnostics.recordFallback("Primary recognizer start returned false")
                    VoxynLogger.i("Command listening started via fallback (${fallbackEngine::class.simpleName})", "VOICE")
                }
            }
            return
        }
        val islandState = if (listeningMode == ListeningMode.ACTIVE) com.voxyn.overlay.IslandState.LISTENING else com.voxyn.overlay.IslandState.IDLE
        val overlayLabel = if (listeningMode == ListeningMode.ACTIVE) "LISTENING" else "IDLE"
        islandSurfaceStore.setVoiceState(islandState, modeStatusLabel())
        OverlayService.instance?.setState(overlayLabel, modeStatusLabel())
        coordinator.onListeningStarted(currentSessionId, recognizerEngine::class.simpleName ?: "Engine")

        VoxynLogger.i("Listening active mode=$listeningMode (${recognizerEngine::class.simpleName})", "VOICE")
    }

    private fun computeRms(samples: ShortArray?): Float {
        if (samples == null || samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) {
            val v = s.toDouble()
            sum += v * v
        }
        return kotlin.math.sqrt(sum / samples.size).toFloat()
    }

    private fun computeRmsDbAndClip(samples: ShortArray?): Pair<Float, Boolean> {
        if (samples == null || samples.isEmpty()) return -90f to false
        var sumSq = 0.0
        var clippedCount = 0
        for (s in samples) {
            val norm = s.toDouble() / 32768.0
            sumSq += norm * norm
            if (kotlin.math.abs(s.toInt()) >= 32700) clippedCount++
        }
        val rms = kotlin.math.sqrt(sumSq / samples.size)
        val db = if (rms > 1e-6) (20.0 * kotlin.math.log10(rms)).toFloat() else -90f
        val clipped = clippedCount.toFloat() / samples.size > 0.05f
        return db to clipped
    }

    private fun createEngineListener(
        sessionId: String,
        captureId: String,
        generation: Long,
        mayShowPartial: Boolean,
        engineName: String,
        modeAtStart: ListeningMode
    ): SpeechRecognizerEngine.Listener = object : SpeechRecognizerEngine.Listener {
        private var lastPartial = ""
        private var lastPartialAt = 0L
        @Volatile private var captureStats = RecognitionCaptureStats(
            audioRoute = AudioRouteResolver.resolveCaptureRoute(null, this@VoiceInputService)
        )
        @Volatile private var lastAudioLevelDb = -90f

        private fun isCurrentCapture(): Boolean = !stopping && captureCallbackEpoch.isCurrent(generation)

        override fun onAudioSessionReady(audioSessionId: Int) {
            if (!isCurrentCapture() || audioSessionId <= 0) return
            mainHandler.post {
                if (isCurrentCapture()) attachAudioEffects(audioSessionId)
            }
        }

        override fun onCaptureStats(stats: RecognitionCaptureStats) {
            if (!isCurrentCapture()) return
            captureStats = stats
            diagnostics.recordAudioRoute(stats.audioRoute)
        }

        override fun onSpeechDetected() {
            if (isCurrentCapture() && listeningMode == ListeningMode.ACTIVE) {
                islandSurfaceStore.setVoiceState(com.voxyn.overlay.IslandState.LISTENING, modeStatusLabel())
            }
        }

        override fun onPartial(text: String) {
            if (!mayShowPartial || listeningMode != ListeningMode.ACTIVE || !isCurrentCapture()) return
            val normalized = text.trim().take(120)
            val now = android.os.SystemClock.uptimeMillis()
            if (normalized.isEmpty() || normalized == lastPartial || now - lastPartialAt < 120L) return
            lastPartial = normalized
            lastPartialAt = now
            islandSurfaceStore.setPartialTranscript(captureId, normalized)
        }

        override fun onAudioLevel(rmsDb: Float) {
            lastAudioLevelDb = rmsDb
            if (isCurrentCapture()) OverlayService.instance?.setMicrophoneLevel(rmsDb)
        }

        override fun onResult(text: String, audioDurationMs: Long, inferenceMs: Long, audioSamples: ShortArray?) {
            mainHandler.post {
                if (!isCurrentCapture()) return@post
                activeEngine?.let { engineProvider.reportEngineSuccess(it) }
                val stats = captureStats
                val resolvedRoute = stats.audioRoute.ifBlank { AudioRouteResolver.resolveCaptureRoute(null, this@VoiceInputService) }
                val effectiveCapturedMs = maxOf(audioDurationMs, stats.capturedAudioDurationMs)
                val (sampleRmsDb, sampleClipped) = computeRmsDbAndClip(audioSamples)

                if (SelfEchoGuard.isSelfEcho(text, tts.lastSpokenText, tts.msSinceSpeechEnded(), tts.isSpeaking())) {
                    VoxynLogger.i("Dropped self-echo transcript: \"$text\"", "VOICE")
                    diagnostics.recordUtterance(
                        UtteranceDiagnosticRecord(
                            id = diagnostics.nextUtteranceId(),
                            sessionId = sessionId,
                            timestampMs = System.currentTimeMillis(),
                            engineName = engineName,
                            listeningMode = modeAtStart.name,
                            wakeResult = "SELF_ECHO",
                            transcript = text,
                            speakerOutcome = "SKIPPED",
                            speakerScore = null,
                            speakerThreshold = null,
                            audioRoute = resolvedRoute,
                            capturedAudioDurationMs = effectiveCapturedMs,
                            vadAudioDurationMs = stats.vadAudioDurationMs,
                            rmsEnergyDb = sampleRmsDb,
                            isClipping = sampleClipped,
                            asrLatencyMs = inferenceMs,
                            rejectionReason = "Dropped self-echo overlapping TTS playback",
                            accepted = false
                        )
                    )
                    islandSurfaceStore.clearCapture(captureId, message = modeStatusLabel())
                    activeCaptureId = null
                    releaseAndRearm(delayMs = VoxynConstants.MIC_SETTLE_MS)
                    return@post
                }

                islandSurfaceStore.setVoiceState(com.voxyn.overlay.IslandState.VERIFYING, "Verifying speaker")
                val am = audioManager ?: (getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)
                val isMediaPlaying = am?.isMusicActive == true
                diagnostics.recordTranscript(final = text, latencyMs = inferenceMs)
                val gateOutcome = coordinator.onSpeechResult(
                    sessionId = sessionId,
                    transcript = text,
                    audioDurationMs = effectiveCapturedMs,
                    audioSamples = audioSamples,
                    isMediaActive = isMediaPlaying,
                    vadAudioDurationMs = stats.vadAudioDurationMs,
                    audioRoute = resolvedRoute
                )
                val profiles = speakerProfileRepository.getAllProfiles()
                val mediaGuardBlocked = (gateOutcome is com.voxyn.security.GateResult.Authorized) &&
                    profiles.isEmpty() && isMediaPlaying && listeningMode == ListeningMode.ACTIVE && run {
                    val decisionPreview = WakeModePolicy.evaluate(ListeningMode.STANDBY, text)
                    !(decisionPreview !is WakeDecision.IgnoreInStandby ||
                        (audioDurationMs >= 450L && computeRms(audioSamples) >= 320f))
                }
                val nonOwnerBlocked = (gateOutcome is com.voxyn.security.GateResult.Authorized) &&
                    profiles.isNotEmpty() && !gateOutcome.isOwner

                val isAuthorized = when (gateOutcome) {
                    is com.voxyn.security.GateResult.Authorized -> {
                        if (profiles.isNotEmpty()) {
                            gateOutcome.isOwner
                        } else {
                            !mediaGuardBlocked
                        }
                    }
                    else -> false
                }

                val decision = WakeModePolicy.evaluate(modeAtStart, text)
                val wakeResultLabel = when (decision) {
                    WakeDecision.IgnoreInStandby -> "IGNORE_IN_STANDBY"
                    WakeDecision.WakeOnly -> "WAKE_ONLY"
                    is WakeDecision.WakeAndExecute -> "WAKE_AND_EXECUTE"
                    is WakeDecision.ExecuteActive -> "EXECUTE_ACTIVE"
                    WakeDecision.EnterStandby -> "ENTER_STANDBY"
                }

                val gateScore = when (gateOutcome) {
                    is com.voxyn.security.GateResult.Authorized -> gateOutcome.score
                    is com.voxyn.security.GateResult.Denied -> gateOutcome.score
                }
                val gateThreshold = when (gateOutcome) {
                    is com.voxyn.security.GateResult.Authorized -> gateOutcome.threshold
                    is com.voxyn.security.GateResult.Denied -> gateOutcome.threshold
                }
                val speakerLabel = when (gateOutcome) {
                    is com.voxyn.security.GateResult.Authorized ->
                        if (profiles.isEmpty()) "GUEST_MODE (${gateOutcome.speakerName})"
                        else "VERIFIED (${gateOutcome.speakerName}, owner=${gateOutcome.isOwner})"
                    is com.voxyn.security.GateResult.Denied -> "DENIED (${gateOutcome.reason})"
                }

                if (!isAuthorized) {
                    val gateReason = when {
                        gateOutcome is com.voxyn.security.GateResult.Denied ->
                            "${gateOutcome.reason}: ${gateOutcome.userFeedback}"
                        nonOwnerBlocked && gateOutcome is com.voxyn.security.GateResult.Authorized ->
                            "Non-owner enrolled speaker blocked (${gateOutcome.speakerName})"
                        mediaGuardBlocked ->
                            "Blocked by active-media guard (short/low-energy utterance while media playing)"
                        else -> "Speaker verification failed"
                    }
                    diagnostics.recordUtterance(
                        UtteranceDiagnosticRecord(
                            id = diagnostics.nextUtteranceId(),
                            sessionId = sessionId,
                            timestampMs = System.currentTimeMillis(),
                            engineName = engineName,
                            listeningMode = modeAtStart.name,
                            wakeResult = "BLOCKED ($wakeResultLabel)",
                            transcript = text,
                            speakerOutcome = speakerLabel,
                            speakerScore = gateScore,
                            speakerThreshold = gateThreshold,
                            audioRoute = resolvedRoute,
                            capturedAudioDurationMs = effectiveCapturedMs,
                            vadAudioDurationMs = stats.vadAudioDurationMs,
                            rmsEnergyDb = sampleRmsDb,
                            isClipping = sampleClipped,
                            asrLatencyMs = inferenceMs,
                            rejectionReason = gateReason,
                            accepted = false
                        )
                    )
                    VoxynLogger.w("Voice command rejected or unverified speaker ($gateReason)", "VOICE")
                    islandSurfaceStore.clearCapture(captureId, message = "Voice not verified")
                    activeCaptureId = null
                    releaseAndRearm(delayMs = VoxynConstants.MIC_SETTLE_MS)
                    return@post
                }

                val isAccepted = decision !is WakeDecision.IgnoreInStandby
                val rejectNote = if (decision is WakeDecision.IgnoreInStandby) {
                    "Standby mode: wake phrase 'Hey VOXYN' not matched"
                } else {
                    ""
                }
                diagnostics.recordUtterance(
                    UtteranceDiagnosticRecord(
                        id = diagnostics.nextUtteranceId(),
                        sessionId = sessionId,
                        timestampMs = System.currentTimeMillis(),
                        engineName = engineName,
                        listeningMode = modeAtStart.name,
                        wakeResult = wakeResultLabel,
                        transcript = text,
                        speakerOutcome = speakerLabel,
                        speakerScore = gateScore,
                        speakerThreshold = gateThreshold,
                        audioRoute = resolvedRoute,
                        capturedAudioDurationMs = effectiveCapturedMs,
                        vadAudioDurationMs = stats.vadAudioDurationMs,
                        rmsEnergyDb = sampleRmsDb,
                        isClipping = sampleClipped,
                        asrLatencyMs = inferenceMs,
                        rejectionReason = rejectNote,
                        accepted = isAccepted
                    )
                )

                when (decision) {
                    WakeDecision.IgnoreInStandby -> {
                        VoxynLogger.i("Standby ignored utterance (waiting for 'Hey VOXYN'): \"$text\"", "VOICE")
                        islandSurfaceStore.clearCapture(captureId, message = modeStatusLabel())
                        activeCaptureId = null
                        releaseAndRearm(delayMs = VoxynConstants.MIC_SETTLE_MS)
                    }
                    WakeDecision.WakeOnly -> {
                        listeningMode = ListeningMode.ACTIVE
                        VoxynLogger.i("Wake phrase detected — entering ACTIVE mode", "VOICE")
                        islandSurfaceStore.setFinalTranscript(captureId, "Listening")
                        activeCaptureId = null
                        releaseAndSpeakThenRearm("Listening, Sir.")
                    }
                    is WakeDecision.WakeAndExecute -> {
                        listeningMode = ListeningMode.ACTIVE
                        VoxynLogger.i("Wake phrase + command detected — entering ACTIVE mode: \"${decision.command}\"", "VOICE")
                        islandSurfaceStore.setFinalTranscript(captureId, decision.command)
                        activeCaptureId = null
                        handleResult(decision.command)
                    }
                    is WakeDecision.ExecuteActive -> {
                        islandSurfaceStore.setFinalTranscript(captureId, decision.command)
                        activeCaptureId = null
                        handleResult(decision.command)
                    }
                    WakeDecision.EnterStandby -> {
                        listeningMode = ListeningMode.STANDBY
                        VoxynLogger.i("Sleep/turn-off phrase detected — returning to STANDBY mode", "VOICE")
                        islandSurfaceStore.setFinalTranscript(captureId, "Standby")
                        activeCaptureId = null
                        releaseAndSpeakThenRearm("Going to standby. Say Hey VOXYN to wake me.")
                    }
                }
            }
        }

        override fun onNoSpeech() {
            mainHandler.post {
                if (!isCurrentCapture()) return@post
                activeEngine?.let { engineProvider.reportEngineSuccess(it) }
                val stats = captureStats
                diagnostics.recordUtterance(
                    UtteranceDiagnosticRecord(
                        id = diagnostics.nextUtteranceId(),
                        sessionId = sessionId,
                        timestampMs = System.currentTimeMillis(),
                        engineName = engineName,
                        listeningMode = modeAtStart.name,
                        wakeResult = "NO_SPEECH",
                        transcript = "",
                        speakerOutcome = "NOT_EVALUATED",
                        speakerScore = null,
                        speakerThreshold = null,
                        audioRoute = stats.audioRoute.ifBlank { AudioRouteResolver.resolveCaptureRoute(null, this@VoiceInputService) },
                        capturedAudioDurationMs = stats.capturedAudioDurationMs,
                        vadAudioDurationMs = stats.vadAudioDurationMs,
                        rmsEnergyDb = lastAudioLevelDb,
                        isClipping = false,
                        asrLatencyMs = 0L,
                        rejectionReason = "Silence timeout / no speech recognized",
                        accepted = false
                    )
                )
                islandSurfaceStore.clearCapture(captureId, message = "No speech recognized")
                activeCaptureId = null
                handleSilence("no-speech")
            }
        }

        override fun onError(message: String) {
            if (!isCurrentCapture()) return
            VoxynLogger.w("Command STT error: $message", "VOICE")
            mainHandler.post {
                if (!isCurrentCapture()) return@post
                val stats = captureStats
                diagnostics.recordUtterance(
                    UtteranceDiagnosticRecord(
                        id = diagnostics.nextUtteranceId(),
                        sessionId = sessionId,
                        timestampMs = System.currentTimeMillis(),
                        engineName = engineName,
                        listeningMode = modeAtStart.name,
                        wakeResult = "ERROR",
                        transcript = "",
                        speakerOutcome = "NOT_EVALUATED",
                        speakerScore = null,
                        speakerThreshold = null,
                        audioRoute = stats.audioRoute.ifBlank { AudioRouteResolver.resolveCaptureRoute(null, this@VoiceInputService) },
                        capturedAudioDurationMs = stats.capturedAudioDurationMs,
                        vadAudioDurationMs = stats.vadAudioDurationMs,
                        rmsEnergyDb = lastAudioLevelDb,
                        isClipping = false,
                        asrLatencyMs = 0L,
                        rejectionReason = "Recognizer error: $message",
                        accepted = false
                    )
                )
                val current = activeEngine
                if (current is SherpaParakeetRecognizer) {
                    engineProvider.reportEngineFailure(current, message)
                    val fallbackGeneration = captureCallbackEpoch.advance() // invalidate callbacks from Parakeet before stop begins
                    islandSurfaceStore.clearCapture(captureId, message = "Switching voice engine")
                    scope.launch {
                        val releaseOutcome = awaitRecognizerRelease(current, RECOGNIZER_STOP_TIMEOUT_MS)
                        mainHandler.post fallbackResult@{
                            if (stopping || !captureCallbackEpoch.isCurrent(fallbackGeneration)) return@fallbackResult
                            if (!releaseOutcome.released) {
                                val reason = "Parakeet failed to release microphone within ${RECOGNIZER_STOP_TIMEOUT_MS}ms: ${releaseOutcome.reason}"
                                VoxynLogger.e(reason, tag = "VOICE")
                                failTerminalCapture(captureId, reason)
                                return@fallbackResult
                            }
                            releaseAudioEffects()
                            val fallback = engineProvider.getFallbackEngine()
                            val fallbackListener = createEngineListener(
                                sessionId = sessionId,
                                captureId = captureId,
                                generation = fallbackGeneration,
                                mayShowPartial = false,
                                engineName = fallback::class.simpleName ?: "VoskFallback",
                                modeAtStart = listeningMode
                            )
                            activeEngine = fallback
                            VoxynLogger.i("Attempting in-session fallback to VoskCommandRecognizer after error: $message", "VOICE")
                            if (fallback.start(fallbackListener)) {
                                diagnostics.recordFallback("Parakeet failed: $message")
                                OverlayService.instance?.setState("RECOVERING", "Switching voice engine")
                            } else {
                                val reason = "Vosk fallback startup failed after Parakeet error: $message"
                                failTerminalCapture(captureId, reason, fallbackUsed = true)
                            }
                        }
                    }
                    return@post
                }
                islandSurfaceStore.clearCapture(captureId, unavailable = true)
                activeCaptureId = null
                handleSilence("error")
            }
        }
    }

    private fun maybeDownloadAsrModel() {
        scope.launch {
            // Restore from Downloads / shared storage first — no network needed.
            if (parakeetModelManager.ensureAvailable()) {
                VoxynLogger.i("ASR Parakeet model restored — using offline STT now", "VOICE")
                return@launch
            }
            parakeetModelManager.download { progress ->
                val pct = (progress * 100).toInt()
                VoxynLogger.i("ASR model download $pct%", "VOICE")
                mainHandler.post {
                    if (!stopping) updateNotification("VOXYN — downloading speech model $pct% (first time only)")
                }
            }
        }
    }

    private fun handleResult(text: String) {
        val previousEngine = activeEngine
        activeEngine = null
        isListening = false
        captureCallbackEpoch.advance()
        releaseAudioEffects()
        islandSurfaceStore.setVoiceState(com.voxyn.overlay.IslandState.PROCESSING, "Processing command")
        consecutiveFailures = 0
        updateNotification("Processing: \"$text\"...")

        VoxynLogger.i("Executing command (mode=$listeningMode): \"$text\"", "VOICE")
        session.addTurn(ConversationTurn(userInput = text, action = "", response = ""))
        engine.process(text)
        waitForEngineThenContinue(previousEngine)
    }

    private fun releaseAndRearm(delayMs: Long) {
        val previousEngine = activeEngine
        activeEngine = null
        isListening = false
        captureCallbackEpoch.advance()
        releaseAudioEffects()
        coordinator.onSessionEnded()
        currentSessionId = ""
        scope.launch {
            previousEngine?.let { awaitRecognizerRelease(it, RECOGNIZER_STOP_TIMEOUT_MS) }
            delay(delayMs)
            mainHandler.post {
                if (!stopping && !micPausedForCall) beginListening()
            }
        }
    }

    private suspend fun awaitTtsAndEchoTail() {
        val deadline = System.currentTimeMillis() + VoxynConstants.PIPELINE_MAX_WAIT_MS
        while (!stopping && System.currentTimeMillis() < deadline && tts.isSpeaking()) {
            delay(50L)
        }
        val remainingEcho = ECHO_TAIL_SETTLE_MS - tts.msSinceSpeechEnded()
        if (remainingEcho > 0L) {
            delay(remainingEcho)
        }
    }

    private fun releaseAndSpeakThenRearm(spokenText: String) {
        val previousEngine = activeEngine
        activeEngine = null
        isListening = false
        captureCallbackEpoch.advance()
        releaseAudioEffects()
        coordinator.onSessionEnded()
        currentSessionId = ""
        updateNotification(modeNotificationText())
        scope.launch {
            previousEngine?.let { awaitRecognizerRelease(it, RECOGNIZER_STOP_TIMEOUT_MS) }
            tts.speakAndWait(spokenText)
            awaitTtsAndEchoTail()
            mainHandler.post {
                if (!stopping && !micPausedForCall) beginListening()
            }
        }
    }

    private fun waitForEngineThenContinue(previousEngine: SpeechRecognizerEngine?) {
        scope.launch {
            previousEngine?.let {
                val releaseOutcome = awaitRecognizerRelease(it, RECOGNIZER_STOP_TIMEOUT_MS)
                if (!releaseOutcome.released) {
                    VoxynLogger.w("Previous recognizer slow to release: ${releaseOutcome.reason}", "VOICE")
                }
            }
            val deadline = System.currentTimeMillis() + VoxynConstants.PIPELINE_MAX_WAIT_MS
            while (!stopping && System.currentTimeMillis() < deadline && (engine.isProcessing() || tts.isSpeaking())) {
                delay(50L)
            }
            awaitTtsAndEchoTail()
            mainHandler.post {
                if (stopping || micPausedForCall) return@post
                coordinator.onSessionEnded()
                currentSessionId = ""
                VoxynLogger.i("Command complete — re-arming listener (mode=$listeningMode)", "VOICE")
                updateNotification(modeNotificationText())
                beginListening()
            }
        }
    }

    private fun handleSilence(reason: String) {
        if (stopping) return
        diagnostics.recordEvent("Silence re-arm: $reason")
        val previousEngine = activeEngine
        activeEngine = null
        isListening = false
        captureCallbackEpoch.advance()
        releaseAudioEffects()
        if (listeningMode == ListeningMode.ACTIVE) {
            OverlayService.instance?.setState("LISTENING", modeStatusLabel())
        } else {
            OverlayService.instance?.setState("IDLE", modeStatusLabel())
        }
        scope.launch {
            previousEngine?.let { awaitRecognizerRelease(it, RECOGNIZER_STOP_TIMEOUT_MS) }
            delay(VoxynConstants.SILENCE_REARM_DELAY_MS)
            mainHandler.post {
                if (!stopping && !micPausedForCall) beginListening()
            }
        }
    }

    private fun markTerminalUnavailable(reason: String, fallbackUsed: Boolean = false) {
        terminalUnavailable = true
        if (!VoiceBootState.markTerminal(this)) {
            VoxynLogger.e("Could not persist terminal voice state: $reason", tag = "VOICE")
        }
        diagnostics.recordFailure(reason, fallbackUsed)
        VoxynLogger.e("Voice recovery entered terminal unavailable state: $reason", tag = "VOICE")
    }

    private fun failTerminalCapture(captureId: String, reason: String, fallbackUsed: Boolean = false) {
        markTerminalUnavailable(reason, fallbackUsed)
        activeEngine = null
        activeCaptureId = null
        isListening = false
        islandSurfaceStore.clearCapture(captureId, unavailable = true)
        releaseAudioEffects()
        OverlayService.instance?.setState("RECOVERING", "Voice engine unavailable")
        updateNotification("VOXYN — voice engine unavailable; tap to resume")
    }

    private fun stopListeningInternal() {
        captureCallbackEpoch.advance() // Invalidate callbacks from the recognizer being stopped.
        activeCaptureId?.let { islandSurfaceStore.clearCapture(it, message = if (stopping) "Listening stopped" else "Listening paused") }
        activeCaptureId = null
        isListening = false
        activeEngine?.stop()
        activeEngine = null
        releaseAudioEffects()
        coordinator.onSessionEnded()
        currentSessionId = ""
    }

    // ─── Phase 1: Hardware audio effects ─────────────────────────────────────

    /**
     * Attach AcousticEchoCanceler, NoiseSuppressor, and AutomaticGainControl
     * to the AudioRecord's audio session. All three run at HAL level — they
     * process PCM before it reaches Vosk or Parakeet, so they don't add
     * CPU overhead to our IO work.
     *
     * Each effect is guarded by isAvailable() because not every device
     * exports these effects (some low-end SOCs omit AEC in the HAL).
     */
    private fun attachAudioEffects(audioSessionId: Int) {
        if (audioSessionId <= 0) {
            VoxynLogger.w("AudioSessionId unavailable — skipping hardware audio effects", "VOICE")
            diagnostics.recordEvent("Optional audio effects skipped: invalid audio session id=$audioSessionId")
            listOf("AcousticEchoCanceler", "NoiseSuppressor", "AutomaticGainControl").forEach { name ->
                diagnostics.recordEvent("Audio effect $name status=SKIPPED reason=invalid audio session")
            }
            return
        }
        releaseAudioEffects() // clear any stale effects from previous session

        runEffect("AcousticEchoCanceler", { AcousticEchoCanceler.isAvailable() }, { AcousticEchoCanceler.create(audioSessionId) }) { echoCanceler = it }
        runEffect("NoiseSuppressor", { NoiseSuppressor.isAvailable() }, { NoiseSuppressor.create(audioSessionId) }) { noiseSuppressor = it }
        runEffect("AutomaticGainControl", { AutomaticGainControl.isAvailable() }, { AutomaticGainControl.create(audioSessionId) }) { gainControl = it }
    }

    private fun <T : android.media.audiofx.AudioEffect> runEffect(name: String, available: () -> Boolean, create: () -> T?, retain: (T?) -> Unit) {
        val attempt = attemptOptionalEffect(available, create) { it.enabled = true }
        retain(attempt.effect)
        when (attempt.state) {
            OptionalEffectState.ENABLED -> {
                diagnostics.recordEvent("Audio effect $name enabled")
                VoxynLogger.i("$name attached", "VOICE")
            }
            OptionalEffectState.UNAVAILABLE -> {
                diagnostics.recordEvent("Audio effect $name unavailable: ${attempt.reason}")
                VoxynLogger.w("$name not available on this device", "VOICE")
            }
            OptionalEffectState.FAILED -> {
                diagnostics.recordEvent("Optional audio effect $name failed: ${attempt.reason}")
                VoxynLogger.w("Optional audio effect $name failed: ${attempt.reason}", "VOICE")
            }
        }
    }

    /** Release all active hardware audio effects. Safe to call when none attached. */
    private fun releaseAudioEffects() {
        releaseEffect("AcousticEchoCanceler", echoCanceler, { it.release() }, { echoCanceler = null })
        releaseEffect("NoiseSuppressor", noiseSuppressor, { it.release() }, { noiseSuppressor = null })
        releaseEffect("AutomaticGainControl", gainControl, { it.release() }, { gainControl = null })
    }

    private fun <T> releaseEffect(name: String, effect: T?, release: (T) -> Unit, clear: () -> Unit) {
        releaseOptionalEffect(effect, release, clear) { reason ->
            diagnostics.recordEvent("Audio effect $name release failed: $reason")
            VoxynLogger.w("Audio effect $name release failed: $reason", "VOICE")
        }
    }

    // ─── Notification ─────────────────────────────────────────────────

    private fun buildNotification(text: String): Notification {
        val openPi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, VoiceInputService::class.java).apply { action = ACTION_STOP_LISTENING },
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("VOXYN")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun createChannel() {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "VOXYN Assistant",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
            )
    }
}
