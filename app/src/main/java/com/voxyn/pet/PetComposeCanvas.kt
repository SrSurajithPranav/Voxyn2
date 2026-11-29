package com.voxyn.pet

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/**
 * Composable pet canvas sharing PetCanvasRenderer for visual consistency across compact and expanded views.
 */
@Composable
fun PetComposeCanvas(
    state: PetPresentationState,
    motion: PetMotionSnapshot,
    expressionOverride: PetExpression? = null,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    onTap: (() -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null
) {
    val renderer = remember { PetCanvasRenderer() }
    val effectiveState = remember(state, expressionOverride) {
        if (expressionOverride != null) state.copy(expression = expressionOverride) else state
    }
    val accessibilityLabel = "${effectiveState.character.displayName}, ${PetDialogueProvider.moodLabelFor(effectiveState.expression)}"

    val pointerModifier = if (interactive) {
        Modifier.pointerInput(Unit) {
            detectTapGestures(
                onTap = { onTap?.invoke() },
                onDoubleTap = { onDoubleTap?.invoke() },
                onLongPress = { onLongPress?.invoke() }
            )
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .semantics { contentDescription = accessibilityLabel }
            .then(pointerModifier)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = (minOf(size.width, size.height) * 0.34f).coerceAtLeast(8f)
            val cx = size.width / 2f
            val cy = size.height * 0.54f
            drawIntoCanvas { canvas ->
                renderer.draw(canvas.nativeCanvas, cx, cy, radius, effectiveState, motion)
            }
        }
    }
}
