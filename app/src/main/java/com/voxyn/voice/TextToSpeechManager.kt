package com.voxyn.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.voxyn.utils.VoxynLogger
import com.voxyn.overlay.OverlayService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class VoiceChoice(val displayName: String, val pitch: Float, val speechRate: Float, val voiceFilter: String?) {
    SYSTEM_DEFAULT("System Default", 1.0f, 1.0f, null),
    JARVIS("Jarvis (Warm Male)", 0.88f, 1.0f, "male"),
    FRIDAY("Friday (Crisp Female)", 1.15f, 1.05f, "female"),
    CADENCE("Cadence (Smooth)", 0.98f, 0.95f, null),
    EXPRESSIVE("Dynamic (Expressive)", 1.08f, 1.10f, null);

    companion object {
        fun fromOrdinal(ordinal: Int): VoiceChoice =
            values().getOrElse(ordinal) { SYSTEM_DEFAULT }

        fun fromName(name: String): VoiceChoice =
            values().firstOrNull { it.name.equals(name, ignoreCase = true) || it.displayName.equals(name, ignoreCase = true) }
                ?: SYSTEM_DEFAULT
    }
}

data class VoiceOption(
    val id: String,
    val displayName: String,
    val pitch: Float,
    val speechRate: Float,
    val timbre: String?,
    val isCloned: Boolean = false,
    val profileId: String? = null
)

enum class TtsSpeakResult { COMPLETED, CANCELLED, ERROR }

/**
 * TextToSpeechManager — robust TTS playback with reliable completion callbacks,
 * single-speaker enforcement, voice cloning parameter replication, and selection
 * among built-in presets and custom enrolled friend/owner voices.
 */
class TextToSpeechManager(context: Context, private val diagnostics: VoiceDiagnosticsManager? = null) {

    internal enum class InitializationState { INITIALIZING, READY, FAILED, SHUTDOWN }
    private val state = AtomicReference(InitializationState.INITIALIZING)
    private val stateLock = Any()
    private val engineRef = AtomicReference<TextToSpeech?>(null)
    private val watchdogOwnership = TtsWatchdogOwnership()

    private var tts: TextToSpeech? = null
    private var pendingSpeech: String? = null
    private var pendingCallback: ((TtsSpeakResult) -> Unit)? = null
    private var watchdog: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val isCurrentlySpeaking = AtomicBoolean(false)
    private val speechQueuedOrActive = AtomicBoolean(false)
    private val lastSpeechEndedAtMs = AtomicLong(0L)
    @Volatile var lastSpokenText: String = ""
        private set
    private val requestLedger = TtsRequestLedger()
    private val utteranceSequence = AtomicLong()
    private val activeUtteranceId = AtomicReference<String?>(null)
    @Volatile private var currentVoiceChoice: VoiceChoice = VoiceChoice.SYSTEM_DEFAULT
    @Volatile private var activeVoiceOption: VoiceOption = VoiceOption(
        id = VoiceChoice.SYSTEM_DEFAULT.name,
        displayName = VoiceChoice.SYSTEM_DEFAULT.displayName,
        pitch = VoiceChoice.SYSTEM_DEFAULT.pitch,
        speechRate = VoiceChoice.SYSTEM_DEFAULT.speechRate,
        timbre = VoiceChoice.SYSTEM_DEFAULT.voiceFilter
    )

    init {
        val engine = TextToSpeech(context) { status -> mainHandler.post { onInitializationResult(status) } }
        engineRef.set(engine)
        tts = engine
    }

    private fun onInitializationResult(status: Int) {
        synchronized(stateLock) {
            if (state.get() != InitializationState.INITIALIZING) {
                VoxynLogger.w("Ignoring late TTS initialization callback in ${state.get()}", "TTS")
                return@synchronized
            }
            if (status == TextToSpeech.SUCCESS) {
                tts = engineRef.get()
                tts?.language = Locale.US
                applyVoiceSettings(activeVoiceOption.pitch, activeVoiceOption.speechRate, activeVoiceOption.timbre)
                setupProgressListener()
                state.set(transitionTtsState(state.get(), TtsInitEvent.READY))
                VoxynLogger.i("TTS ready (voice: ${activeVoiceOption.displayName})", "TTS")
                pendingSpeech?.let { text ->
                    val cb = pendingCallback
                    pendingSpeech = null
                    pendingCallback = null
                    speakNow(text, cb)
                }
            } else {
                VoxynLogger.e("TTS init failed: $status", tag = "TTS")
                diagnostics?.recordFailure("TTS initialization failed: status=$status")
                state.set(transitionTtsState(state.get(), TtsInitEvent.FAILED))
                speechQueuedOrActive.set(false)
                pendingSpeech = null
                pendingCallback?.let { callback -> mainHandler.post { callback(TtsSpeakResult.ERROR) } }
                pendingCallback = null
                completeCallbacks(TtsSpeakResult.ERROR)
            }
        }
    }


    fun getAvailableVoices(): List<VoiceChoice> = VoiceChoice.values().toList()

    fun getVoiceChoice(): VoiceChoice = currentVoiceChoice

    fun getActiveVoiceOption(): VoiceOption = activeVoiceOption

    fun setVoiceChoice(choice: VoiceChoice) {
        currentVoiceChoice = choice
        activeVoiceOption = VoiceOption(
            id = choice.name,
            displayName = choice.displayName,
            pitch = choice.pitch,
            speechRate = choice.speechRate,
            timbre = choice.voiceFilter
        )
        applyVoiceSettings(choice.pitch, choice.speechRate, choice.voiceFilter)
        VoxynLogger.i("TTS voice switched to preset: ${choice.displayName}", "TTS")
    }

    fun setVoiceOption(option: VoiceOption) {
        activeVoiceOption = option
        currentVoiceChoice = VoiceChoice.fromName(option.id)
        applyVoiceSettings(option.pitch, option.speechRate, option.timbre)
        VoxynLogger.i("TTS voice switched to: ${option.displayName} (pitch=${option.pitch}, rate=${option.speechRate}, timbre=${option.timbre})", "TTS")
    }

    fun setClonedVoice(profile: com.voxyn.security.SpeakerProfile) {
        val label = if (profile.isOwner) "My Voice (${profile.name})" else "${profile.name}'s Voice"
        val option = VoiceOption(
            id = "cloned_${profile.id}",
            displayName = label,
            pitch = profile.pitch,
            speechRate = profile.speechRate,
            timbre = profile.timbre,
            isCloned = true,
            profileId = profile.id
        )
        setVoiceOption(option)
    }

    private fun applyVoiceSettings(pitch: Float, rate: Float, filter: String?) {
        val engine = tts ?: return
        engine.setPitch(pitch)
        engine.setSpeechRate(rate)
        try {
            val available = engine.voices ?: emptySet()
            if (filter != null) {
                val match = available.firstOrNull { v ->
                    v.locale.language == Locale.US.language &&
                    v.name.contains(filter, ignoreCase = true) &&
                    !v.isNetworkConnectionRequired
                } ?: available.firstOrNull { v ->
                    v.name.contains(filter, ignoreCase = true)
                }
                if (match != null) {
                    engine.voice = match
                    VoxynLogger.d("Matched Android TTS voice: ${match.name}", "TTS")
                }
            }
        } catch (e: Exception) {
            VoxynLogger.w("Could not set specific voice: ${e.message}", "TTS")
        }
    }

    private fun setupProgressListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId == activeUtteranceId.get()) {
                    isCurrentlySpeaking.set(true)
                    OverlayService.instance?.setSpeechActive(true)
                }
                VoxynLogger.d("TTS started: $utteranceId", "TTS")
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId == null || !activeUtteranceId.compareAndSet(utteranceId, null)) return
                cancelWatchdog()
                watchdogOwnership.cancel(utteranceId)
                isCurrentlySpeaking.set(false)
                speechQueuedOrActive.set(false)
                lastSpeechEndedAtMs.set(System.currentTimeMillis())
                OverlayService.instance?.setSpeechActive(false)
                VoxynLogger.d("TTS completed: $utteranceId", "TTS")
                resolveRequest(utteranceId, TtsSpeakResult.COMPLETED)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId != null) onUtteranceError(utteranceId, "unspecified")
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId != null) onUtteranceError(utteranceId, "code=$errorCode")
            }
        })
    }

    fun speak(text: String, onComplete: (() -> Unit)? = null) {
        speakRequest(text, onComplete?.let { callback -> { _: TtsSpeakResult -> callback() } })
    }

    fun speakWithResult(text: String, onComplete: (TtsSpeakResult) -> Unit) {
        speakRequest(text, onComplete)
    }

    private fun speakRequest(text: String, onComplete: ((TtsSpeakResult) -> Unit)?) {
        if (text.isBlank()) {
            onComplete?.invoke(TtsSpeakResult.COMPLETED)
            return
        }
        synchronized(stateLock) {
        when (ttsRequestMode(state.get())) {
        TtsRequestMode.REJECT -> {
            VoxynLogger.w("Rejecting TTS request: initialization state ${state.get()}", "TTS")
            onComplete?.let { callback -> mainHandler.post { callback(TtsSpeakResult.ERROR) } }
            return
        }
        TtsRequestMode.QUEUE -> {
            speechQueuedOrActive.set(true)
            lastSpokenText = sanitizeForSpeech(text)
            pendingCallback?.let { callback -> mainHandler.post { callback(TtsSpeakResult.CANCELLED) } }
            pendingSpeech = text
            pendingCallback = onComplete
            VoxynLogger.d("TTS not ready; response queued", "TTS")
            return
        }
        TtsRequestMode.START -> speakNow(text, onComplete)
        }
        }
    }

    suspend fun speakAndWait(text: String) {
        if (text.isBlank()) return
        val deferred = CompletableDeferred<Unit>()
        speak(text) { deferred.complete(Unit) }
        val completed = withTimeoutOrNull(SPEECH_COMPLETION_TIMEOUT_MS) {
            deferred.await()
            true
        } == true
        if (!completed) {
            VoxynLogger.w("TTS completion timed out; stopping the active utterance", "TTS")
            stop()
        }
    }

    private fun speakNow(text: String, onComplete: ((TtsSpeakResult) -> Unit)?) {
        // QUEUE_FLUSH alone is not enough to make stale completion callbacks safe.
        // Complete any replaced request so speakAndWait callers cannot hang.
        cancelWatchdog()
        try { tts?.stop() } catch (e: Exception) { VoxynLogger.w("TTS replacement stop failed: ${e.message}", "TTS") }
        activeUtteranceId.set(null)
        isCurrentlySpeaking.set(false)
        OverlayService.instance?.setSpeechActive(false)
        completeCallbacks(TtsSpeakResult.CANCELLED)
        val cleanText = sanitizeForSpeech(text)
        if (cleanText.isBlank()) {
            speechQueuedOrActive.set(false)
            onComplete?.let { cb -> mainHandler.post { cb(TtsSpeakResult.COMPLETED) } }
            return
        }
        val utteranceId = "voxyn_${utteranceSequence.incrementAndGet()}"
        activeUtteranceId.set(utteranceId)
        speechQueuedOrActive.set(true)
        lastSpokenText = cleanText
        if (onComplete != null) {
            requestLedger.register(utteranceId) { result -> mainHandler.post { onComplete(result) } }
        }
        VoxynLogger.i("TTS: \"$cleanText\"", "TTS")
        val watchdogTask = Runnable { onUtteranceTimeout(utteranceId) }
        watchdogOwnership.arm(utteranceId)
        watchdog = watchdogTask
        mainHandler.postDelayed(watchdogTask, ACTIVE_UTTERANCE_TIMEOUT_MS)
        try {
            val engine = tts
            if (engine == null) {
                onUtteranceError(utteranceId, "TTS engine unavailable during enqueue")
                return
            }
            val result = engine.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (result == TextToSpeech.ERROR) onUtteranceError(utteranceId, "platform rejected utterance")
        } catch (e: Exception) {
            onUtteranceError(utteranceId, "platform enqueue threw: ${e.message}")
        }
    }

    private fun sanitizeForSpeech(raw: String): String {
        return raw
            // Strip any leading AI persona prefix like "VOXYN:", "VOXYN -", "Assistant:", etc.
            .replaceFirst(Regex("^(?:VOXYN|VOXIN|Assistant|AI|Bot)\\s*[:\\-–—]?\\s*", RegexOption.IGNORE_CASE), "")
            // Replace all-caps VOXYN so TTS doesn't spell it out as V-O-X-Y-N
            .replace(Regex("\\bVOXYN\\b", RegexOption.IGNORE_CASE), "Voxyn")
            .replace(Regex("\\bV-O-X-Y-N\\b", RegexOption.IGNORE_CASE), "Voxyn")
            .replace(Regex("\\bV O X Y N\\b", RegexOption.IGNORE_CASE), "Voxyn")
            // Clean up Markdown formatting
            .replace(Regex("\\*\\*(.*?)\\*\\*"), "$1")
            .replace(Regex("\\*(.*?)\\*"), "$1")
            .replace(Regex("`([^`]+)`"), "$1")
            .replace(Regex("https?://\\S+"), "link")
            .replace(Regex("[#_~]"), " ")
            .trim()
    }

    fun isSpeaking(): Boolean =
        speechQueuedOrActive.get() || isCurrentlySpeaking.get() || (tts?.isSpeaking == true)

    fun msSinceSpeechEnded(): Long {
        if (isSpeaking()) return 0L
        val endedAt = lastSpeechEndedAtMs.get()
        if (endedAt <= 0L) return Long.MAX_VALUE
        return (System.currentTimeMillis() - endedAt).coerceAtLeast(0L)
    }

    fun stop() {
        synchronized(stateLock) {
        cancelWatchdog()
        completeCallbacks(TtsSpeakResult.CANCELLED)
        activeUtteranceId.set(null)
        isCurrentlySpeaking.set(false)
        speechQueuedOrActive.set(false)
        if (lastSpokenText.isNotEmpty()) lastSpeechEndedAtMs.set(System.currentTimeMillis())
        OverlayService.instance?.setSpeechActive(false)
        try { tts?.stop() } catch (e: Exception) {
            VoxynLogger.w("TTS stop failed: ${e.message}", "TTS")
            diagnostics?.recordEvent("TTS stop failed: ${e.message}")
        }
        }
    }

    fun shutdown() {
        synchronized(stateLock) {
            if (state.get() == InitializationState.SHUTDOWN) return
            state.set(transitionTtsState(state.get(), TtsInitEvent.SHUTDOWN))
            speechQueuedOrActive.set(false)
            pendingSpeech = null
            pendingCallback?.let { callback -> mainHandler.post { callback(TtsSpeakResult.CANCELLED) } }
            pendingCallback = null
        }
        stop()
        tts?.shutdown()
        tts = null
    }

    private fun onUtteranceError(id: String, reason: String) {
        if (!activeUtteranceId.compareAndSet(id, null)) return
        cancelWatchdog()
        isCurrentlySpeaking.set(false)
        speechQueuedOrActive.set(false)
        lastSpeechEndedAtMs.set(System.currentTimeMillis())
        OverlayService.instance?.setSpeechActive(false)
        VoxynLogger.w("TTS utterance error ($reason): $id", "TTS")
        resolveRequest(id, TtsSpeakResult.ERROR)
    }

    private fun onUtteranceTimeout(id: String) {
        if (!watchdogOwnership.claimTimeout(id) || !activeUtteranceId.compareAndSet(id, null)) return
        watchdog = null
        isCurrentlySpeaking.set(false)
        speechQueuedOrActive.set(false)
        lastSpeechEndedAtMs.set(System.currentTimeMillis())
        OverlayService.instance?.setSpeechActive(false)
        VoxynLogger.w("TTS timeout; stopping stuck utterance $id", "TTS")
        diagnostics?.recordFailure("TTS utterance timeout: $id")
        try { tts?.stop() } catch (e: Exception) { VoxynLogger.w("TTS timeout recovery stop failed: ${e.message}", "TTS") }
        diagnostics?.recordEvent("TTS timeout recovery stop issued for $id")
        resolveRequest(id, TtsSpeakResult.ERROR)
    }

    private fun cancelWatchdog() {
        watchdog?.let(mainHandler::removeCallbacks)
        watchdog = null
        watchdogOwnership.cancel()
    }

    private fun completeCallbacks(result: TtsSpeakResult) {
        requestLedger.resolveAll(result)
    }

    private fun resolveRequest(id: String, result: TtsSpeakResult) {
        requestLedger.resolve(id, result)
    }

    private companion object {
        const val SPEECH_COMPLETION_TIMEOUT_MS = 30_000L
        // Conservative cap for long spoken responses; callbacks remain authoritative.
        const val ACTIVE_UTTERANCE_TIMEOUT_MS = 60_000L
    }
}
