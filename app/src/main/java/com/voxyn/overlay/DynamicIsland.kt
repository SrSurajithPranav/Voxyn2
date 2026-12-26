package com.voxyn.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.voxyn.pet.PetBehaviourEngine
import com.voxyn.pet.PetCanvasRenderer
import com.voxyn.pet.PetInteractionType
import com.voxyn.pet.PetMotionSnapshot
import com.voxyn.pet.PetPreferencesRepository
import com.voxyn.pet.PetPresentationState
import com.voxyn.pet.PetSoundEffect
import com.voxyn.pet.PetSoundManager
import com.voxyn.pet.PetStateBridge
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

class DynamicIsland(
    context: Context,
    private val wm: WindowManager,
    private val lp: WindowManager.LayoutParams,
    private var cutoutMetrics: CutoutMetrics,
    private val surfaceStore: IslandSurfaceStore,
    private val todoRepository: IslandTodoRepository,
    private val mediaRepository: IslandMediaRepository,
    private val activityRepository: IslandActivityRepository,
    private val petStateBridge: PetStateBridge,
    private val petPreferencesRepository: PetPreferencesRepository,
    private val petSoundManager: PetSoundManager,
    private val onShortcut: (String) -> Unit
) : FrameLayout(context) {

    private val density = context.resources.displayMetrics.density

    private var currentState: IslandState = IslandState.IDLE
    private var dockState: IslandDockState = IslandDockState.NOTCH
    private var statusText: String = "VOXYN"
    private var isLandscape: Boolean = false

    // Compact geometry (matches status bar / punch-hole cutout height)
    private var notchHeightPx = lp.height.coerceAtLeast((32 * density).toInt())
    private val floatingHeightPx = (38 * density).toInt()
    private val tuckedHeightPx = (8 * density).toInt()
    private val tuckedWidthPx = (56 * density).toInt()
    private val sideDockWidthPx = (24 * density).toInt()
    private val sideDockHeightPx = (50 * density).toInt()

    private var currentWidthPx = lp.width.toFloat().coerceAtLeast(148f * density)
    private var currentHeightPx = lp.height.toFloat().coerceAtLeast(32f * density)
    private var expanded = false
    private var sizeAnimator: ValueAnimator? = null
    private var positionAnimator: ValueAnimator? = null
    private val panel: ComposeView
    private var stateCollection: CoroutineScope? = null
    private var stateCollectionJob: Job? = null

    // Paints — frosted obsidian capsule + hairline border + subtle top sheen
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FA07080C")
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * density
        color = Color.parseColor("#42FFFFFF")
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
        color = Color.parseColor("#26FFFFFF")
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#00E676")
    }
    private val eqPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#00E5FF")
    }
    private val textPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        @Suppress("DEPRECATION")
        val textScale = maxOf(density, context.resources.displayMetrics.scaledDensity)
        textSize = 13.5f * textScale
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        color = Color.parseColor("#F5FFFFFF")
        textAlign = Paint.Align.LEFT
    }
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val orbGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = android.graphics.BlurMaskFilter(4f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val voiceGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = android.graphics.BlurMaskFilter(7f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val pillRect = RectF()
    private val voiceGlowRect = RectF()
    private val eqBarRect = RectF()

    // Pet rendering & compact behaviour
    private val petRenderer = PetCanvasRenderer()
    private val petBehaviour = PetBehaviourEngine()
    private var petState: PetPresentationState = petStateBridge.state.value
    private var petMotion: PetMotionSnapshot = PetMotionSnapshot()
    private var lastPetTickMs: Long = 0L
    private var requestedExpandedTab: Int = 0

    // Animation state
    private var spinnerAngle = 0f
    private var audioLevel = 0f
    private var lastAudioLevelAtMs = 0L
    private var speechActive = false
    private var eqPhase = 0f
    private var restingEyesClosed = false
    private val handler = Handler(Looper.getMainLooper())
    private val animationsAllowed: Boolean
        get() = ValueAnimator.areAnimatorsEnabled() && petState.canAnimate

    private val animationRunnable = object : Runnable {
        override fun run() {
            if (!isShown || expanded || !animationsAllowed) {
                lastPetTickMs = 0L
                return
            }
            val now = android.os.SystemClock.uptimeMillis()
            val deltaMs = if (lastPetTickMs == 0L) 33L else (now - lastPetTickMs).coerceIn(16L, 120L)
            lastPetTickMs = now

            val animateOrb = currentState == IslandState.PROCESSING || currentState == IslandState.PLANNING
            val animateVoice = currentState == IslandState.LISTENING ||
                currentState == IslandState.PARTIAL_TRANSCRIPT ||
                (currentState == IslandState.SPEAKING && speechActive)
            if (animateOrb) spinnerAngle = (spinnerAngle + 6f) % 360f
            if (animateVoice) eqPhase = (eqPhase + 0.24f) % (Math.PI.toFloat() * 2f)

            val reactionExpr = petBehaviour.currentReaction()?.first
            val effectiveExpr = reactionExpr ?: petState.expression
            petMotion = petBehaviour.advance(
                deltaMs = deltaMs,
                baseExpression = effectiveExpr,
                character = petState.character,
                audioLevel = audioLevel,
                isSpeaking = currentState == IslandState.SPEAKING && speechActive,
                canAnimate = animationsAllowed
            )

            invalidate()
            val delay = if (currentState == IslandState.IDLE && reactionExpr == null && !petBehaviour.isYawning() && !animateVoice) 66L else 33L
            handler.postDelayed(this, delay)
        }
    }
    private val blinkOpenRunnable = Runnable {
        restingEyesClosed = false
        invalidate()
        scheduleIdleBlink()
    }
    private val idleBlinkRunnable = Runnable {
        if (canShowRestingMascot()) {
            restingEyesClosed = true
            invalidate()
            handler.postDelayed(blinkOpenRunnable, 120L)
        }
    }

    // Touch, drag & push/flick physics
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownMs = 0L
    private var startLpX = 0
    private var startLpY = 0
    private var isDragging = false
    private var velocityTracker: VelocityTracker? = null
    private var lastTapUpMs = 0L
    private var pendingSingleTapRunnable: Runnable? = null
    private var savedCompactX = lp.x
    private var savedCompactY = lp.y

    private val longPressRunnable = Runnable {
        if (isDragging) return@Runnable
        VoxynLogger.i("DynamicIsland long-pressed — opening companion panel", "OVERLAY")
        pendingSingleTapRunnable?.let(handler::removeCallbacks)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (dockState == IslandDockState.TUCKED_TOP || dockState == IslandDockState.DOCKED_LEFT || dockState == IslandDockState.DOCKED_RIGHT) {
            restoreToNotch()
        }
        requestedExpandedTab = 1
        petSoundManager.play(PetSoundEffect.GENTLE_TAP, petState)
        expand()
    }

    private val overlayLifecycleOwner = OverlayLifecycleOwner()

    init {
        setWillNotDraw(false)
        overlayLifecycleOwner.onCreate()
        setViewTreeLifecycleOwner(overlayLifecycleOwner)
        setViewTreeSavedStateRegistryOwner(overlayLifecycleOwner)
        panel = ComposeView(context).apply {
            visibility = GONE
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                IslandExpandedPanel(
                    store = surfaceStore,
                    todoRepository = todoRepository,
                    mediaRepository = mediaRepository,
                    activityRepository = activityRepository,
                    petStateBridge = petStateBridge,
                    petPreferencesRepository = petPreferencesRepository,
                    petSoundManager = petSoundManager,
                    requestedTab = requestedExpandedTab,
                    onCollapse = ::collapse,
                    onTuckForGames = {
                        collapse()
                        handler.postDelayed({ applyDockState(IslandDockState.TUCKED_TOP, animate = true) }, 220L)
                    },
                    onDockToNotch = {
                        collapse()
                        handler.postDelayed({ restoreToNotch() }, 220L)
                    },
                    onShortcut = onShortcut
                )
            }
        }
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        isClickable = true
        isLongClickable = true
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "VOXYN Dynamic Island"
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(animationRunnable)
        handler.removeCallbacks(idleBlinkRunnable)
        handler.removeCallbacks(blinkOpenRunnable)
        pendingSingleTapRunnable?.let(handler::removeCallbacks)
        velocityTracker?.recycle()
        velocityTracker = null
        sizeAnimator?.cancel()
        positionAnimator?.cancel()
        stateCollectionJob?.cancel()
        stateCollectionJob = null
        stateCollection?.cancel()
        stateCollection = null
        overlayLifecycleOwner.onDestroy()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        overlayLifecycleOwner.onStart()
        super.onAttachedToWindow()
        val collectionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        stateCollection = collectionScope
        stateCollectionJob = collectionScope.launch {
            launch {
                surfaceStore.state.collect { presentation ->
                    renderState(presentation)
                    if (expanded != presentation.expanded) applyExpanded(presentation.expanded)
                    invalidate()
                    scheduleIdleBlink()
                }
            }
            launch {
                petStateBridge.state.collect { nextPet ->
                    petState = nextPet
                    contentDescription = "VOXYN ${nextPet.character.displayName}, ${nextPet.moodLabel}, $statusText"
                    scheduleAnimation()
                    invalidate()
                }
            }
        }
        scheduleAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        scheduleAnimation()
        scheduleIdleBlink()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (expanded && event.action == MotionEvent.ACTION_OUTSIDE) {
            surfaceStore.setExpanded(false)
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    fun onConfigurationUpdated(metrics: CutoutMetrics, isLandscape: Boolean) {
        handler.post {
            this.cutoutMetrics = metrics
            this.isLandscape = isLandscape
            val cutoutH = (metrics.cutoutBottomPx - metrics.cutoutTopPx).coerceAtLeast(0)
            notchHeightPx = if (metrics.hasTopCenterCutout && cutoutH > 0) {
                (cutoutH + (6f * density).toInt()).coerceIn((32f * density).toInt(), (38f * density).toInt())
            } else {
                (34f * density).toInt()
            }
            val voiceBusy = currentState in setOf(
                IslandState.LISTENING, IslandState.PARTIAL_TRANSCRIPT, IslandState.SPEAKING,
                IslandState.PROCESSING, IslandState.PLANNING, IslandState.CONFIRMATION
            )
            val nextDock = DynamicIslandPhysics.resolveOrientationDock(
                isLandscape = isLandscape,
                autoStealthLandscape = surfaceStore.state.value.autoStealthLandscape,
                currentDock = dockState,
                isVoiceActive = voiceBusy
            )
            applyDockState(nextDock, animate = true)
        }
    }

    // ─── Public API ───────────────────────────────────────────────────

    fun renderState(presentation: IslandSurfaceState) {
        handler.post {
            val state = presentation.voiceState
            currentState = state
            restingEyesClosed = false
            val rawStatusText = if (state == IslandState.PARTIAL_TRANSCRIPT) {
                presentation.partialTranscript.ifBlank { presentation.label }
            } else presentation.label
            val maxTextW = if (dockState == IslandDockState.NOTCH && cutoutMetrics.hasTopCenterCutout) {
                screenWidth() * 0.34f
            } else {
                screenWidth() * 0.65f
            }
            statusText = TextUtils.ellipsize(
                rawStatusText,
                textPaint,
                maxTextW.coerceAtLeast(48f * density),
                TextUtils.TruncateAt.END
            ).toString()

            handler.removeCallbacks(animationRunnable)
            handler.removeCallbacks(longPressRunnable)

            when (state) {
                IslandState.STOPPED -> {
                    audioLevel = 0f
                    lastAudioLevelAtMs = 0L
                    textPaint.color = Color.parseColor("#90A4AE")
                    dotPaint.color = Color.parseColor("#546E7A")
                    bgPaint.color = Color.parseColor("#FA07080C")
                    borderPaint.color = Color.parseColor("#33FFFFFF")
                }
                IslandState.IDLE -> {
                    audioLevel = 0f
                    lastAudioLevelAtMs = 0L
                    textPaint.color = Color.parseColor("#E8F7FA")
                    dotPaint.color = Color.parseColor("#00E676")
                    bgPaint.color = Color.parseColor("#FA07080C")
                    borderPaint.color = Color.parseColor("#38FFFFFF")
                }
                IslandState.LISTENING, IslandState.PARTIAL_TRANSCRIPT -> {
                    audioLevel = 0f
                    textPaint.color = Color.WHITE
                    dotPaint.color = Color.parseColor("#00E5FF")
                    eqPaint.color = Color.parseColor("#00E5FF")
                    bgPaint.color = Color.parseColor("#FA060A0E")
                    borderPaint.color = Color.parseColor("#8800E5FF")
                }
                IslandState.PROCESSING, IslandState.PLANNING -> {
                    textPaint.color = Color.parseColor("#FFE082")
                    dotPaint.color = Color.parseColor("#FFAB00")
                    bgPaint.color = Color.parseColor("#FA08080A")
                    borderPaint.color = Color.parseColor("#77FFAB00")
                }
                IslandState.EXECUTING, IslandState.VERIFYING -> {
                    textPaint.color = Color.parseColor("#FFE082")
                    dotPaint.color = Color.parseColor("#FFAB00")
                    bgPaint.color = Color.parseColor("#FA08080A")
                    borderPaint.color = Color.parseColor("#66FFAB00")
                }
                IslandState.SPEAKING -> {
                    textPaint.color = Color.parseColor("#80F3FF")
                    dotPaint.color = Color.parseColor("#00E5FF")
                    eqPaint.color = Color.parseColor("#80DEEA")
                    bgPaint.color = Color.parseColor("#FA060A0E")
                    borderPaint.color = Color.parseColor("#6600E5FF")
                }
                IslandState.RECOVERING, IslandState.CONFIRMATION -> {
                    textPaint.color = Color.WHITE
                    dotPaint.color = Color.parseColor("#FFAB00")
                    bgPaint.color = Color.parseColor("#FA09090D")
                    borderPaint.color = Color.parseColor("#77FFAB00")
                }
                IslandState.SUCCESS -> {
                    textPaint.color = Color.WHITE
                    dotPaint.color = Color.parseColor("#00E676")
                    bgPaint.color = Color.parseColor("#F50A2B1C")
                    borderPaint.color = Color.parseColor("#9900E676")
                }
                IslandState.ERROR -> {
                    textPaint.color = Color.WHITE
                    dotPaint.color = Color.parseColor("#FF5252")
                    bgPaint.color = Color.parseColor("#F52A0B10")
                    borderPaint.color = Color.parseColor("#99FF5252")
                }
            }

            // If a voice state arrives while tucked in portrait, surface politely to NOTCH unless landscape-gaming
            if ((state == IslandState.LISTENING || state == IslandState.CONFIRMATION || state == IslandState.SPEAKING) &&
                !isLandscape && dockState == IslandDockState.TUCKED_TOP
            ) {
                dockState = IslandDockState.NOTCH
                surfaceStore.setDockState(IslandDockState.NOTCH)
                animateToTargetPosition(
                    cutoutMetrics.cutoutCenterOffsetXPx,
                    DynamicIslandPhysics.computeNotchAnchorY(cutoutMetrics, notchHeightPx, density)
                )
            }

            updateCompactSize()
            scheduleAnimation()
            invalidate()
        }
    }

    private fun computeCompactTargetSize(): Pair<Int, Int> {
        return when (dockState) {
            IslandDockState.TUCKED_TOP -> tuckedWidthPx to tuckedHeightPx
            IslandDockState.DOCKED_LEFT, IslandDockState.DOCKED_RIGHT -> sideDockWidthPx to sideDockHeightPx
            IslandDockState.NOTCH, IslandDockState.FLOATING -> {
                val h = if (dockState == IslandDockState.NOTCH) notchHeightPx else floatingHeightPx
                val textW = textPaint.measureText(statusText)
                val showWaveform = currentState == IslandState.LISTENING ||
                    currentState == IslandState.PARTIAL_TRANSCRIPT ||
                    (currentState == IslandState.SPEAKING && speechActive)
                val eqReserve = if (showWaveform) 20f * density else 0f

                val targetW = if (dockState == IslandDockState.NOTCH && cutoutMetrics.hasTopCenterCutout) {
                    val holeGap = cutoutMetrics.cutoutWidthPx.toFloat().coerceIn(24f * density, 40f * density) + 8f * density
                    val leftWing = if (surfaceStore.state.value.minimalNotch && currentState == IslandState.IDLE) 26f * density else 34f * density
                    val rightWing = textW + eqReserve + 18f * density
                    val balancedWing = maxOf(leftWing, rightWing).coerceAtLeast(52f * density)
                    (holeGap + balancedWing * 2f).coerceIn(156f * density, screenWidth() * 0.90f).toInt()
                } else {
                    val iconReserve = 36f * density
                    (iconReserve + textW + eqReserve + 18f * density).coerceIn(132f * density, screenWidth() * 0.86f).toInt()
                }
                targetW to h
            }
        }
    }

    private fun updateCompactSize() {
        if (expanded) return
        val (targetW, targetH) = computeCompactTargetSize()
        if (abs(targetW - currentWidthPx) < 2f && abs(targetH - currentHeightPx) < 2f) return
        animateCompactSize(targetW, targetH)
    }

    private fun animateCompactSize(targetW: Int, targetH: Int) {
        if (expanded) return
        sizeAnimator?.cancel()
        val fromW = currentWidthPx
        val fromH = currentHeightPx
        sizeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 250L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                currentWidthPx = fromW + (targetW - fromW) * f
                currentHeightPx = fromH + (targetH - fromH) * f
                lp.width = currentWidthPx.toInt()
                lp.height = currentHeightPx.toInt()
                updateWindowLayout()
                invalidate()
            }
            start()
        }
    }

    private fun applyDockState(nextDock: IslandDockState, animate: Boolean) {
        dockState = nextDock
        surfaceStore.setDockState(nextDock)
        val (targetW, targetH) = computeCompactTargetSize()
        val targetX: Int
        val targetY: Int
        when (nextDock) {
            IslandDockState.NOTCH -> {
                targetX = cutoutMetrics.cutoutCenterOffsetXPx
                targetY = DynamicIslandPhysics.computeNotchAnchorY(cutoutMetrics, targetH, density)
            }
            IslandDockState.TUCKED_TOP -> {
                targetX = cutoutMetrics.cutoutCenterOffsetXPx
                targetY = (2f * density).toInt()
            }
            IslandDockState.DOCKED_LEFT -> {
                targetX = -(screenWidth().toInt() / 2 - targetW / 2)
                targetY = lp.y.coerceIn(
                    cutoutMetrics.statusBarHeightPx,
                    (screenHeight() - targetH - 64f * density).toInt().coerceAtLeast(cutoutMetrics.statusBarHeightPx)
                )
            }
            IslandDockState.DOCKED_RIGHT -> {
                targetX = (screenWidth().toInt() / 2 - targetW / 2)
                targetY = lp.y.coerceIn(
                    cutoutMetrics.statusBarHeightPx,
                    (screenHeight() - targetH - 64f * density).toInt().coerceAtLeast(cutoutMetrics.statusBarHeightPx)
                )
            }
            IslandDockState.FLOATING -> {
                val maxX = ((screenWidth() - targetW) / 2f).coerceAtLeast(0f).toInt()
                targetX = lp.x.coerceIn(-maxX, maxX)
                targetY = lp.y.coerceAtLeast(cutoutMetrics.statusBarHeightPx + (8f * density).toInt())
            }
        }
        savedCompactX = targetX
        savedCompactY = targetY
        if (animate) {
            animateCompactSize(targetW, targetH)
            animateToTargetPosition(targetX, targetY)
        } else {
            currentWidthPx = targetW.toFloat()
            currentHeightPx = targetH.toFloat()
            lp.width = targetW
            lp.height = targetH
            lp.x = targetX
            lp.y = targetY
            updateWindowLayout()
            invalidate()
        }
    }

    private fun restoreToNotch() {
        applyDockState(IslandDockState.NOTCH, animate = true)
    }

    private fun animateToTargetPosition(targetX: Int, targetY: Int) {
        positionAnimator?.cancel()
        val startX = lp.x
        val startY = lp.y
        positionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = OvershootInterpolator(0.85f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                lp.x = (startX + (targetX - startX) * f).toInt()
                lp.y = (startY + (targetY - startY) * f).toInt()
                updateWindowLayout()
            }
            start()
        }
    }

    private fun toggleExpanded() {
        surfaceStore.setExpanded(!surfaceStore.state.value.expanded)
    }

    private fun expand() {
        surfaceStore.setExpanded(true)
    }

    private fun collapse() {
        surfaceStore.setExpanded(false)
    }

    private fun applyExpanded(expand: Boolean) {
        if (expanded == expand) return
        sizeAnimator?.cancel()
        positionAnimator?.cancel()
        expanded = expand
        if (expand) {
            savedCompactX = lp.x
            savedCompactY = lp.y
            panel.visibility = VISIBLE
            panel.bringToFront()
            val targetWidth = (screenWidth() * 0.92f).coerceAtMost(420f * density).toInt()
            val statusBarH = cutoutMetrics.statusBarHeightPx.coerceAtLeast((28f * density).toInt())
            val targetHeight = (468f * density).toInt().coerceAtMost(
                (resources.displayMetrics.heightPixels - statusBarH - 24f * density).toInt().coerceAtLeast((300f * density).toInt())
            )
            lp.x = 0
            lp.y = statusBarH + (6f * density).toInt()
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            animateExpandSize(targetWidth, targetHeight)
        } else {
            panel.visibility = GONE
            lp.x = savedCompactX
            lp.y = savedCompactY
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            val (targetW, targetH) = computeCompactTargetSize()
            animateExpandSize(targetW, targetH)
            scheduleAnimation()
        }
        updateWindowLayout()
    }

    private fun animateExpandSize(targetWidth: Int, targetHeight: Int) {
        sizeAnimator?.cancel()
        val fromW = width.takeIf { it > 0 } ?: lp.width
        val fromH = height.takeIf { it > 0 } ?: lp.height
        sizeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val w = (fromW + (targetWidth - fromW) * f).toInt()
                val h = (fromH + (targetHeight - fromH) * f).toInt()
                lp.width = w
                lp.height = h
                if (!expanded) {
                    currentWidthPx = w.toFloat()
                    currentHeightPx = h.toFloat()
                }
                updateWindowLayout()
            }
            start()
        }
    }

    private fun updateWindowLayout() {
        try { wm.updateViewLayout(this, lp) } catch (e: Exception) { VoxynLogger.w("Island layout failed: ${e.message}", "OVERLAY") }
    }

    /** Called with RMS levels from the PCM buffers of the active recognizer. */
    fun updateAudioLevel(rmsDb: Float) {
        if (currentState != IslandState.LISTENING && currentState != IslandState.PARTIAL_TRANSCRIPT) return
        val target = ((rmsDb + 55f) / 40f).coerceIn(0f, 1f)
        val now = android.os.SystemClock.uptimeMillis()
        val elapsed = if (lastAudioLevelAtMs == 0L) 32L else (now - lastAudioLevelAtMs).coerceIn(1L, 250L)
        lastAudioLevelAtMs = now
        val timeConstantMs = if (target > audioLevel) 60f else 280f
        val smoothing = 1f - kotlin.math.exp(-elapsed / timeConstantMs)
        audioLevel += (target - audioLevel) * smoothing
        invalidate()
    }

    fun setSpeechActive(active: Boolean) {
        handler.post {
            speechActive = active
            updateCompactSize()
            scheduleAnimation()
            invalidate()
        }
    }

    private fun scheduleAnimation() {
        handler.removeCallbacks(animationRunnable)
        val mascotActive = surfaceStore.state.value.mascotEnabled && !surfaceStore.state.value.minimalNotch
        val shouldAnimate = !expanded && (
            mascotActive ||
                currentState == IslandState.PROCESSING ||
                currentState == IslandState.PLANNING ||
                currentState == IslandState.LISTENING ||
                currentState == IslandState.PARTIAL_TRANSCRIPT ||
                (currentState == IslandState.SPEAKING && speechActive)
            )
        if (isShown && animationsAllowed && shouldAnimate) {
            handler.post(animationRunnable)
        } else {
            lastPetTickMs = 0L
        }
        scheduleIdleBlink()
    }

    private fun canShowRestingMascot(): Boolean = isShown && animationsAllowed &&
        currentState == IslandState.IDLE && surfaceStore.state.value.mascotEnabled &&
        !surfaceStore.state.value.minimalNotch && !expanded

    private fun scheduleIdleBlink() {
        handler.removeCallbacks(idleBlinkRunnable)
        if (canShowRestingMascot()) handler.postDelayed(idleBlinkRunnable, 4_800L)
        if (!canShowRestingMascot()) {
            handler.removeCallbacks(blinkOpenRunnable)
            if (restingEyesClosed) {
                restingEyesClosed = false
                invalidate()
            }
        }
    }

    private fun screenWidth(): Float = context.resources.displayMetrics.widthPixels.toFloat()
    private fun screenHeight(): Float = context.resources.displayMetrics.heightPixels.toFloat()

    // ─── Drawing ──────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (expanded) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h / 2f
        val inset = borderPaint.strokeWidth * 0.5f

        when (dockState) {
            IslandDockState.TUCKED_TOP -> {
                pillRect.set(inset, inset, w - inset, h - inset)
                bgPaint.color = Color.parseColor("#DD0B0E14")
                canvas.drawRoundRect(pillRect, radius, radius, bgPaint)
                canvas.drawRoundRect(pillRect, radius, radius, borderPaint)
                canvas.drawCircle(w * 0.25f, h / 2f, 2f * density, dotPaint)
                return
            }
            IslandDockState.DOCKED_LEFT, IslandDockState.DOCKED_RIGHT -> {
                pillRect.set(inset, inset, w - inset, h - inset)
                canvas.drawRoundRect(pillRect, radius, radius, bgPaint)
                canvas.drawRoundRect(pillRect, radius, radius, borderPaint)
                canvas.drawCircle(w / 2f, h * 0.36f, 3.6f * density, dotPaint)
                // Tiny drag bar indicator
                sheenPaint.color = Color.parseColor("#70FFFFFF")
                canvas.drawLine(w / 2f, h * 0.54f, w / 2f, h * 0.76f, sheenPaint)
                sheenPaint.color = Color.parseColor("#26FFFFFF")
                return
            }
            IslandDockState.NOTCH, IslandDockState.FLOATING -> Unit
        }

        // Main Capsule Background + Border + Specular Top Sheen
        pillRect.set(inset, inset, w - inset, h - inset)
        canvas.drawRoundRect(pillRect, radius, radius, bgPaint)
        canvas.drawRoundRect(pillRect, radius, radius, borderPaint)
        canvas.drawLine(radius, inset + 0.8f * density, w - radius, inset + 0.8f * density, sheenPaint)

        val cy = h / 2f
        val textY = cy - (textPaint.ascent() + textPaint.descent()) / 2f

        if ((currentState == IslandState.LISTENING || currentState == IslandState.PARTIAL_TRANSCRIPT) && audioLevel > 0.04f) {
            val alpha = (audioLevel * 140f).toInt().coerceIn(0, 140)
            voiceGlowPaint.color = Color.argb(alpha, 0, 229, 255)
            val glowWidth = (10f + audioLevel * w * 0.20f).coerceAtMost(w * 0.38f)
            voiceGlowRect.set(w / 2f - glowWidth, h - 3f * density, w / 2f + glowWidth, h + 1.5f * density)
            canvas.drawOval(voiceGlowRect, voiceGlowPaint)
        }

        val showPet = surfaceStore.state.value.mascotEnabled && !surfaceStore.state.value.minimalNotch
        val hasCenterCutout = dockState == IslandDockState.NOTCH && cutoutMetrics.hasTopCenterCutout
        val showWaveform = currentState == IslandState.LISTENING ||
            currentState == IslandState.PARTIAL_TRANSCRIPT ||
            (currentState == IslandState.SPEAKING && speechActive)

        if (hasCenterCutout) {
            // Dual-wing OxygenOS Live Alert layout straddling the center camera punch-hole
            val holeHalf = (cutoutMetrics.cutoutWidthPx / 2f).coerceIn(12f * density, 20f * density) + 4f * density
            val leftWingRight = (w / 2f - holeHalf).coerceAtLeast(24f * density)
            val rightWingLeft = (w / 2f + holeHalf).coerceAtMost(w - 24f * density)

            // Left Wing: Pet or State Orb
            val leftCx = (leftWingRight / 2f).coerceIn(h * 0.48f, leftWingRight - 8f * density)
            drawLeadingGlyph(canvas, leftCx, cy, h, showPet)

            // Right Wing: Text + optional live audio equalizer bars
            val eqReserve = if (showWaveform) 20f * density else 0f
            val availableTextW = (w - rightWingLeft - eqReserve - 10f * density).coerceAtLeast(20f)
            val clipped = TextUtils.ellipsize(statusText, textPaint, availableTextW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(clipped, rightWingLeft + 2f * density, textY, textPaint)
            if (showWaveform) {
                drawEqualizerBars(canvas, w - 12f * density, cy, h * 0.50f)
            }
        } else {
            // Free-floating or no-cutout layout: [Leading Glyph] [Status] [Waveform]
            val glyphCx = h * 0.54f
            drawLeadingGlyph(canvas, glyphCx, cy, h, showPet)
            val textStartX = glyphCx + h * 0.46f
            val eqReserve = if (showWaveform) 22f * density else 0f
            val availableW = (w - textStartX - eqReserve - 10f * density).coerceAtLeast(16f)
            val clipped = TextUtils.ellipsize(statusText, textPaint, availableW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(clipped, textStartX, textY, textPaint)
            if (showWaveform) {
                drawEqualizerBars(canvas, w - 13f * density, cy, h * 0.50f)
            }
        }
    }

    private fun drawLeadingGlyph(canvas: Canvas, cx: Float, cy: Float, pillH: Float, showPet: Boolean) {
        if (showPet) {
            val petRadius = (pillH * 0.34f).coerceIn(9.5f * density, 13f * density)
            val reactionOverride = petBehaviour.currentReaction()?.first
            val effectivePetState = if (reactionOverride != null) petState.copy(expression = reactionOverride) else petState
            petRenderer.draw(canvas, cx, cy, petRadius, effectivePetState, petMotion)
            return
        }

        when (currentState) {
            IslandState.PROCESSING, IslandState.PLANNING -> {
                val orbitR = 5.2f * density
                val baseAngle = Math.toRadians(spinnerAngle.toDouble())
                for (i in 0..2) {
                    val angle = baseAngle + i * (Math.PI * 2.0 / 3.0)
                    val x = cx + kotlin.math.cos(angle).toFloat() * orbitR
                    val y = cy + sin(angle).toFloat() * orbitR
                    orbPaint.color = ORB_COLORS[i]
                    orbGlowPaint.color = Color.argb(90, Color.red(ORB_COLORS[i]), Color.green(ORB_COLORS[i]), Color.blue(ORB_COLORS[i]))
                    canvas.drawCircle(x, y, 2.0f * density, orbGlowPaint)
                    canvas.drawCircle(x, y, 1.3f * density, orbPaint)
                }
                orbPaint.color = ORB_CORE_COLOR
                canvas.drawCircle(cx, cy, 1.9f * density, orbPaint)
            }
            else -> {
                val pulse = if (currentState == IslandState.LISTENING || currentState == IslandState.PARTIAL_TRANSCRIPT) {
                    audioLevel * 2.5f * density
                } else 0f
                canvas.drawCircle(cx, cy, 4.2f * density + pulse, dotPaint)
            }
        }
    }

    private fun drawEqualizerBars(canvas: Canvas, rightEdgeX: Float, cy: Float, maxH: Float) {
        val barW = 2.1f * density
        val gap = 1.6f * density
        val totalBars = 4
        val startX = rightEdgeX - (totalBars * barW + (totalBars - 1) * gap)
        val levelBoost = (0.28f + audioLevel * 0.72f).coerceIn(0.28f, 1f)
        for (i in 0 until totalBars) {
            val wave = (0.35f + 0.65f * abs(sin(eqPhase + i * 0.9f))) * levelBoost
            val barH = (maxH * wave).coerceAtLeast(3.5f * density)
            val x = startX + i * (barW + gap)
            eqBarRect.set(x, cy - barH / 2f, x + barW, cy + barH / 2f)
            canvas.drawRoundRect(eqBarRect, barW / 2f, barW / 2f, eqPaint)
        }
    }

    private companion object {
        val ORB_COLORS = intArrayOf(
            Color.rgb(255, 171, 0),
            Color.rgb(255, 224, 130),
            Color.rgb(255, 243, 205)
        )
        val ORB_CORE_COLOR = Color.rgb(255, 209, 128)
    }

    // ─── Touch & Pushable Gesture Physics ─────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (expanded) return true
        val touchSlopPx = 14f * density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                positionAnimator?.cancel()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                touchDownX = event.rawX
                touchDownY = event.rawY
                touchDownMs = System.currentTimeMillis()
                startLpX = lp.x
                startLpY = lp.y
                isDragging = false
                handler.postDelayed(longPressRunnable, 550L)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.rawX - touchDownX
                val dy = event.rawY - touchDownY
                if (!isDragging && (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
                    isDragging = true
                    handler.removeCallbacks(longPressRunnable)
                    pendingSingleTapRunnable?.let(handler::removeCallbacks)
                }
                if (isDragging) {
                    val maxX = (screenWidth() / 2f).toInt()
                    val minY = (2f * density).toInt()
                    val maxY = (screenHeight() - currentHeightPx - 48f * density).toInt().coerceAtLeast(minY)
                    lp.x = (startLpX + dx.toInt()).coerceIn(-maxX, maxX)
                    lp.y = (startLpY + dy.toInt()).coerceIn(minY, maxY)
                    updateWindowLayout()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val vy = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                if (isDragging) {
                    isDragging = false
                    val snap = DynamicIslandPhysics.resolveGestureSnap(
                        currentX = lp.x,
                        currentY = lp.y,
                        velocityXPxPerSec = vx,
                        velocityYPxPerSec = vy,
                        screenWidthPx = screenWidth().toInt(),
                        screenHeightPx = screenHeight().toInt(),
                        pillWidthPx = currentWidthPx.toInt(),
                        pillHeightPx = currentHeightPx.toInt(),
                        metrics = cutoutMetrics,
                        density = density
                    )
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (snap.dockState == IslandDockState.FLOATING) {
                        dockState = IslandDockState.FLOATING
                        surfaceStore.setDockState(IslandDockState.FLOATING)
                        savedCompactX = snap.targetX
                        savedCompactY = snap.targetY
                        updateCompactSize()
                        animateToTargetPosition(snap.targetX, snap.targetY)
                    } else {
                        if (snap.dockState == IslandDockState.DOCKED_LEFT || snap.dockState == IslandDockState.DOCKED_RIGHT) {
                            lp.y = snap.targetY
                        }
                        applyDockState(snap.dockState, animate = true)
                    }
                    return true
                }

                val dt = System.currentTimeMillis() - touchDownMs
                val dx = abs(event.rawX - touchDownX)
                val dy = abs(event.rawY - touchDownY)
                if (dt < 550L && dx < touchSlopPx && dy < touchSlopPx) {
                    // Tapping a tucked/edge-docked handle pops the Dynamic Island right back to the notch!
                    if (dockState == IslandDockState.TUCKED_TOP ||
                        dockState == IslandDockState.DOCKED_LEFT ||
                        dockState == IslandDockState.DOCKED_RIGHT
                    ) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        restoreToNotch()
                        return true
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastTapUpMs < 250L) {
                        pendingSingleTapRunnable?.let(handler::removeCallbacks)
                        lastTapUpMs = 0L
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        petBehaviour.triggerInteraction(PetInteractionType.DOUBLE_TAP, petState.character, context)
                        petSoundManager.play(PetSoundEffect.HAPPY_REACTION, petState)
                        scheduleAnimation()
                        invalidate()
                    } else {
                        lastTapUpMs = now
                        pendingSingleTapRunnable?.let(handler::removeCallbacks)
                        val r = Runnable {
                            requestedExpandedTab = 0
                            performClick()
                        }
                        pendingSingleTapRunnable = r
                        handler.postDelayed(r, 250L)
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                velocityTracker?.recycle()
                velocityTracker = null
                isDragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        toggleExpanded()
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (expanded && event.action == KeyEvent.ACTION_UP && event.keyCode == KeyEvent.KEYCODE_BACK) {
            collapse()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

        fun onCreate() {
            savedStateController.performRestore(null)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }

        fun onStart() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun onDestroy() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
    }
}
