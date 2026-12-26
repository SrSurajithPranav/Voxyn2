package com.voxyn.pet

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.sin

/**
 * Zero-allocation-per-frame Android Canvas renderer for compact Dynamic Island and AppWidget bitmaps.
 * Renders Voxi, Pip, and Nori with squash-and-stretch, expressive eyes, mouth, ears, arms, and accessories.
 */
class PetCanvasRenderer {

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(72, 255, 255, 255)
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val earPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val innerEarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val eyeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val catchlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val cheekPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val mouthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val mouthFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tonguePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF758F")
    }
    private val accessoryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val accessoryStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(54, 0, 0, 0)
    }

    private val bodyPath = Path()
    private val earPath = Path()
    private val mouthPath = Path()
    private val tempRect = RectF()

    private var cachedThemeId: String? = null
    private var cachedRadius: Float = -1f
    private var cachedShader: LinearGradient? = null

    fun draw(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        state: PetPresentationState,
        motion: PetMotionSnapshot
    ) {
        if (radius <= 0f) return
        val theme = state.theme
        val expr = state.expression

        // Subtle ambient aura for listening / celebrating / charging
        if (expr == PetExpression.LISTENING_ATTENTIVE || expr == PetExpression.CELEBRATING || expr == PetExpression.CHARGING) {
            val pulse = 1f + motion.audioLevel * 0.28f
            glowPaint.color = Color.argb(if (expr == PetExpression.CELEBRATING) 85 else 56, Color.red(theme.accentArgb), Color.green(theme.accentArgb), Color.blue(theme.accentArgb))
            canvas.drawCircle(cx, cy, radius * 1.30f * pulse, glowPaint)
        }

        // Soft ground shadow (skip at ultra-tiny notch sizes so pill looks clean)
        if (radius >= 14f) {
            tempRect.set(cx - radius * 0.68f, cy + radius * 0.80f, cx + radius * 0.68f, cy + radius * 1.02f)
            canvas.drawOval(tempRect, shadowPaint)
        }

        canvas.save()
        val yOffset = motion.bounceY * radius * 0.30f
        canvas.translate(cx, cy + yOffset)
        canvas.rotate(motion.tiltDeg)
        canvas.scale(motion.squashX, motion.squashY)

        // Update cached body shader only when theme or radius changes
        if (cachedThemeId != theme.id || kotlin.math.abs(cachedRadius - radius) > 0.5f || cachedShader == null) {
            cachedThemeId = theme.id
            cachedRadius = radius
            cachedShader = LinearGradient(
                0f, -radius, 0f, radius,
                intArrayOf(theme.bodyTopArgb, theme.bodyMidArgb, theme.bodyBottomArgb),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            bodyPaint.shader = cachedShader
        }

        // 1. Ears / Sprouts behind body
        drawEars(canvas, radius, state.character.earStyle, theme, motion.earPerk)

        // 2. Soft plump cloud-spirit body
        val bw = radius * 0.96f
        val bh = radius * 0.88f
        bodyPath.reset()
        bodyPath.moveTo(0f, -bh)
        bodyPath.cubicTo(bw * 0.78f, -bh, bw, -bh * 0.32f, bw * 0.94f, bh * 0.35f)
        bodyPath.cubicTo(bw * 0.88f, bh * 0.88f, bw * 0.42f, bh, 0f, bh * 0.96f)
        bodyPath.cubicTo(-bw * 0.42f, bh, -bw * 0.88f, bh * 0.88f, -bw * 0.94f, bh * 0.35f)
        bodyPath.cubicTo(-bw, -bh * 0.32f, -bw * 0.78f, -bh, 0f, -bh)
        bodyPath.close()

        canvas.drawPath(bodyPath, bodyPaint)

        // Specular plush crown highlight
        tempRect.set(-bw * 0.54f, -bh * 0.82f, bw * 0.42f, -bh * 0.30f)
        canvas.drawOval(tempRect, highlightPaint)

        rimPaint.color = Color.argb(195, Color.red(theme.rimArgb), Color.green(theme.rimArgb), Color.blue(theme.rimArgb))
        rimPaint.strokeWidth = (radius * 0.08f).coerceAtLeast(0.8f)
        canvas.drawPath(bodyPath, rimPaint)

        // 3. Tiny arms
        drawArms(canvas, radius, theme, motion.armWave, expr)

        // 4. Rosy cheeks
        val cheekAlpha = when (expr) {
            PetExpression.POKE_HAPPY, PetExpression.CELEBRATING, PetExpression.DOUBLE_TAP_PLAYFUL -> 190
            PetExpression.CONCERNED -> 65
            else -> 125
        }
        cheekPaint.color = Color.argb(cheekAlpha, Color.red(theme.cheekArgb), Color.green(theme.cheekArgb), Color.blue(theme.cheekArgb))
        canvas.drawOval(-radius * 0.58f, radius * 0.05f, -radius * 0.31f, radius * 0.23f, cheekPaint)
        canvas.drawOval(radius * 0.31f, radius * 0.05f, radius * 0.58f, radius * 0.23f, cheekPaint)

        // 5. Eyes
        drawEyes(canvas, radius, theme, expr, motion)

        // 6. Mouth
        drawMouth(canvas, radius, theme, expr, motion)

        // 7. Accessories (compact-safe)
        drawAccessories(canvas, radius, state.equippedAccessories, theme)

        canvas.restore()

        // Sparkles outside body transform
        if (expr == PetExpression.CELEBRATING || expr == PetExpression.DOUBLE_TAP_PLAYFUL ||
            state.equippedAccessories[AccessorySlot.AURA] == PetAccessoryId.SPARKLE_HALO
        ) {
            drawSparkles(canvas, cx, cy, radius, theme.accentArgb, motion.sparklePhase)
        }
    }

    private fun drawEars(
        canvas: Canvas,
        r: Float,
        style: PetEarStyle,
        theme: PetColorTheme,
        perk: Float
    ) {
        earPaint.color = theme.bodyMidArgb
        innerEarPaint.color = Color.argb(145, Color.red(theme.rimArgb), Color.green(theme.rimArgb), Color.blue(theme.rimArgb))
        val lift = (perk - 0.5f) * r * 0.22f
        val spread = r * (0.48f + (1f - perk) * 0.14f)
        for (sign in intArrayOf(-1, 1)) {
            earPath.reset()
            when (style) {
                PetEarStyle.CLOUD_SPROUT -> {
                    earPath.moveTo(sign * r * 0.26f, -r * 0.72f)
                    earPath.cubicTo(
                        sign * (spread + r * 0.20f), -r * (1.18f + perk * 0.18f) - lift,
                        sign * (spread + r * 0.32f), -r * 0.62f,
                        sign * r * 0.68f, -r * 0.42f
                    )
                    earPath.close()
                    canvas.drawPath(earPath, earPaint)
                    canvas.drawCircle(sign * (spread + r * 0.08f), -r * (0.86f + perk * 0.08f) - lift * 0.5f, r * 0.11f, innerEarPaint)
                }
                PetEarStyle.ASTRO_TUFT -> {
                    earPath.moveTo(sign * r * 0.22f, -r * 0.74f)
                    earPath.lineTo(sign * (spread + r * 0.24f), -r * (1.28f + perk * 0.22f) - lift)
                    earPath.lineTo(sign * r * 0.74f, -r * 0.36f)
                    earPath.close()
                    canvas.drawPath(earPath, earPaint)

                    earPath.reset()
                    earPath.moveTo(sign * r * 0.32f, -r * 0.72f)
                    earPath.lineTo(sign * (spread + r * 0.16f), -r * (1.12f + perk * 0.16f) - lift)
                    earPath.lineTo(sign * r * 0.62f, -r * 0.48f)
                    earPath.close()
                    canvas.drawPath(earPath, innerEarPaint)
                }
                PetEarStyle.LEAF_BUD -> {
                    earPath.moveTo(sign * r * 0.18f, -r * 0.78f)
                    earPath.cubicTo(
                        sign * r * 0.22f, -r * (1.30f + perk * 0.14f),
                        sign * (spread + r * 0.30f), -r * 1.05f,
                        sign * r * 0.54f, -r * 0.64f
                    )
                    earPath.close()
                    canvas.drawPath(earPath, earPaint)
                    mouthPaint.color = theme.rimArgb
                    mouthPaint.strokeWidth = (r * 0.055f).coerceAtLeast(0.7f)
                    canvas.drawLine(
                        sign * r * 0.26f, -r * 0.76f,
                        sign * (spread * 0.85f + r * 0.12f), -r * (1.06f + perk * 0.08f),
                        mouthPaint
                    )
                }
            }
        }
    }

    private fun drawArms(
        canvas: Canvas,
        r: Float,
        theme: PetColorTheme,
        armWave: Float,
        expr: PetExpression
    ) {
        earPaint.color = theme.bodyBottomArgb
        val leftY = r * 0.28f - armWave * r * 0.24f
        val rightY = r * 0.28f + (if (expr == PetExpression.POKE_HAPPY) -armWave else armWave) * r * 0.24f
        canvas.drawCircle(-r * 0.92f, leftY, r * 0.18f, earPaint)
        canvas.drawCircle(r * 0.92f, rightY, r * 0.18f, earPaint)
    }

    private fun drawEyes(
        canvas: Canvas,
        r: Float,
        theme: PetColorTheme,
        expr: PetExpression,
        motion: PetMotionSnapshot
    ) {
        eyePaint.color = theme.eyeArgb
        val eyeY = -r * 0.10f + motion.lookY * r * 0.10f
        val eyeSpacing = r * 0.34f
        val eyeR = r * (if (expr == PetExpression.LISTENING_ATTENTIVE || expr == PetExpression.POKE_SURPRISED) 0.18f else 0.158f)
        val gazeX = motion.lookX * r * 0.08f

        if (expr == PetExpression.CELEBRATING || expr == PetExpression.POKE_HAPPY || expr == PetExpression.DOUBLE_TAP_PLAYFUL) {
            // Happy ^ ^ arcs
            mouthPaint.color = theme.eyeArgb
            mouthPaint.strokeWidth = (r * 0.115f).coerceAtLeast(1.3f)
            for (sign in intArrayOf(-1, 1)) {
                val ex = sign * eyeSpacing
                mouthPath.reset()
                mouthPath.moveTo(ex - eyeR, eyeY + eyeR * 0.25f)
                mouthPath.quadTo(ex, eyeY - eyeR * 0.92f, ex + eyeR, eyeY + eyeR * 0.25f)
                canvas.drawPath(mouthPath, mouthPaint)
            }
            return
        }

        if (motion.blinkAmount > 0.7f || expr == PetExpression.PAUSED_SLEEPING) {
            // Closed resting curved lids
            mouthPaint.color = theme.eyeArgb
            mouthPaint.strokeWidth = (r * 0.10f).coerceAtLeast(1.1f)
            for (sign in intArrayOf(-1, 1)) {
                val ex = sign * eyeSpacing
                mouthPath.reset()
                mouthPath.moveTo(ex - eyeR, eyeY)
                mouthPath.quadTo(ex, eyeY + eyeR * 0.48f, ex + eyeR, eyeY)
                canvas.drawPath(mouthPath, mouthPaint)
            }
            return
        }

        val scaleY = (1f - motion.blinkAmount * 0.75f).coerceIn(0.22f, 1f)
        eyeRingPaint.color = Color.argb(120, Color.red(theme.accentArgb), Color.green(theme.accentArgb), Color.blue(theme.accentArgb))
        eyeRingPaint.strokeWidth = (r * 0.045f).coerceAtLeast(0.6f)
        for (sign in intArrayOf(-1, 1)) {
            val ex = sign * eyeSpacing + gazeX
            tempRect.set(ex - eyeR, eyeY - eyeR * scaleY, ex + eyeR, eyeY + eyeR * scaleY)
            canvas.drawOval(tempRect, eyePaint)
            if (r >= 10f) {
                canvas.drawOval(tempRect, eyeRingPaint)
            }
            if (scaleY > 0.45f && r >= 5f) {
                canvas.drawCircle(ex - eyeR * 0.30f, eyeY - eyeR * 0.32f * scaleY, eyeR * 0.34f, catchlightPaint)
                if (r >= 10f) {
                    canvas.drawCircle(ex + eyeR * 0.34f, eyeY + eyeR * 0.28f * scaleY, eyeR * 0.15f, catchlightPaint)
                }
            }
        }

        // Concerned brow slant
        if (expr == PetExpression.CONCERNED || expr == PetExpression.LOW_BATTERY) {
            mouthPaint.color = theme.eyeArgb
            mouthPaint.strokeWidth = (r * 0.08f).coerceAtLeast(1f)
            canvas.drawLine(-eyeSpacing - eyeR, eyeY - eyeR * 1.2f, -eyeSpacing + eyeR * 0.7f, eyeY - eyeR * 1.55f, mouthPaint)
            canvas.drawLine(eyeSpacing - eyeR * 0.7f, eyeY - eyeR * 1.55f, eyeSpacing + eyeR, eyeY - eyeR * 1.2f, mouthPaint)
        }
    }

    private fun drawMouth(
        canvas: Canvas,
        r: Float,
        theme: PetColorTheme,
        expr: PetExpression,
        motion: PetMotionSnapshot
    ) {
        val my = r * 0.22f
        val mw = r * 0.20f
        mouthPaint.color = theme.eyeArgb
        mouthPaint.strokeWidth = (r * 0.09f).coerceAtLeast(1f)
        mouthFillPaint.color = theme.eyeArgb

        if (motion.mouthOpen > 0.08f) {
            val openH = r * (0.08f + motion.mouthOpen * 0.16f)
            tempRect.set(-mw * 0.88f, my - openH * 0.4f, mw * 0.88f, my + openH)
            canvas.drawOval(tempRect, mouthFillPaint)
            if (motion.mouthOpen > 0.35f && r >= 10f) {
                tempRect.set(-mw * 0.46f, my + openH * 0.15f, mw * 0.46f, my + openH * 0.88f)
                canvas.drawOval(tempRect, tonguePaint)
            }
            return
        }

        mouthPath.reset()
        when (expr) {
            PetExpression.CONCERNED, PetExpression.LOW_BATTERY -> {
                mouthPath.moveTo(-mw, my + r * 0.08f)
                mouthPath.quadTo(0f, my - r * 0.08f, mw, my + r * 0.08f)
                canvas.drawPath(mouthPath, mouthPaint)
            }
            PetExpression.THINKING, PetExpression.CONFIRMING -> {
                canvas.drawCircle(0f, my + r * 0.03f, r * 0.055f, mouthFillPaint)
            }
            PetExpression.PAUSED_SLEEPING, PetExpression.IDLE_SLEEPY -> {
                canvas.drawLine(-mw * 0.55f, my + r * 0.02f, mw * 0.55f, my + r * 0.02f, mouthPaint)
            }
            else -> {
                mouthPath.moveTo(-mw, my)
                mouthPath.quadTo(0f, my + r * 0.15f, mw, my)
                canvas.drawPath(mouthPath, mouthPaint)
            }
        }
    }

    private fun drawAccessories(
        canvas: Canvas,
        r: Float,
        equipped: Map<AccessorySlot, PetAccessoryId>,
        theme: PetColorTheme
    ) {
        equipped[AccessorySlot.GLASSES]?.let { glasses ->
            accessoryStrokePaint.color = if (glasses == PetAccessoryId.SHADES_COOL) Color.BLACK else Color.parseColor("#E0F7FA")
            accessoryStrokePaint.strokeWidth = (r * 0.08f).coerceAtLeast(1f)
            val eyeY = -r * 0.10f
            val eyeSpacing = r * 0.34f
            val gr = r * 0.21f
            if (glasses == PetAccessoryId.SHADES_COOL) {
                accessoryPaint.color = Color.argb(215, 18, 22, 32)
                tempRect.set(-eyeSpacing - gr, eyeY - gr * 0.72f, -eyeSpacing + gr, eyeY + gr * 0.72f)
                canvas.drawRoundRect(tempRect, gr * 0.35f, gr * 0.35f, accessoryPaint)
                tempRect.set(eyeSpacing - gr, eyeY - gr * 0.72f, eyeSpacing + gr, eyeY + gr * 0.72f)
                canvas.drawRoundRect(tempRect, gr * 0.35f, gr * 0.35f, accessoryPaint)
            } else {
                canvas.drawCircle(-eyeSpacing, eyeY, gr, accessoryStrokePaint)
                canvas.drawCircle(eyeSpacing, eyeY, gr, accessoryStrokePaint)
            }
            canvas.drawLine(-eyeSpacing + gr, eyeY, eyeSpacing - gr, eyeY, accessoryStrokePaint)
        }

        equipped[AccessorySlot.HAT]?.let { hat ->
            when (hat) {
                PetAccessoryId.CROWN_STAR -> {
                    accessoryPaint.color = Color.parseColor("#FFD54F")
                    earPath.reset()
                    earPath.moveTo(-r * 0.36f, -r * 0.80f)
                    earPath.lineTo(-r * 0.42f, -r * 1.15f)
                    earPath.lineTo(-r * 0.14f, -r * 0.94f)
                    earPath.lineTo(0f, -r * 1.24f)
                    earPath.lineTo(r * 0.14f, -r * 0.94f)
                    earPath.lineTo(r * 0.42f, -r * 1.15f)
                    earPath.lineTo(r * 0.36f, -r * 0.80f)
                    earPath.close()
                    canvas.drawPath(earPath, accessoryPaint)
                }
                PetAccessoryId.BEANIE_COZY -> {
                    accessoryPaint.color = Color.parseColor("#FF7043")
                    tempRect.set(-r * 0.56f, -r * 1.12f, r * 0.56f, -r * 0.66f)
                    canvas.drawArc(tempRect, 180f, 180f, true, accessoryPaint)
                    canvas.drawCircle(0f, -r * 1.15f, r * 0.13f, accessoryPaint)
                }
                PetAccessoryId.CAP_CYAN -> {
                    accessoryPaint.color = Color.parseColor("#29B6F6")
                    tempRect.set(-r * 0.55f, -r * 1.10f, r * 0.55f, -r * 0.68f)
                    canvas.drawArc(tempRect, 180f, 180f, true, accessoryPaint)
                    tempRect.set(-r * 0.25f, -r * 0.84f, r * 0.78f, -r * 0.68f)
                    canvas.drawRoundRect(tempRect, r * 0.08f, r * 0.08f, accessoryPaint)
                }
                PetAccessoryId.HEADPHONES -> {
                    accessoryStrokePaint.color = theme.accentArgb
                    accessoryStrokePaint.strokeWidth = (r * 0.12f).coerceAtLeast(1.4f)
                    tempRect.set(-r * 0.98f, -r * 0.98f, r * 0.98f, r * 0.4f)
                    canvas.drawArc(tempRect, 195f, 150f, false, accessoryStrokePaint)
                    accessoryPaint.color = Color.parseColor("#263238")
                    tempRect.set(-r * 1.08f, -r * 0.34f, -r * 0.82f, r * 0.14f)
                    canvas.drawRoundRect(tempRect, r * 0.12f, r * 0.12f, accessoryPaint)
                    tempRect.set(r * 0.82f, -r * 0.34f, r * 1.08f, r * 0.14f)
                    canvas.drawRoundRect(tempRect, r * 0.12f, r * 0.12f, accessoryPaint)
                }
                else -> Unit
            }
        }

        equipped[AccessorySlot.SCARF]?.let { scarf ->
            when (scarf) {
                PetAccessoryId.SCARF_WARM -> {
                    accessoryPaint.color = Color.parseColor("#EF5350")
                    tempRect.set(-r * 0.62f, r * 0.52f, r * 0.62f, r * 0.78f)
                    canvas.drawRoundRect(tempRect, r * 0.12f, r * 0.12f, accessoryPaint)
                    tempRect.set(r * 0.16f, r * 0.64f, r * 0.42f, r * 1.02f)
                    canvas.drawRoundRect(tempRect, r * 0.1f, r * 0.1f, accessoryPaint)
                }
                PetAccessoryId.BOWTIE_MINT -> {
                    accessoryPaint.color = Color.parseColor("#64FFDA")
                    earPath.reset()
                    earPath.moveTo(0f, r * 0.64f)
                    earPath.lineTo(-r * 0.28f, r * 0.50f)
                    earPath.lineTo(-r * 0.28f, r * 0.78f)
                    earPath.close()
                    earPath.moveTo(0f, r * 0.64f)
                    earPath.lineTo(r * 0.28f, r * 0.50f)
                    earPath.lineTo(r * 0.28f, r * 0.78f)
                    earPath.close()
                    canvas.drawPath(earPath, accessoryPaint)
                }
                else -> Unit
            }
        }

        if (equipped[AccessorySlot.AURA] == PetAccessoryId.SPROUT_FLOWER) {
            accessoryPaint.color = Color.parseColor("#FFEB3B")
            canvas.drawCircle(r * 0.52f, -r * 0.76f, r * 0.14f, accessoryPaint)
            accessoryPaint.color = Color.WHITE
            canvas.drawCircle(r * 0.52f, -r * 0.76f, r * 0.06f, accessoryPaint)
        }
    }

    private fun drawSparkles(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        accentArgb: Int,
        phase: Float
    ) {
        accessoryPaint.color = accentArgb
        for (i in 0..2) {
            val angle = phase * Math.PI.toFloat() * 2f + i * (Math.PI.toFloat() * 2f / 3f)
            val sx = cx + cos(angle) * r * 1.25f
            val sy = cy + sin(angle) * r * 1.05f - r * 0.2f
            canvas.drawCircle(sx, sy, (r * 0.09f).coerceAtLeast(1.2f), accessoryPaint)
        }
    }
}
