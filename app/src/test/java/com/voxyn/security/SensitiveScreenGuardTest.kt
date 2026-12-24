package com.voxyn.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveScreenGuardTest {

    @Test
    fun `blocks UPI banking wallet and password manager packages`() {
        assertTrue(SensitiveScreenGuard.isBlockedAutomationPackage("com.google.android.apps.nbu.paisa.user"))
        assertTrue(SensitiveScreenGuard.isBlockedAutomationPackage("com.phonepe.app"))
        assertTrue(SensitiveScreenGuard.isBlockedAutomationPackage("net.one97.paytm"))
        assertTrue(SensitiveScreenGuard.isBlockedAutomationPackage("com.x8bit.bitwarden"))
        assertFalse(SensitiveScreenGuard.isBlockedAutomationPackage("com.google.android.youtube"))
        assertFalse(SensitiveScreenGuard.isBlockedAutomationPackage("com.android.deskclock"))
    }

    @Test
    fun `redacts card numbers and otp codes before leaving device`() {
        val raw = "Your OTP is 482913. Card 4111 1111 1111 1234 charged."
        val safe = SensitiveScreenGuard.redactSensitiveText(raw)
        assertFalse(safe.contains("482913"))
        assertFalse(safe.contains("4111"))
        assertTrue(safe.contains("[REDACTED]"))
        assertTrue(safe.contains("[REDACTED_CARD]"))
    }

    @Test
    fun `detects secrets so casual memory does not save them`() {
        assertTrue(SensitiveScreenGuard.containsSecret("My password is hunter2"))
        assertTrue(SensitiveScreenGuard.containsSecret("verification code: 993412"))
        assertFalse(SensitiveScreenGuard.containsSecret("My favorite drink is filter coffee"))
    }
}
