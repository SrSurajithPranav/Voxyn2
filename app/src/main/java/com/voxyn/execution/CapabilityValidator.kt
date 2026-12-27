package com.voxyn.execution

/**
 * Validates registered [Capability] implementations against rules documented in
 * `docs/CAPABILITY_SDK.md` (naming conventions, non-empty actions, risk labels).
 */
data class CapabilityValidationReport(
    val validatedCount: Int,
    val warnings: List<String> = emptyList(),
    val errors: List<String> = emptyList()
) {
    val isHealthy: Boolean get() = errors.isEmpty()
}

object CapabilityValidator {

    private val ID_REGEX = Regex("^[a-z][a-z0-9_]{1,31}$")
    private val ACTION_REGEX = Regex("^[A-Z][A-Z0-9_]{1,63}$")
    private val HIGH_RISK_KEYWORDS = setOf("PAY", "TRANSFER", "DELETE", "RESET", "SEND", "CALL", "PILOT")

    fun validate(capability: Capability): Pair<List<String>, List<String>> {
        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()

        if (!ID_REGEX.matches(capability.id)) {
            errors.add("Capability id '${capability.id}' must match ${ID_REGEX.pattern}")
        }
        if (capability.supportedActions.isEmpty()) {
            errors.add("Capability '${capability.id}' declares zero actions")
        }
        for (action in capability.supportedActions) {
            if (!ACTION_REGEX.matches(action)) {
                errors.add("Action '$action' on '${capability.id}' must match ${ACTION_REGEX.pattern}")
            }
            if (capability.riskLevel == CapabilityRisk.LOW &&
                HIGH_RISK_KEYWORDS.any { action.contains(it) } &&
                !action.startsWith("READ_") &&
                !action.startsWith("SEND_CURRENT_")
            ) {
                warnings.add("Action '$action' on '${capability.id}' has LOW risk despite sensitive keyword")
            }
        }
        return warnings to errors
    }

    fun validateAll(capabilities: Collection<Capability>): CapabilityValidationReport {
        val seenIds = mutableSetOf<String>()
        val seenActions = mutableMapOf<String, String>()
        val allWarnings = mutableListOf<String>()
        val allErrors = mutableListOf<String>()

        for (cap in capabilities) {
            if (!seenIds.add(cap.id)) {
                allErrors.add("Duplicate capability id '${cap.id}'")
            }
            val (w, e) = validate(cap)
            allWarnings.addAll(w)
            allErrors.addAll(e)

            for (action in cap.supportedActions) {
                val previous = seenActions.put(action, cap.id)
                if (previous != null) {
                    allErrors.add("Action '$action' registered by both '$previous' and '${cap.id}'")
                }
            }
        }
        return CapabilityValidationReport(
            validatedCount = capabilities.size,
            warnings = allWarnings,
            errors = allErrors
        )
    }
}
