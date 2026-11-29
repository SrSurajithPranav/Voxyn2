package com.voxyn.pet

import android.content.Context
import com.voxyn.R
import kotlin.random.Random

/**
 * Context-aware, non-spammy companion micro-messages.
 * Uses Android string resources when a Context is available for localization readiness,
 * with clean English fallbacks for pure unit tests.
 */
object PetDialogueProvider {
    fun bubbleFor(
        expression: PetExpression,
        character: PetCharacterDefinition,
        context: Context? = null,
        hasFailedReason: Boolean = false
    ): String? = when (expression) {
        PetExpression.LISTENING_ATTENTIVE -> str(context, R.string.pet_bubble_listening, "I'm listening.")
        PetExpression.THINKING -> str(context, R.string.pet_bubble_thinking, "One sec...")
        PetExpression.EXECUTING -> str(context, R.string.pet_bubble_executing, "On it!")
        PetExpression.CELEBRATING -> str(context, R.string.pet_bubble_success, "Done!")
        PetExpression.CONCERNED -> if (hasFailedReason) {
            str(context, R.string.pet_bubble_error, "Oops, that didn't work.")
        } else {
            str(context, R.string.pet_bubble_error_soft, "Let's try that again.")
        }
        PetExpression.RECOVERING -> str(context, R.string.pet_bubble_recovering, "Catching my breath...")
        PetExpression.CONFIRMING -> str(context, R.string.pet_bubble_confirm, "Just checking!")
        PetExpression.PAUSED_SLEEPING -> str(context, R.string.pet_bubble_paused, "Resting...")
        PetExpression.POKE_SURPRISED -> str(context, R.string.pet_bubble_poke, "Hey!")
        PetExpression.POKE_HAPPY -> str(context, R.string.pet_bubble_happy, "Need anything?")
        PetExpression.DOUBLE_TAP_PLAYFUL -> str(context, R.string.pet_bubble_playful, "Let's go!")
        PetExpression.TIMER_ALERT -> str(context, R.string.pet_bubble_timer, "Time's up!")
        PetExpression.YAWNING -> "Yawn..."
        PetExpression.CHARGING -> if (character.id == PetCharacterId.PIP) "Powering up!" else "Cozy charge."
        PetExpression.LOW_BATTERY -> "Getting low on energy..."
        PetExpression.MUSIC_VIBING -> null
        PetExpression.SPEAKING,
        PetExpression.IDLE_CALM,
        PetExpression.IDLE_SLEEPY -> null
    }

    fun moodLabelFor(expression: PetExpression): String = when (expression) {
        PetExpression.IDLE_CALM -> "Calm"
        PetExpression.IDLE_SLEEPY -> "Sleepy"
        PetExpression.YAWNING -> "Yawning"
        PetExpression.LISTENING_ATTENTIVE -> "Listening"
        PetExpression.THINKING -> "Thinking"
        PetExpression.EXECUTING -> "Working"
        PetExpression.SPEAKING -> "Speaking"
        PetExpression.CELEBRATING -> "Happy"
        PetExpression.CONCERNED -> "Concerned"
        PetExpression.RECOVERING -> "Recovering"
        PetExpression.CONFIRMING -> "Checking"
        PetExpression.PAUSED_SLEEPING -> "Paused"
        PetExpression.CHARGING -> "Charging"
        PetExpression.LOW_BATTERY -> "Low battery"
        PetExpression.MUSIC_VIBING -> "Vibing"
        PetExpression.TIMER_ALERT -> "Reminder due"
        PetExpression.POKE_SURPRISED -> "Surprised"
        PetExpression.POKE_HAPPY -> "Playful"
        PetExpression.DOUBLE_TAP_PLAYFUL -> "Excited"
    }

    private fun str(context: Context?, resId: Int, fallback: String): String =
        if (context != null) runCatching { context.getString(resId) }.getOrDefault(fallback) else fallback
}

enum class PetInteractionType {
    TAP,
    DOUBLE_TAP
}

/**
 * Deterministic, testable behaviour engine for idle micro-animations and touch reactions.
 * Never triggers assistant commands or touches microphone services.
 */
class PetBehaviourEngine(
    seed: Long = System.currentTimeMillis()
) {
    private val random = Random(seed)

    private var elapsedMs: Long = 0L
    private var idleDurationMs: Long = 0L
    private var nextBlinkAtMs: Long = 2800L
    private var blinkRemainingMs: Long = 0L

    private var lookTargetX: Float = 0f
    private var lookTargetY: Float = 0f
    private var currentLookX: Float = 0f
    private var currentLookY: Float = 0f
    private var nextLookShiftAtMs: Long = 3500L

    private var activeReaction: PetExpression? = null
    private var reactionRemainingMs: Long = 0L
    private var reactionBubble: String? = null
    private var yawnRemainingMs: Long = 0L
    private var nextYawnEligibleAtMs: Long = 28_000L

    fun triggerInteraction(
        type: PetInteractionType,
        character: PetCharacterDefinition,
        context: Context? = null
    ): PetExpression {
        val reaction = when (type) {
            PetInteractionType.TAP -> {
                if (random.nextFloat() < character.defaultPersonality.playfulness) {
                    PetExpression.POKE_HAPPY
                } else {
                    PetExpression.POKE_SURPRISED
                }
            }
            PetInteractionType.DOUBLE_TAP -> PetExpression.DOUBLE_TAP_PLAYFUL
        }
        activeReaction = reaction
        reactionRemainingMs = if (type == PetInteractionType.DOUBLE_TAP) 1600L else 1200L
        reactionBubble = PetDialogueProvider.bubbleFor(reaction, character, context)
        idleDurationMs = 0L
        return reaction
    }

    fun currentReaction(): Pair<PetExpression, String?>? =
        activeReaction?.takeIf { reactionRemainingMs > 0L }?.let { it to reactionBubble }

    fun isYawning(): Boolean = yawnRemainingMs > 0L

    fun resetIdleTimer() {
        idleDurationMs = 0L
    }

    fun advance(
        deltaMs: Long,
        baseExpression: PetExpression,
        character: PetCharacterDefinition,
        audioLevel: Float,
        isSpeaking: Boolean,
        canAnimate: Boolean
    ): PetMotionSnapshot {
        val dt = deltaMs.coerceIn(0L, 250L)
        elapsedMs += dt

        if (reactionRemainingMs > 0L) {
            reactionRemainingMs = (reactionRemainingMs - dt).coerceAtLeast(0L)
            if (reactionRemainingMs == 0L) {
                activeReaction = null
                reactionBubble = null
            }
        }

        if (yawnRemainingMs > 0L) {
            yawnRemainingMs = (yawnRemainingMs - dt).coerceAtLeast(0L)
        }

        val isIdleLike = baseExpression == PetExpression.IDLE_CALM ||
            baseExpression == PetExpression.IDLE_SLEEPY ||
            baseExpression == PetExpression.CHARGING

        if (isIdleLike && activeReaction == null) {
            idleDurationMs += dt
        } else {
            idleDurationMs = 0L
        }

        if (!canAnimate) {
            return PetMotionSnapshot(
                blinkAmount = if (baseExpression == PetExpression.PAUSED_SLEEPING) 1f else 0f,
                mouthOpen = if (isSpeaking) 0.35f else 0f,
                earPerk = when (baseExpression) {
                    PetExpression.LISTENING_ATTENTIVE -> 1f
                    PetExpression.CONCERNED, PetExpression.PAUSED_SLEEPING -> 0.15f
                    else -> 0.55f
                },
                audioLevel = audioLevel
            )
        }

        val tuning = character.animationTuning

        // Natural randomized blinking
        if (blinkRemainingMs > 0L) {
            blinkRemainingMs = (blinkRemainingMs - dt).coerceAtLeast(0L)
        } else if (elapsedMs >= nextBlinkAtMs) {
            blinkRemainingMs = 140L
            val span = (tuning.maxBlinkIntervalMs - tuning.minBlinkIntervalMs).coerceAtLeast(400L)
            nextBlinkAtMs = elapsedMs + tuning.minBlinkIntervalMs + random.nextLong(span)
        }

        // Occasional idle gaze shift (left/right/center)
        if (elapsedMs >= nextLookShiftAtMs) {
            if (isIdleLike && random.nextFloat() < tuning.idleLookChance) {
                lookTargetX = (random.nextFloat() * 2f - 1f) * 0.75f
                lookTargetY = (random.nextFloat() * 2f - 1f) * 0.25f
            } else {
                lookTargetX = 0f
                lookTargetY = 0f
            }
            nextLookShiftAtMs = elapsedMs + 2200L + random.nextLong(2800L)
        }

        // Occasional sleepy yawn after prolonged idle
        if (isIdleLike &&
            idleDurationMs > tuning.sleepyAfterIdleMs &&
            elapsedMs >= nextYawnEligibleAtMs &&
            yawnRemainingMs == 0L &&
            activeReaction == null
        ) {
            if (random.nextFloat() < 0.35f + character.defaultPersonality.sleepiness * 0.4f) {
                yawnRemainingMs = 1500L
            }
            nextYawnEligibleAtMs = elapsedMs + 24_000L
        }

        // Smooth gaze interpolation
        val lerpFactor = (dt / 180f).coerceIn(0.05f, 1f)
        currentLookX += (lookTargetX - currentLookX) * lerpFactor
        currentLookY += (lookTargetY - currentLookY) * lerpFactor

        val effectiveExpr = activeReaction ?: if (yawnRemainingMs > 0L) PetExpression.YAWNING else baseExpression
        val breathCycle = tuning.breathCycleMs.coerceAtLeast(1000L).toFloat()
        val breathPhase = ((elapsedMs % breathCycle.toLong()) / breathCycle) * (Math.PI.toFloat() * 2f)
        val breathSin = kotlin.math.sin(breathPhase)

        val blinkAmount = when {
            effectiveExpr == PetExpression.PAUSED_SLEEPING -> 1f
            effectiveExpr == PetExpression.IDLE_SLEEPY -> 0.55f
            effectiveExpr == PetExpression.YAWNING -> 0.75f
            effectiveExpr == PetExpression.POKE_HAPPY || effectiveExpr == PetExpression.CELEBRATING -> 0f
            blinkRemainingMs > 0L -> 1f
            else -> 0f
        }

        val mouthOpen = when {
            isSpeaking -> (0.25f + 0.65f * kotlin.math.abs(kotlin.math.sin(elapsedMs * 0.015f)) + audioLevel * 0.25f).coerceIn(0f, 1f)
            effectiveExpr == PetExpression.YAWNING -> 0.72f
            effectiveExpr == PetExpression.POKE_SURPRISED -> 0.65f
            effectiveExpr == PetExpression.CELEBRATING || effectiveExpr == PetExpression.DOUBLE_TAP_PLAYFUL -> 0.45f
            else -> 0f
        }

        var squashX = 1f + breathSin * tuning.breathAmplitude * 0.5f
        var squashY = 1f - breathSin * tuning.breathAmplitude * 0.5f
        var bounceY = breathSin * 0.12f
        var tiltDeg = 0f
        var earPerk = 0.55f
        var armWave = 0f

        when (effectiveExpr) {
            PetExpression.LISTENING_ATTENTIVE -> {
                earPerk = 0.92f + audioLevel * 0.08f
                tiltDeg = 4f
                squashY = 1.03f + audioLevel * 0.04f
                squashX = 0.98f
                currentLookX = 0f
                currentLookY = -0.1f
            }
            PetExpression.THINKING -> {
                tiltDeg = kotlin.math.sin(elapsedMs * 0.003f) * 7f
                currentLookX = kotlin.math.sin(elapsedMs * 0.0022f) * 0.65f
                currentLookY = -0.35f
                earPerk = 0.65f
            }
            PetExpression.EXECUTING -> {
                bounceY = kotlin.math.sin(elapsedMs * 0.01f) * 0.22f
                earPerk = 0.85f
                armWave = kotlin.math.sin(elapsedMs * 0.016f) * 0.7f
            }
            PetExpression.CELEBRATING, PetExpression.DOUBLE_TAP_PLAYFUL -> {
                val jump = kotlin.math.abs(kotlin.math.sin(elapsedMs * 0.011f)) * tuning.bounceSpringScale
                bounceY = -jump * 0.65f
                squashX = 1.06f - jump * 0.12f
                squashY = 0.94f + jump * 0.14f
                armWave = kotlin.math.sin(elapsedMs * 0.02f)
                earPerk = 1f
            }
            PetExpression.POKE_SURPRISED -> {
                squashX = 0.90f
                squashY = 1.12f
                bounceY = -0.35f
                earPerk = 1f
            }
            PetExpression.POKE_HAPPY -> {
                squashX = 1.08f
                squashY = 0.92f
                tiltDeg = kotlin.math.sin(elapsedMs * 0.014f) * 6f
                armWave = 0.6f
                earPerk = 0.9f
            }
            PetExpression.CONCERNED, PetExpression.LOW_BATTERY -> {
                earPerk = 0.15f
                tiltDeg = -5f
                squashY = 0.96f
                squashX = 1.04f
            }
            PetExpression.MUSIC_VIBING -> {
                val beat = kotlin.math.sin(elapsedMs * 0.008f)
                bounceY = beat * 0.18f
                tiltDeg = kotlin.math.sin(elapsedMs * 0.004f) * 6f
                armWave = beat * 0.45f
                earPerk = 0.75f
            }
            PetExpression.PAUSED_SLEEPING, PetExpression.IDLE_SLEEPY -> {
                earPerk = 0.2f
                squashY = 0.94f + breathSin * 0.03f
                squashX = 1.05f - breathSin * 0.02f
            }
            else -> Unit
        }

        return PetMotionSnapshot(
            breathPhase = breathPhase,
            blinkAmount = blinkAmount,
            lookX = currentLookX.coerceIn(-1f, 1f),
            lookY = currentLookY.coerceIn(-1f, 1f),
            mouthOpen = mouthOpen,
            bounceY = bounceY,
            squashX = squashX,
            squashY = squashY,
            tiltDeg = tiltDeg,
            earPerk = earPerk.coerceIn(0f, 1f),
            armWave = armWave.coerceIn(-1f, 1f),
            audioLevel = audioLevel,
            sparklePhase = ((elapsedMs % 1200L) / 1200f)
        )
    }
}
