package com.voxyn.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class DynamicIslandPhysicsTest {

    private val cutoutMetrics = CutoutMetrics(
        statusBarHeightPx = 110,
        cutoutTopPx = 24,
        cutoutBottomPx = 92,
        cutoutWidthPx = 80,
        cutoutCenterOffsetXPx = 0,
        hasTopCenterCutout = true
    )

    @Test
    fun `notch anchor centers pill around punch hole inside status bar`() {
        val y = DynamicIslandPhysics.computeNotchAnchorY(cutoutMetrics, pillHeightPx = 96, density = 3f)
        // Cutout center Y = (24 + 92)/2 = 58 -> 58 - 48 = 10
        assertEquals(10, y)
    }

    @Test
    fun `flicking up tucks island into top game stealth bar`() {
        val snap = DynamicIslandPhysics.resolveGestureSnap(
            currentX = 0,
            currentY = 40,
            velocityXPxPerSec = 0f,
            velocityYPxPerSec = -700f,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            pillWidthPx = 540,
            pillHeightPx = 96,
            metrics = cutoutMetrics,
            density = 3f
        )
        assertEquals(IslandDockState.TUCKED_TOP, snap.dockState)
    }

    @Test
    fun `flicking left or right docks island to bezel edge handle`() {
        val left = DynamicIslandPhysics.resolveGestureSnap(
            currentX = -100,
            currentY = 400,
            velocityXPxPerSec = -800f,
            velocityYPxPerSec = 0f,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            pillWidthPx = 540,
            pillHeightPx = 96,
            metrics = cutoutMetrics,
            density = 3f
        )
        assertEquals(IslandDockState.DOCKED_LEFT, left.dockState)

        val right = DynamicIslandPhysics.resolveGestureSnap(
            currentX = 100,
            currentY = 400,
            velocityXPxPerSec = 800f,
            velocityYPxPerSec = 0f,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            pillWidthPx = 540,
            pillHeightPx = 96,
            metrics = cutoutMetrics,
            density = 3f
        )
        assertEquals(IslandDockState.DOCKED_RIGHT, right.dockState)
    }

    @Test
    fun `releasing near top center snaps magnetically back to notch`() {
        val snap = DynamicIslandPhysics.resolveGestureSnap(
            currentX = 18,
            currentY = 95,
            velocityXPxPerSec = 10f,
            velocityYPxPerSec = -20f,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            pillWidthPx = 540,
            pillHeightPx = 96,
            metrics = cutoutMetrics,
            density = 3f
        )
        assertEquals(IslandDockState.NOTCH, snap.dockState)
        assertEquals(10, snap.targetY)
    }

    @Test
    fun `landscape gaming auto-tucks idle notch and restores in portrait`() {
        val tucked = DynamicIslandPhysics.resolveOrientationDock(
            isLandscape = true,
            autoStealthLandscape = true,
            currentDock = IslandDockState.NOTCH,
            isVoiceActive = false
        )
        assertEquals(IslandDockState.TUCKED_TOP, tucked)

        val restored = DynamicIslandPhysics.resolveOrientationDock(
            isLandscape = false,
            autoStealthLandscape = true,
            currentDock = tucked,
            isVoiceActive = false
        )
        assertEquals(IslandDockState.NOTCH, restored)
    }
}
