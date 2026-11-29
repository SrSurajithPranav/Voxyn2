package com.voxyn.pet

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext

/**
 * Lifecycle- and visibility-aware animation controller for Compose pet views.
 * Automatically pauses when not visible or when reduce-motion / animations-off is active.
 */
class PetAnimationController(
    seed: Long = System.currentTimeMillis()
) {
    private val engine = PetBehaviourEngine(seed)

    var motion by mutableStateOf(PetMotionSnapshot())
        private set

    var activeExpressionOverride by mutableStateOf<PetExpression?>(null)
        private set

    var activeBubbleOverride by mutableStateOf<String?>(null)
        private set

    fun onTap(character: PetCharacterDefinition, context: Context? = null): PetExpression {
        val expr = engine.triggerInteraction(PetInteractionType.TAP, character, context)
        syncOverrides()
        return expr
    }

    fun onDoubleTap(character: PetCharacterDefinition, context: Context? = null): PetExpression {
        val expr = engine.triggerInteraction(PetInteractionType.DOUBLE_TAP, character, context)
        syncOverrides()
        return expr
    }

    fun step(deltaMs: Long, state: PetPresentationState) {
        motion = engine.advance(
            deltaMs = deltaMs,
            baseExpression = state.expression,
            character = state.character,
            audioLevel = state.audioLevel,
            isSpeaking = state.isSpeaking,
            canAnimate = state.canAnimate
        )
        syncOverrides(state)
    }

    private fun syncOverrides(state: PetPresentationState? = null) {
        val reaction = engine.currentReaction()
        if (reaction != null) {
            activeExpressionOverride = reaction.first
            activeBubbleOverride = reaction.second
        } else if (engine.isYawning()) {
            activeExpressionOverride = PetExpression.YAWNING
            activeBubbleOverride = state?.let {
                PetDialogueProvider.bubbleFor(PetExpression.YAWNING, it.character)
            }
        } else {
            activeExpressionOverride = null
            activeBubbleOverride = null
        }
    }
}

@Composable
fun rememberPetAnimationController(
    state: PetPresentationState,
    visible: Boolean = true
): PetAnimationController {
    val controller = remember { PetAnimationController() }
    val context = LocalContext.current

    LaunchedEffect(visible, state.canAnimate, state.expression, state.character.id) {
        if (!visible || !state.canAnimate) {
            controller.step(0L, state)
            return@LaunchedEffect
        }
        var lastNanos = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val deltaMs = ((now - lastNanos) / 1_000_000L).coerceIn(1L, 100L)
            lastNanos = now
            controller.step(deltaMs, state)
        }
    }
    // Keep context referenced cleanly if needed for future resource hooks
    @Suppress("UNUSED_EXPRESSION")
    context
    return controller
}
