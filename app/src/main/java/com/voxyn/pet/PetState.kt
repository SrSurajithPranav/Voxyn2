package com.voxyn.pet

import com.voxyn.overlay.IslandState

/**
 * Expressive states of the VOXYN companion.
 * Pipeline states always take visual priority over ambient/idle states.
 */
enum class PetExpression {
    IDLE_CALM,
    IDLE_SLEEPY,
    YAWNING,
    LISTENING_ATTENTIVE,
    THINKING,
    EXECUTING,
    SPEAKING,
    CELEBRATING,
    CONCERNED,
    RECOVERING,
    CONFIRMING,
    PAUSED_SLEEPING,
    CHARGING,
    LOW_BATTERY,
    MUSIC_VIBING,
    TIMER_ALERT,
    POKE_SURPRISED,
    POKE_HAPPY,
    DOUBLE_TAP_PLAYFUL
}

enum class PetTimeOfDay {
    MORNING,
    DAY,
    EVENING,
    NIGHT
}

/**
 * Deterministic motion parameters consumed by both Android Canvas and Compose Canvas renderers.
 */
data class PetMotionSnapshot(
    val breathPhase: Float = 0f,
    val blinkAmount: Float = 0f,       // 0f = open, 1f = closed
    val lookX: Float = 0f,             // -1f..1f
    val lookY: Float = 0f,             // -1f..1f
    val mouthOpen: Float = 0f,         // 0f..1f (only > 0 when speaking/yawning/surprised)
    val bounceY: Float = 0f,           // normalized vertical offset (-1f..1f)
    val squashX: Float = 1f,           // horizontal scale
    val squashY: Float = 1f,           // vertical scale
    val tiltDeg: Float = 0f,           // head/body tilt in degrees
    val earPerk: Float = 0.5f,         // 0f drooped .. 1f perked
    val armWave: Float = 0f,           // -1f..1f
    val audioLevel: Float = 0f,        // 0f..1f real mic/TTS level
    val sparklePhase: Float = 0f       // 0f..1f for celebration/playful particles
)

/**
 * Single immutable presentation model for the companion across compact island, expanded panel, room, and widget.
 */
data class PetPresentationState(
    val character: PetCharacterDefinition = PetCharacters.VOXI,
    val expression: PetExpression = PetExpression.IDLE_CALM,
    val islandState: IslandState = IslandState.IDLE,
    val moodLabel: String = "Calm",
    val bubbleText: String? = null,
    val theme: PetColorTheme = PetCharacters.VOXI.defaultTheme,
    val equippedAccessories: Map<AccessorySlot, PetAccessoryId> = emptyMap(),
    val roomTheme: PetRoomTheme = PetRoomCatalog.COZY_STUDY,
    val timeOfDay: PetTimeOfDay = PetTimeOfDay.DAY,
    val isListening: Boolean = false,
    val isSpeaking: Boolean = false,
    val audioLevel: Float = 0f,
    val isCharging: Boolean = false,
    val batteryPercent: Int? = null,
    val isLowBattery: Boolean = false,
    val isMusicPlaying: Boolean = false,
    val musicTitle: String? = null,
    val isNetworkAvailable: Boolean = true,
    val hasActiveTimerOrReminder: Boolean = false,
    val isTimerDueAlert: Boolean = false,
    val animationsEnabled: Boolean = true,
    val reduceMotion: Boolean = false,
    val soundEnabled: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val roomEnabled: Boolean = true,
    val personality: PetPersonalityProfile = PetCharacters.VOXI.defaultPersonality,
    val bondXp: Int = 0,
    val bondLevel: Int = 1,
    val streakDays: Int = 0,
    val completedTasksCount: Int = 0
) {
    val canAnimate: Boolean get() = animationsEnabled && !reduceMotion
}
