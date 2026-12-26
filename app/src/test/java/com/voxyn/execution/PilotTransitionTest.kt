package com.voxyn.execution

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PilotTransitionTest {

    @Test
    fun `screen signature detects unchanged vs progressed screens`() {
        val before = PilotAgentEngine.computeScreenSignature(
            "com.google.android.apps.maps",
            "App: com.google.android.apps.maps\n[1] (clickable) \"Directions\"\n[2] (editable) \"Search\""
        )
        val same = PilotAgentEngine.computeScreenSignature(
            "com.google.android.apps.maps",
            "App: com.google.android.apps.maps\n[1] (clickable) \"Directions\"\n[2] (editable) \"Search\""
        )
        val after = PilotAgentEngine.computeScreenSignature(
            "com.google.android.apps.maps",
            "App: com.google.android.apps.maps\n[1] (clickable) \"Start\"\n[2] \"18 min (6.4 km)\""
        )
        val differentApp = PilotAgentEngine.computeScreenSignature(
            "com.whatsapp",
            "App: com.whatsapp\n[1] \"Chats\""
        )

        assertFalse(PilotAgentEngine.isScreenChanged(before, same))
        assertTrue(PilotAgentEngine.isScreenChanged(before, after))
        assertTrue(PilotAgentEngine.isScreenChanged(before, differentApp))
    }
}
