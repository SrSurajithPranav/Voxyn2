package com.voxyn.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OptionalAudioEffectPolicyTest {
    @Test fun unsupportedEffectDoesNotAttemptCreation() {
        var created = false
        val result = attemptOptionalEffect({ false }, { created = true; Any() }, {})
        assertEquals(OptionalEffectState.UNAVAILABLE, result.state)
        assertFalse(created)
        assertNotNull(result.reason)
    }

    @Test fun creationAndEnableFailuresAreIsolatedAndReported() {
        val creation = attemptOptionalEffect<Any>({ true }, { throw IllegalStateException("factory") }, {})
        assertEquals(OptionalEffectState.FAILED, creation.state)
        assertNull(creation.effect)
        assertTrue(creation.reason!!.contains("factory"))

        val handle = Any()
        val enable = attemptOptionalEffect({ true }, { handle }, { throw IllegalStateException("enable") })
        assertEquals(OptionalEffectState.FAILED, enable.state)
        assertTrue(enable.effect === handle) // Retain it so cleanup can still release it.
        assertTrue(enable.reason!!.contains("enable"))
    }

    @Test fun failedReleaseStillClearsSlotAndDoesNotThrow() {
        val handle = Any()
        var cleared = false
        var failure: String? = null
        releaseOptionalEffect(handle, { throw IllegalStateException("release") }, { cleared = true }) { failure = it }
        assertTrue(cleared)
        assertEquals("release", failure)
    }

    @Test fun oneReleaseFailureDoesNotBlockTheNextEffectRelease() {
        val released = mutableListOf<String>()
        var firstCleared = false
        var secondCleared = false
        releaseOptionalEffect("aec", { throw IllegalStateException("aec release") }, { firstCleared = true }) {}
        releaseOptionalEffect("ns", { released += it }, { secondCleared = true }) {}
        assertTrue(firstCleared)
        assertTrue(secondCleared)
        assertEquals(listOf("ns"), released)
    }
}
