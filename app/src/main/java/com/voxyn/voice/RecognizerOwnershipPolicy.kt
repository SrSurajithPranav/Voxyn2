package com.voxyn.voice

import java.util.concurrent.atomic.AtomicLong

/** Invalidates callbacks from a recognizer as soon as fallback or shutdown starts. */
internal class RecognizerCallbackEpoch {
    private val current = AtomicLong(0L)
    fun advance(): Long = current.incrementAndGet()
    fun isCurrent(epoch: Long): Boolean = current.get() == epoch
}

/** Process-wide lease prevents a new engine instance from recording while an old release is unconfirmed. */
internal object ProcessMicrophoneLease {
    private var owner: Any? = null

    @Synchronized fun acquire(candidate: Any): Boolean {
        if (owner != null) return owner === candidate
        owner = candidate
        return true
    }

    @Synchronized fun release(candidate: Any): Boolean {
        if (owner !== candidate) return false
        owner = null
        return true
    }
}

internal data class RecognizerReleaseOutcome(val released: Boolean, val reason: String? = null)

internal suspend fun awaitRecognizerRelease(
    recognizer: SpeechRecognizerEngine,
    timeoutMs: Long
): RecognizerReleaseOutcome = try {
    if (recognizer.stopAndAwait(timeoutMs)) {
        RecognizerReleaseOutcome(released = true)
    } else {
        RecognizerReleaseOutcome(released = false, reason = "worker timeout or microphone release unconfirmed")
    }
} catch (e: Exception) {
    RecognizerReleaseOutcome(released = false, reason = "stop/release threw: ${e.message ?: e.javaClass.simpleName}")
}
