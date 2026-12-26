package com.voxyn.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeModePolicyTest {

    @Test
    fun `ignores non-wake speech while in standby`() {
        assertEquals(
            WakeDecision.IgnoreInStandby,
            WakeModePolicy.evaluate(ListeningMode.STANDBY, "turn on bluetooth")
        )
        assertEquals(
            WakeDecision.IgnoreInStandby,
            WakeModePolicy.evaluate(ListeningMode.STANDBY, "what is the weather today")
        )
    }

    @Test
    fun `wakes on hey voxyn and phonetic variants`() {
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "Hey VOXYN"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey voxin"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hay voxen"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hi vox in"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey vaccine"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey boxing"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey vixen"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey oxygen"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "He walks in."))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "He works."))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey walks in"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "Hey Walkson."))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey woxen"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey foxon"))
        assertEquals(WakeDecision.WakeOnly, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey boxon"))
        assertEquals(
            WakeDecision.IgnoreInStandby,
            WakeModePolicy.evaluate(ListeningMode.STANDBY, "he works at google")
        )
        assertEquals(
            WakeDecision.IgnoreInStandby,
            WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey mom")
        )
    }

    @Test
    fun `wakes and immediately executes trailing command`() {
        val decision = WakeModePolicy.evaluate(ListeningMode.STANDBY, "Hey Voxyn, turn on flashlight")
        assertTrue(decision is WakeDecision.WakeAndExecute)
        assertEquals("turn on flashlight", (decision as WakeDecision.WakeAndExecute).command)
    }

    @Test
    fun `executes every command directly while active without wake word`() {
        assertEquals(
            WakeDecision.ExecuteActive("open YouTube"),
            WakeModePolicy.evaluate(ListeningMode.ACTIVE, "open YouTube")
        )
        assertEquals(
            WakeDecision.ExecuteActive("increase volume"),
            WakeModePolicy.evaluate(ListeningMode.ACTIVE, "increase volume")
        )
    }

    @Test
    fun `strips optional repeated hey voxyn prefix while active`() {
        assertEquals(
            WakeDecision.ExecuteActive("what time is it"),
            WakeModePolicy.evaluate(ListeningMode.ACTIVE, "Hey Voxyn what time is it")
        )
    }

    @Test
    fun `rejects ordinary English false positives and mid-sentence homophones in standby`() {
        assertEquals(WakeDecision.IgnoreInStandby, WakeModePolicy.evaluate(ListeningMode.STANDBY, "vaccine"))
        assertEquals(WakeDecision.IgnoreInStandby, WakeModePolicy.evaluate(ListeningMode.STANDBY, "I need a vaccine"))
        assertEquals(WakeDecision.IgnoreInStandby, WakeModePolicy.evaluate(ListeningMode.STANDBY, "oxygen"))
        assertEquals(WakeDecision.IgnoreInStandby, WakeModePolicy.evaluate(ListeningMode.STANDBY, "check the oxygen level"))
        assertEquals(WakeDecision.IgnoreInStandby, WakeModePolicy.evaluate(ListeningMode.STANDBY, "boxing"))
        assertEquals(WakeDecision.IgnoreInStandby, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey watson"))
        assertEquals(WakeDecision.IgnoreInStandby, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey vaccine turn on wifi"))
        assertEquals(WakeDecision.IgnoreInStandby, WakeModePolicy.evaluate(ListeningMode.STANDBY, "she said hey vixen yesterday"))
        assertEquals(WakeDecision.IgnoreInStandby, WakeModePolicy.evaluate(ListeningMode.STANDBY, "hey vaccine", confidence = 0.25f))
    }

    @Test
    fun `enters standby on turn off or sleep phrases`() {
        assertEquals(WakeDecision.EnterStandby, WakeModePolicy.evaluate(ListeningMode.ACTIVE, "turn off"))
        assertEquals(WakeDecision.EnterStandby, WakeModePolicy.evaluate(ListeningMode.ACTIVE, "Stop listening"))
        assertEquals(WakeDecision.EnterStandby, WakeModePolicy.evaluate(ListeningMode.ACTIVE, "go to sleep."))
        assertEquals(WakeDecision.EnterStandby, WakeModePolicy.evaluate(ListeningMode.ACTIVE, "turn off voxyn"))
        assertEquals(WakeDecision.EnterStandby, WakeModePolicy.evaluate(ListeningMode.ACTIVE, "bye voxyn"))
    }
}
