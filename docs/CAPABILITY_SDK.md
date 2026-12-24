# VOXYN Capability SDK Guide

This guide explains how to extend VOXYN with a new action **without modifying the frozen 10-stage pipeline**:

```
INPUT → PERCEPTION → INTENT → CONFIDENCE → RISK → DECISION → PLAN → EXECUTE → VERIFY → LEARN
```

---

## 1. Implement `Capability`

Every capability lives under `com.voxyn.execution.capabilities` and implements `Capability`:

```kotlin
package com.voxyn.execution.capabilities

import com.voxyn.core.ActionStep
import com.voxyn.core.PhaseResult
import com.voxyn.core.VerificationOutcome
import com.voxyn.execution.Capability
import com.voxyn.execution.CapabilityRisk

class NotesCapability : Capability {
    override val id: String = "notes"
    override val supportedActions: Set<String> = setOf("CREATE_NOTE")
    override val riskLevel: CapabilityRisk = CapabilityRisk.LOW
    override val requiredPermissions: Set<String> = emptySet()
    override val requiresNetwork: Boolean = false

    override suspend fun execute(step: ActionStep): PhaseResult<String> {
        val text = step.params["text"]?.trim().orEmpty()
        if (text.isEmpty()) return PhaseResult.Failure("Note text is missing", canFallback = false)
        // Perform the action here
        return PhaseResult.Success("Saved note: $text")
    }

    override suspend fun verify(step: ActionStep, executionResult: String): VerificationOutcome =
        if (executionResult.startsWith("Saved note:")) VerificationOutcome.Success
        else VerificationOutcome.Unverified
}
```

### Rules
1. **Honest verification**: Return `VerificationOutcome.Unverified` whenever launching an external Activity or intent handoff doesn't prove completion.
2. **Consequential actions**: Set `riskLevel = CapabilityRisk.HIGH` for messaging, calls, payments, or destructive changes. Outgoing message content must pass `MessageGrounding.isOwnWords(message, rawPrompt)`.
3. **Logging**: Use `VoxynLogger` exclusively (never `println`, never log API keys or private message text).
4. **Distribution safety**: Gate direct SMS/background-storage behaviors behind `BuildConfig.DIRECT_SMS_ALLOWED` / `BuildConfig.PLAY_SAFE_DISTRIBUTION` so both `powerUser` and `playSafe` flavors build cleanly.

---

## 2. Register in Koin (`AppModule.kt`)

```kotlin
single { NotesCapability() }
```

And add `get<NotesCapability>()` to the `CapabilityRegistry(listOf(...))` block.

---

## 3. Route Intents

Add deterministic phrase matching in `IntentRouter` (keeps latency `<5ms` without calling an LLM). Verified successful resolutions can also be cached automatically via `LearnedCommandStore`.

---

## 4. Write a Unit Test

Add a JVM test under `app/src/test/java/com/voxyn/execution/` covering:
- Supported actions & missing parameter handling
- Honest `verify()` outcomes
- Failure `canFallback` flags

Run tests for both distribution flavors:

```bash
./gradlew testPowerUserDebugUnitTest testPlaySafeDebugUnitTest --no-daemon
```
