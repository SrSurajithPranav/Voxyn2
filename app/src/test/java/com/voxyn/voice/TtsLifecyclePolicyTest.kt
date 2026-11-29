package com.voxyn.voice

import com.voxyn.voice.TextToSpeechManager.InitializationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsLifecyclePolicyTest {
    @Test fun initializationTransitionsAreOneShotAndShutdownIsAbsorbing() {
        assertEquals(InitializationState.READY, transitionTtsState(InitializationState.INITIALIZING, TtsInitEvent.READY))
        assertEquals(InitializationState.FAILED, transitionTtsState(InitializationState.INITIALIZING, TtsInitEvent.FAILED))
        assertEquals(InitializationState.SHUTDOWN, transitionTtsState(InitializationState.INITIALIZING, TtsInitEvent.SHUTDOWN))
        assertEquals(InitializationState.FAILED, transitionTtsState(InitializationState.FAILED, TtsInitEvent.READY))
        assertEquals(InitializationState.SHUTDOWN, transitionTtsState(InitializationState.SHUTDOWN, TtsInitEvent.READY))
        assertEquals(InitializationState.SHUTDOWN, transitionTtsState(InitializationState.SHUTDOWN, TtsInitEvent.FAILED))
    }

    @Test fun requestsQueueStartOrRejectBasedOnInitializationState() {
        assertEquals(TtsRequestMode.QUEUE, ttsRequestMode(InitializationState.INITIALIZING))
        assertEquals(TtsRequestMode.START, ttsRequestMode(InitializationState.READY))
        assertEquals(TtsRequestMode.REJECT, ttsRequestMode(InitializationState.FAILED))
        assertEquals(TtsRequestMode.REJECT, ttsRequestMode(InitializationState.SHUTDOWN))
    }

    @Test fun staleWatchdogCannotClaimReplacementAndTerminalEventWinsOnce() {
        val ownership = TtsWatchdogOwnership()
        ownership.arm("first")
        ownership.arm("replacement")

        assertFalse(ownership.claimTimeout("first"))
        assertTrue(ownership.claimTimeout("replacement"))
        assertFalse(ownership.claimTimeout("replacement"))
    }

    @Test fun requestLedgerResolvesReplacementAndDuplicateTerminalEventsOnce() {
        val ledger = TtsRequestLedger()
        val oldResults = mutableListOf<TtsSpeakResult>()
        val replacementResults = mutableListOf<TtsSpeakResult>()
        ledger.register("old") { oldResults += it }
        ledger.register("new") { replacementResults += it }

        assertTrue(ledger.resolve("old", TtsSpeakResult.CANCELLED))
        assertFalse(ledger.resolve("old", TtsSpeakResult.ERROR))
        assertTrue(ledger.resolve("new", TtsSpeakResult.COMPLETED))
        assertFalse(ledger.resolve("new", TtsSpeakResult.ERROR))
        assertEquals(listOf(TtsSpeakResult.CANCELLED), oldResults)
        assertEquals(listOf(TtsSpeakResult.COMPLETED), replacementResults)
    }

    @Test fun requestLedgerResolvesAllOutstandingRequestsOnShutdown() {
        val ledger = TtsRequestLedger()
        val results = mutableListOf<TtsSpeakResult>()
        ledger.register("active") { results += it }
        ledger.register("another") { results += it }

        ledger.resolveAll(TtsSpeakResult.CANCELLED)
        ledger.resolveAll(TtsSpeakResult.ERROR)

        assertEquals(2, results.size)
        assertTrue(results.all { it == TtsSpeakResult.CANCELLED })
    }
}
