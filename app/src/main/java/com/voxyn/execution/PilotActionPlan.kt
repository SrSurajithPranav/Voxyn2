package com.voxyn.execution

import com.voxyn.security.SensitiveScreenGuard

/**
 * Multi-step Android automation plan contract inspired by google/artemis (Apache 2.0)
 * and OpenUltron Pilot. Every consequential step requires explicit user approval,
 * and blocked banking/UPI/password packages are refused before execution.
 */
sealed class PilotAction {
    data class TapText(val label: String, val requiresApproval: Boolean = false) : PilotAction()
    data class TypeText(val text: String, val requiresApproval: Boolean = true) : PilotAction()
    data class Scroll(val forward: Boolean = true) : PilotAction()
    object GoBack : PilotAction()
    object GoHome : PilotAction()
    data class WaitMs(val millis: Long) : PilotAction()
    data class RequestApproval(val summary: String) : PilotAction()
    data class Done(val message: String) : PilotAction()
}

sealed class PilotSafetyVerdict {
    object Allowed : PilotSafetyVerdict()
    data class NeedsApproval(val reason: String) : PilotSafetyVerdict()
    data class Blocked(val reason: String) : PilotSafetyVerdict()
}

object PilotSafetyPolicy {

    private val RISKY_TAP_TERMS = listOf(
        "send", "post", "submit", "buy", "pay", "checkout", "order",
        "delete", "remove", "uninstall", "install", "transfer", "confirm"
    )

    fun evaluate(currentPackage: String?, action: PilotAction): PilotSafetyVerdict {
        if (SensitiveScreenGuard.isBlockedAutomationPackage(currentPackage)) {
            return PilotSafetyVerdict.Blocked("Blocked sensitive app: $currentPackage")
        }

        return when (action) {
            is PilotAction.TapText -> {
                val lower = action.label.lowercase()
                if (action.requiresApproval || RISKY_TAP_TERMS.any { lower.contains(it) }) {
                    PilotSafetyVerdict.NeedsApproval("Confirm tapping '${action.label}'")
                } else PilotSafetyVerdict.Allowed
            }
            is PilotAction.TypeText -> {
                if (SensitiveScreenGuard.containsSecret(action.text)) {
                    PilotSafetyVerdict.Blocked("Refusing to type sensitive secret text")
                } else if (action.requiresApproval) {
                    PilotSafetyVerdict.NeedsApproval("Confirm typing text")
                } else PilotSafetyVerdict.Allowed
            }
            is PilotAction.RequestApproval -> PilotSafetyVerdict.NeedsApproval(action.summary)
            else -> PilotSafetyVerdict.Allowed
        }
    }
}
