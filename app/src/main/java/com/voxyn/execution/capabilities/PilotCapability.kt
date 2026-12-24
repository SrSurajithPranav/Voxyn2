package com.voxyn.execution.capabilities

import com.voxyn.core.ActionStep
import com.voxyn.core.PhaseResult
import com.voxyn.core.VerificationOutcome
import com.voxyn.execution.Capability
import com.voxyn.execution.CapabilityRisk
import com.voxyn.execution.PilotAgentEngine

/**
 * Capability exposing VOXYN's autonomous multi-step [PilotAgentEngine] through
 * the frozen 10-stage pipeline.
 */
class PilotCapability(
    private val pilotAgent: PilotAgentEngine
) : Capability {

    override val id: String = "pilot"

    override val supportedActions: Set<String> = setOf("PILOT_GOAL", "STOP_PILOT")

    override val riskLevel: CapabilityRisk = CapabilityRisk.MEDIUM

    override val requiredPermissions: Set<String> = emptySet()

    override val requiresNetwork: Boolean = false

    override suspend fun execute(step: ActionStep): PhaseResult<String> = when (step.actionType) {
        "STOP_PILOT" -> {
            pilotAgent.cancel()
            PhaseResult.Success("Pilot stopped.")
        }
        "PILOT_GOAL" -> {
            val goal = step.params["goal"] ?: step.params["query"].orEmpty()
            pilotAgent.runGoal(goal)
        }
        else -> PhaseResult.Failure("Unsupported pilot action: ${step.actionType}", canFallback = false)
    }

    override suspend fun verify(step: ActionStep, executionResult: String): VerificationOutcome =
        if (step.actionType == "STOP_PILOT") VerificationOutcome.Success
        else VerificationOutcome.Unverified
}
