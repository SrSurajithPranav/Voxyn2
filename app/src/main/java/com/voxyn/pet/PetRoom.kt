package com.voxyn.pet

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.sin

/**
 * Optional miniature cosy habitat behind the pet in expanded view.
 * Reacts subtly to time of day, charging state, music playback, and rain theme.
 * Animations pause automatically when not visible or when reduce-motion is enabled.
 */
@Composable
fun PetRoomScene(
    state: PetPresentationState,
    motion: PetMotionSnapshot,
    modifier: Modifier = Modifier
) {
    val room = state.roomTheme
    val wallTop = Color(room.wallTopArgb)
    val wallBottom = Color(room.wallBottomArgb)
    val floorColor = Color(room.floorArgb)
    val accent = Color(room.accentArgb)

    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val floorY = h * 0.74f

            // Wall gradient
            drawRect(
                brush = Brush.verticalGradient(listOf(wallTop, wallBottom)),
                size = Size(w, floorY)
            )
            // Cosy floor
            drawRect(
                color = floorColor,
                topLeft = Offset(0f, floorY),
                size = Size(w, h - floorY)
            )

            // Window with day/night sky
            val winW = w * 0.28f
            val winH = h * 0.42f
            val winX = w * 0.08f
            val winY = h * 0.12f
            val skyColors = when (state.timeOfDay) {
                PetTimeOfDay.MORNING -> listOf(Color(0xFF3E6B9C), Color(0xFFF4A261))
                PetTimeOfDay.DAY -> listOf(Color(0xFF2B6CB0), Color(0xFF81E6D9))
                PetTimeOfDay.EVENING -> listOf(Color(0xFF2D1E4F), Color(0xFFE76F51))
                PetTimeOfDay.NIGHT -> listOf(Color(0xFF090D1C), Color(0xFF1A254B))
            }
            drawRoundRect(
                brush = Brush.verticalGradient(skyColors, startY = winY, endY = winY + winH),
                topLeft = Offset(winX, winY),
                size = Size(winW, winH),
                cornerRadius = CornerRadius(14f, 14f)
            )
            // Sun or Moon
            if (state.timeOfDay == PetTimeOfDay.NIGHT || state.timeOfDay == PetTimeOfDay.EVENING) {
                drawCircle(
                    color = Color(0xFFFFF3B0),
                    radius = winW * 0.13f,
                    center = Offset(winX + winW * 0.72f, winY + winH * 0.28f)
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.75f),
                    radius = 2f,
                    center = Offset(winX + winW * 0.25f, winY + winH * 0.24f)
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.6f),
                    radius = 1.6f,
                    center = Offset(winX + winW * 0.45f, winY + winH * 0.46f)
                )
            } else {
                drawCircle(
                    color = Color(0xFFFFD166),
                    radius = winW * 0.15f,
                    center = Offset(winX + winW * 0.72f, winY + winH * 0.28f)
                )
            }

            // Subtle rain streaks if Rainy Window theme is selected
            if (room.hasRainOption) {
                val shift = if (state.canAnimate) motion.sparklePhase * 18f else 0f
                for (i in 0..3) {
                    val rx = winX + winW * (0.18f + i * 0.21f)
                    val ry = winY + ((i * 19f + shift) % (winH * 0.75f))
                    drawLine(
                        color = Color(0x8890CAF9),
                        start = Offset(rx, ry),
                        end = Offset(rx - 3f, ry + 10f),
                        strokeWidth = 1.8f,
                        cap = StrokeCap.Round
                    )
                }
            }

            // Window frame
            drawRoundRect(
                color = Color(0xFF2D3E50),
                topLeft = Offset(winX, winY),
                size = Size(winW, winH),
                cornerRadius = CornerRadius(14f, 14f),
                style = Stroke(width = 4f)
            )

            // Cosy cushion / bed on the floor
            val cushionW = w * 0.34f
            val cushionH = h * 0.12f
            drawRoundRect(
                color = accent.copy(alpha = 0.28f),
                topLeft = Offset(w * 0.5f - cushionW / 2f, floorY - cushionH * 0.25f),
                size = Size(cushionW, cushionH),
                cornerRadius = CornerRadius(cushionH / 2f, cushionH / 2f)
            )

            // Small potted plant on the right
            val potX = w * 0.80f
            val potY = floorY - h * 0.09f
            val potW = w * 0.08f
            val potH = h * 0.10f
            drawRoundRect(
                color = Color(0xFFBC6C25),
                topLeft = Offset(potX, potY),
                size = Size(potW, potH),
                cornerRadius = CornerRadius(6f, 6f)
            )
            val sway = if (state.canAnimate) sin(motion.breathPhase) * 3f else 0f
            val leafPath = Path().apply {
                moveTo(potX + potW * 0.5f, potY)
                quadraticBezierTo(potX - potW * 0.2f + sway, potY - potH * 0.8f, potX + potW * 0.35f + sway, potY - potH * 1.1f)
                quadraticBezierTo(potX + potW * 0.65f, potY - potH * 0.5f, potX + potW * 0.5f, potY)
            }
            drawPath(leafPath, color = Color(0xFF66BB6A))

            // Ambient lamp / charging glow
            val lampX = w * 0.84f
            val lampY = h * 0.28f
            val lampAlpha = if (state.isCharging) 0.42f else 0.18f
            drawCircle(
                color = accent.copy(alpha = lampAlpha),
                radius = w * 0.11f,
                center = Offset(lampX, lampY)
            )
            drawCircle(
                color = Color(0xFFFFE082),
                radius = w * 0.025f,
                center = Offset(lampX, lampY)
            )

            // Floating music notes if music is playing
            if (state.isMusicPlaying) {
                val noteY = h * 0.24f + (if (state.canAnimate) sin(motion.breathPhase * 2f) * 6f else 0f)
                drawCircle(
                    color = accent,
                    radius = 4.5f,
                    center = Offset(w * 0.66f, noteY)
                )
                drawLine(
                    color = accent,
                    start = Offset(w * 0.66f + 4f, noteY),
                    end = Offset(w * 0.66f + 4f, noteY - 14f),
                    strokeWidth = 2.5f
                )
            }
        }
    }
}
