package com.voxyn.overlay

import kotlin.math.abs

data class CutoutMetrics(
    val statusBarHeightPx: Int,
    val cutoutTopPx: Int,
    val cutoutBottomPx: Int,
    val cutoutWidthPx: Int,
    val cutoutCenterOffsetXPx: Int,
    val hasTopCenterCutout: Boolean
)

data class GestureSnapResult(
    val dockState: IslandDockState,
    val targetX: Int,
    val targetY: Int
)

/**
 * Pure-Kotlin geometry and gesture physics for VOXYN's status-bar Dynamic Island:
 * - Aligns cleanly around a top-center camera punch-hole inside the status bar.
 * - Supports flicking/pushing UP to stealth-tuck above gameplay, or LEFT/RIGHT to dock as an edge handle.
 * - Restores cleanly when dragged back to top-center or rotated back from landscape gaming.
 */
object DynamicIslandPhysics {

    fun computeNotchAnchorY(metrics: CutoutMetrics, pillHeightPx: Int, density: Float): Int {
        if (metrics.hasTopCenterCutout && metrics.cutoutBottomPx > metrics.cutoutTopPx) {
            val cutoutCenterY = (metrics.cutoutTopPx + metrics.cutoutBottomPx) / 2
            return (cutoutCenterY - pillHeightPx / 2).coerceAtLeast((2f * density).toInt())
        }
        val statusBar = metrics.statusBarHeightPx.coerceAtLeast(pillHeightPx)
        return ((statusBar - pillHeightPx) / 2).coerceAtLeast((2f * density).toInt())
    }

    fun resolveGestureSnap(
        currentX: Int,
        currentY: Int,
        velocityXPxPerSec: Float,
        velocityYPxPerSec: Float,
        screenWidthPx: Int,
        screenHeightPx: Int,
        pillWidthPx: Int,
        pillHeightPx: Int,
        metrics: CutoutMetrics,
        density: Float
    ): GestureSnapResult {
        val notchY = computeNotchAnchorY(metrics, pillHeightPx, density)
        val notchX = metrics.cutoutCenterOffsetXPx
        val maxHalfX = ((screenWidthPx - pillWidthPx) / 2).coerceAtLeast(0)

        // 1. Push / flick UP -> tuck quietly at top edge (ideal for fullscreen games)
        if (velocityYPxPerSec < -480f || currentY < notchY - (8f * density).toInt()) {
            return GestureSnapResult(
                dockState = IslandDockState.TUCKED_TOP,
                targetX = notchX,
                targetY = (2f * density).toInt()
            )
        }

        // 2. Push / flick LEFT or RIGHT -> dock to screen bezel handle
        val edgeThreshold = (maxHalfX * 0.62f).toInt().coerceAtLeast((48f * density).toInt())
        if (velocityXPxPerSec < -580f || currentX < -edgeThreshold) {
            val clampedY = currentY.coerceIn(
                metrics.statusBarHeightPx.coerceAtLeast(notchY),
                (screenHeightPx - pillHeightPx - (64f * density).toInt()).coerceAtLeast(notchY)
            )
            return GestureSnapResult(
                dockState = IslandDockState.DOCKED_LEFT,
                targetX = -(screenWidthPx / 2),
                targetY = clampedY
            )
        }
        if (velocityXPxPerSec > 580f || currentX > edgeThreshold) {
            val clampedY = currentY.coerceIn(
                metrics.statusBarHeightPx.coerceAtLeast(notchY),
                (screenHeightPx - pillHeightPx - (64f * density).toInt()).coerceAtLeast(notchY)
            )
            return GestureSnapResult(
                dockState = IslandDockState.DOCKED_RIGHT,
                targetX = screenWidthPx / 2,
                targetY = clampedY
            )
        }

        // 3. Released near the top status bar / cutout -> snap magnetically back around the notch
        val notchSnapYLimit = metrics.statusBarHeightPx + (28f * density).toInt()
        val notchSnapXLimit = (72f * density).toInt()
        if (currentY <= notchSnapYLimit && abs(currentX - notchX) <= notchSnapXLimit) {
            return GestureSnapResult(
                dockState = IslandDockState.NOTCH,
                targetX = notchX,
                targetY = notchY
            )
        }

        // 4. Otherwise free-floating pill at dragged location
        val safeMinY = metrics.statusBarHeightPx + (6f * density).toInt()
        val safeMaxY = (screenHeightPx - pillHeightPx - (48f * density).toInt()).coerceAtLeast(safeMinY)
        return GestureSnapResult(
            dockState = IslandDockState.FLOATING,
            targetX = currentX.coerceIn(-maxHalfX, maxHalfX),
            targetY = currentY.coerceIn(safeMinY, safeMaxY)
        )
    }

    fun resolveOrientationDock(
        isLandscape: Boolean,
        autoStealthLandscape: Boolean,
        currentDock: IslandDockState,
        isVoiceActive: Boolean
    ): IslandDockState {
        if (!autoStealthLandscape) return currentDock
        return if (isLandscape) {
            if (!isVoiceActive && (currentDock == IslandDockState.NOTCH || currentDock == IslandDockState.FLOATING)) {
                IslandDockState.TUCKED_TOP
            } else {
                currentDock
            }
        } else {
            if (currentDock == IslandDockState.TUCKED_TOP ||
                currentDock == IslandDockState.DOCKED_LEFT ||
                currentDock == IslandDockState.DOCKED_RIGHT
            ) {
                IslandDockState.NOTCH
            } else {
                currentDock
            }
        }
    }
}
