package com.voxyn.execution

import org.junit.Assert.assertTrue
import org.junit.Test

class PilotSafetyPolicyTest {

    @Test
    fun `blocks banking and UPI apps unconditionally`() {
        val verdict = PilotSafetyPolicy.evaluate("com.phonepe.app", PilotAction.TapText("Pay"))
        assertTrue(verdict is PilotSafetyVerdict.Blocked)
    }

    @Test
    fun `requires approval for risky tap labels`() {
        val verdict = PilotSafetyPolicy.evaluate("com.whatsapp", PilotAction.TapText("Send"))
        assertTrue(verdict is PilotSafetyVerdict.NeedsApproval)
    }

    @Test
    fun `allows safe navigation actions`() {
        val verdict = PilotSafetyPolicy.evaluate("com.google.android.youtube", PilotAction.Scroll(forward = true))
        assertTrue(verdict is PilotSafetyVerdict.Allowed)
    }

    @Test
    fun `blocks typing sensitive OTP or password secrets`() {
        val verdict = PilotSafetyPolicy.evaluate("com.android.chrome", PilotAction.TypeText("Your OTP is 123456"))
        assertTrue(verdict is PilotSafetyVerdict.Blocked)
    }
}
