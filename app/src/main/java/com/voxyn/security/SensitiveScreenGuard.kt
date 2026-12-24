package com.voxyn.security

/**
 * OpenUltron-inspired safety guard for Accessibility automation ("Pilot") and
 * screen-text memory/AI capture.
 *
 * - Redacts credit/debit card numbers, OTP/verification codes, and CVVs before
 *   screen text is saved or sent to any LLM.
 * - Blocks automated clicking/typing inside banking, UPI, wallet, and password
 *   manager packages.
 */
object SensitiveScreenGuard {

    private val BLOCKED_PACKAGE_KEYWORDS = listOf(
        "paisa",           // Google Pay India
        "gpay",
        "phonepe",
        "paytm",
        "bhim",
        "cred",
        "amazon.mshop",
        "paypal",
        "venmo",
        "cashapp",
        "bank",
        "sbi",
        "hdfc",
        "icici",
        "axisbank",
        "kotak",
        "bitwarden",
        "1password",
        "lastpass",
        "keepass",
        "authy",
        "authenticator"
    )

    // 13–19 digit card numbers separated by optional spaces or dashes
    private val CARD_NUMBER_REGEX = Regex("\\b(?:\\d[ -]*?){13,19}\\b")

    // 4–8 digit OTP / verification codes near OTP-related keywords
    private val OTP_CONTEXT_REGEX = Regex(
        "(?i)\\b(otp|one[-\\s]?time\\s+(?:password|code)|verification\\s+code|security\\s+code|pin|cvv|passcode)\\b([^\\d]{0,18})(\\d{3,8})\\b"
    )

    /** Returns true if automated accessibility actions must refuse to touch [packageName]. */
    fun isBlockedAutomationPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return false
        return BLOCKED_PACKAGE_KEYWORDS.any { pkg.contains(it) }
    }

    /** Redacts card numbers and OTP/PIN/CVV digits from [text]. */
    fun redactSensitiveText(text: String): String {
        if (text.isBlank()) return text
        val withoutOtp = OTP_CONTEXT_REGEX.replace(text) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[REDACTED]"
        }
        return CARD_NUMBER_REGEX.replace(withoutOtp, "[REDACTED_CARD]")
    }

    /**
     * Returns true if [text] looks like it contains a password, OTP, or card
     * number and should NOT be stored in casual conversation memory.
     */
    fun containsSecret(text: String): Boolean {
        if (text.isBlank()) return false
        return CARD_NUMBER_REGEX.containsMatchIn(text) ||
            OTP_CONTEXT_REGEX.containsMatchIn(text) ||
            text.contains(Regex("(?i)\\b(?:my\\s+)?password\\s+is\\b"))
    }
}
