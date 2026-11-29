package com.voxyn.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRecoveryPolicyTest {
    @Test fun enabledAndAvailableStateMayRecover() {
        assertTrue(VoiceRecoveryPolicy.canRecover(true, false))
    }

    @Test fun disabledListeningCannotRecover() {
        assertFalse(VoiceRecoveryPolicy.canRecover(false, false))
    }

    @Test fun terminalUnavailableStateCannotRecover() {
        assertFalse(VoiceRecoveryPolicy.canRecover(true, true))
    }

    @Test fun incompletePreferenceReadFailsClosed() {
        assertFalse(VoiceRecoveryPolicy.canRecover(null, false))
        assertFalse(VoiceRecoveryPolicy.canRecover(true, null))
    }

    @Test fun staleBootIntentCannotOverrideExplicitStop() {
        val receiverSnapshot = VoiceRecoveryPolicy.Snapshot(true, false)
        assertTrue(VoiceRecoveryPolicy.canRecover(receiverSnapshot.listeningEnabled, receiverSnapshot.terminalUnavailable))

        val stopped = VoiceRecoveryPolicy.explicitStop(receiverSnapshot)
        val afterStaleBootHandling = VoiceRecoveryPolicy.bootRecovery(stopped)

        assertFalse(VoiceRecoveryPolicy.canRecover(afterStaleBootHandling.listeningEnabled, afterStaleBootHandling.terminalUnavailable))
    }

    @Test fun bootRecoveryDoesNotClearTerminalState() {
        val terminal = VoiceRecoveryPolicy.markTerminal(VoiceRecoveryPolicy.Snapshot(true, false))
        val afterBoot = VoiceRecoveryPolicy.bootRecovery(terminal)
        assertTrue(afterBoot.terminalUnavailable == true)
        assertFalse(VoiceRecoveryPolicy.canRecover(afterBoot.listeningEnabled, afterBoot.terminalUnavailable))
    }

    @Test fun explicitStartIsTheOnlyPolicyTransitionThatClearsTerminalState() {
        val terminal = VoiceRecoveryPolicy.markTerminal(VoiceRecoveryPolicy.Snapshot(true, false))
        val bootAttempt = VoiceRecoveryPolicy.bootRecovery(terminal)
        assertTrue(bootAttempt.terminalUnavailable == true)
        assertFalse(VoiceRecoveryPolicy.canRecover(bootAttempt.listeningEnabled, bootAttempt.terminalUnavailable))

        val explicit = VoiceRecoveryPolicy.explicitStart()
        assertTrue(VoiceRecoveryPolicy.canRecover(explicit.listeningEnabled, explicit.terminalUnavailable))
    }
}
