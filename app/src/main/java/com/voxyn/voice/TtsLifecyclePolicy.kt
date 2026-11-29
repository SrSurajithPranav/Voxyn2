package com.voxyn.voice

import java.util.concurrent.ConcurrentHashMap

/** Init is one-shot: READY/FAILED/SHUTDOWN are terminal for this engine instance. */
internal enum class TtsInitEvent { READY, FAILED, SHUTDOWN }

internal fun transitionTtsState(
    current: TextToSpeechManager.InitializationState,
    event: TtsInitEvent
): TextToSpeechManager.InitializationState = when (current) {
    TextToSpeechManager.InitializationState.INITIALIZING -> when (event) {
        TtsInitEvent.READY -> TextToSpeechManager.InitializationState.READY
        TtsInitEvent.FAILED -> TextToSpeechManager.InitializationState.FAILED
        TtsInitEvent.SHUTDOWN -> TextToSpeechManager.InitializationState.SHUTDOWN
    }
    TextToSpeechManager.InitializationState.READY -> if (event == TtsInitEvent.SHUTDOWN) event.toState() else current
    TextToSpeechManager.InitializationState.FAILED -> if (event == TtsInitEvent.SHUTDOWN) event.toState() else current
    TextToSpeechManager.InitializationState.SHUTDOWN -> current
}

private fun TtsInitEvent.toState() = when (this) {
    TtsInitEvent.READY -> TextToSpeechManager.InitializationState.READY
    TtsInitEvent.FAILED -> TextToSpeechManager.InitializationState.FAILED
    TtsInitEvent.SHUTDOWN -> TextToSpeechManager.InitializationState.SHUTDOWN
}

internal enum class TtsRequestMode { QUEUE, START, REJECT }

internal fun ttsRequestMode(state: TextToSpeechManager.InitializationState): TtsRequestMode = when (state) {
    TextToSpeechManager.InitializationState.INITIALIZING -> TtsRequestMode.QUEUE
    TextToSpeechManager.InitializationState.READY -> TtsRequestMode.START
    TextToSpeechManager.InitializationState.FAILED,
    TextToSpeechManager.InitializationState.SHUTDOWN -> TtsRequestMode.REJECT
}

/** Identity gate makes a stale timeout inert after an utterance is replaced or completed. */
internal class TtsWatchdogOwnership {
    private var activeUtteranceId: String? = null

    @Synchronized fun arm(id: String) { activeUtteranceId = id }

    @Synchronized fun cancel(id: String? = null) {
        if (id == null || activeUtteranceId == id) activeUtteranceId = null
    }

    @Synchronized fun claimTimeout(id: String): Boolean {
        if (activeUtteranceId != id) return false
        activeUtteranceId = null
        return true
    }
}

/** Concurrent remove is the single winner for every request callback. */
internal class TtsRequestLedger {
    private val callbacks = ConcurrentHashMap<String, (TtsSpeakResult) -> Unit>()

    fun register(id: String, callback: (TtsSpeakResult) -> Unit) { callbacks[id] = callback }

    fun resolve(id: String, result: TtsSpeakResult): Boolean =
        callbacks.remove(id)?.let { callback -> callback(result); true } ?: false

    fun resolveAll(result: TtsSpeakResult) {
        callbacks.keys.toList().forEach { resolve(it, result) }
    }
}
