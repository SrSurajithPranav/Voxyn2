package com.voxyn.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognizerOwnershipPolicyTest {
    @Test fun callbacksFromPreviousEpochAreInvalidatedBeforeFallback() {
        val epochs = RecognizerCallbackEpoch()
        val parakeetEpoch = epochs.advance()
        assertTrue(epochs.isCurrent(parakeetEpoch))
        val fallbackEpoch = epochs.advance()
        assertFalse(epochs.isCurrent(parakeetEpoch))
        assertTrue(epochs.isCurrent(fallbackEpoch))
        epochs.advance() // Service shutdown invalidates fallback callbacks too.
        assertFalse(epochs.isCurrent(fallbackEpoch))
    }

    @Test fun fallbackCanProceedOnlyAfterWorkerConfirmsRelease() = runBlocking {
        val completion = CompletableDeferred<Boolean>()
        val oldRecognizer = FakeRecognizer { completion.await() }
        val releaseCheck = async { awaitRecognizerRelease(oldRecognizer, 1_500L) }
        completion.complete(true)
        assertTrue(releaseCheck.await().released)
    }

    @Test fun timeoutOrStopReleaseExceptionFailsClosed() = runBlocking {
        val timedOut = FakeRecognizer { false }
        val throwing = FakeRecognizer { throw IllegalStateException("release failed") }
        assertFalse(awaitRecognizerRelease(timedOut, 1_500L).released)
        assertFalse(awaitRecognizerRelease(throwing, 1_500L).released)
    }

    @Test fun legacyStopCannotClaimOwnershipWasReleased() = runBlocking {
        val legacy = object : SpeechRecognizerEngine {
            override val isRunning = false
            override fun start(listener: SpeechRecognizerEngine.Listener) = true
            override fun stop() = Unit
        }
        assertFalse(awaitRecognizerRelease(legacy, 1_500L).released)
    }

    @Test fun microphoneLeaseBlocksFallbackUntilOldOwnerReleaseIsConfirmed() {
        val parakeetRecord = Any()
        val voskRecord = Any()
        assertTrue(ProcessMicrophoneLease.acquire(parakeetRecord))
        assertFalse(ProcessMicrophoneLease.acquire(voskRecord))
        assertTrue(ProcessMicrophoneLease.release(parakeetRecord))
        assertTrue(ProcessMicrophoneLease.acquire(voskRecord))
        assertTrue(ProcessMicrophoneLease.release(voskRecord))
    }

    private class FakeRecognizer(private val release: suspend () -> Boolean) : SpeechRecognizerEngine {
        override val isRunning = true
        override fun start(listener: SpeechRecognizerEngine.Listener) = true
        override fun stop() = Unit
        override suspend fun stopAndAwait(timeoutMs: Long) = release()
    }
}
