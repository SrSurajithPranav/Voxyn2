package com.voxyn.pet

import android.content.Context
import com.voxyn.overlay.IslandActivity
import com.voxyn.overlay.IslandActivityRepository
import com.voxyn.overlay.IslandMediaRepository
import com.voxyn.overlay.IslandMediaState
import com.voxyn.overlay.IslandState
import com.voxyn.overlay.IslandSurfaceState
import com.voxyn.overlay.IslandSurfaceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Maps real VOXYN pipeline, voice, media, battery, and preference states into a single PetPresentationState.
 * Never invents activity, never fakes listening/speaking/success, and never controls VoiceInputService.
 */
class PetStateBridge(
    private val surfaceStore: IslandSurfaceStore,
    private val mediaRepository: IslandMediaRepository,
    private val activityRepository: IslandActivityRepository,
    private val preferencesRepository: PetPreferencesRepository,
    private val scope: CoroutineScope,
    private val context: Context? = null,
    private val systemReduceMotionProvider: () -> Boolean = { false },
    private val hourOfDayProvider: () -> Int = { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) },
    private val nowMillisProvider: () -> Long = System::currentTimeMillis
) {
    private val _speakingActive = MutableStateFlow(false)
    private val _audioLevel = MutableStateFlow(0f)
    private val _networkAvailable = MutableStateFlow(true)

    private val _state = MutableStateFlow(PetPresentationState())
    val state: StateFlow<PetPresentationState> = _state.asStateFlow()

    init {
        scope.launch {
            combine(
                surfaceStore.state,
                mediaRepository.state,
                activityRepository.activities,
                preferencesRepository.config,
                _speakingActive,
                _audioLevel,
                _networkAvailable
            ) { values ->
                val island = values[0] as IslandSurfaceState
                val media = values[1] as IslandMediaState
                val activities = (values[2] as List<*>).filterIsInstance<IslandActivity>()
                val config = values[3] as PetWardrobeConfig
                val speaking = values[4] as Boolean
                val level = values[5] as Float
                val network = values[6] as Boolean
                computePresentation(island, media, activities, config, speaking, level, network)
            }.collect { presentation ->
                val prev = _state.value
                _state.value = presentation
                if (context != null && (
                        prev.expression != presentation.expression ||
                            prev.character.id != presentation.character.id ||
                            prev.theme.id != presentation.theme.id ||
                            prev.equippedAccessories != presentation.equippedAccessories ||
                            prev.islandState != presentation.islandState
                        )
                ) {
                    runCatching { PetWidgetProvider.updateAll(context, presentation) }
                }
            }
        }
    }

    fun setSpeakingActive(active: Boolean) {
        _speakingActive.value = active
        if (!active && _audioLevel.value > 0f && surfaceStore.state.value.voiceState != IslandState.LISTENING) {
            _audioLevel.value = 0f
        }
    }

    fun setAudioLevel(level: Float) {
        _audioLevel.value = level.coerceIn(0f, 1f)
    }

    fun setNetworkAvailable(available: Boolean) {
        _networkAvailable.value = available
    }

    internal fun computePresentation(
        island: IslandSurfaceState,
        media: IslandMediaState,
        activities: List<IslandActivity>,
        config: PetWardrobeConfig,
        speaking: Boolean,
        audioLevel: Float,
        networkAvailable: Boolean
    ): PetPresentationState {
        val character = PetCharacters.byId(config.characterId)
        val theme = PetThemeCatalog.byId(config.colorThemeId, character.defaultTheme)
        val roomTheme = PetRoomCatalog.byId(config.roomThemeId)
        val timeOfDay = resolveTimeOfDay(hourOfDayProvider())
        val now = nowMillisProvider()

        val isLowBattery = island.batteryPercent != null && island.batteryPercent <= 15 && !island.charging
        val isDueTimer = activities.any { it.dueAtMillis <= now }
        val isListening = island.voiceState == IslandState.LISTENING || island.voiceState == IslandState.PARTIAL_TRANSCRIPT
        val realSpeaking = island.voiceState == IslandState.SPEAKING && speaking

        val expression = mapExpression(
            voiceState = island.voiceState,
            realSpeaking = realSpeaking,
            isDueTimer = isDueTimer,
            isMusicPlaying = media.isPlaying,
            isLowBattery = isLowBattery,
            isCharging = island.charging,
            timeOfDay = timeOfDay
        )

        val reduceMotion = config.reduceMotionOverride || systemReduceMotionProvider()
        val bubble = PetDialogueProvider.bubbleFor(
            expression = expression,
            character = character,
            context = context,
            hasFailedReason = island.voiceState == IslandState.ERROR
        )

        return PetPresentationState(
            character = character,
            expression = expression,
            islandState = island.voiceState,
            moodLabel = PetDialogueProvider.moodLabelFor(expression),
            bubbleText = bubble,
            theme = theme,
            equippedAccessories = config.equippedAccessories,
            roomTheme = roomTheme,
            timeOfDay = timeOfDay,
            isListening = isListening,
            isSpeaking = realSpeaking,
            audioLevel = if (isListening || realSpeaking) audioLevel else 0f,
            isCharging = island.charging,
            batteryPercent = island.batteryPercent,
            isLowBattery = isLowBattery,
            isMusicPlaying = media.isPlaying,
            musicTitle = media.title,
            isNetworkAvailable = networkAvailable,
            hasActiveTimerOrReminder = activities.isNotEmpty(),
            isTimerDueAlert = isDueTimer,
            animationsEnabled = config.animationsEnabled,
            reduceMotion = reduceMotion,
            soundEnabled = config.soundEnabled,
            hapticsEnabled = config.hapticsEnabled,
            roomEnabled = config.roomEnabled,
            personality = character.defaultPersonality,
            bondXp = config.bondXp,
            bondLevel = 1 + (config.bondXp.coerceAtLeast(0) / 100),
            streakDays = config.streakDays,
            completedTasksCount = config.completedTasksCount
        )
    }

    companion object {
        fun mapExpression(
            voiceState: IslandState,
            realSpeaking: Boolean,
            isDueTimer: Boolean,
            isMusicPlaying: Boolean,
            isLowBattery: Boolean,
            isCharging: Boolean,
            timeOfDay: PetTimeOfDay
        ): PetExpression = when (voiceState) {
            IslandState.ERROR -> PetExpression.CONCERNED
            IslandState.SUCCESS -> PetExpression.CELEBRATING
            IslandState.SPEAKING -> if (realSpeaking) PetExpression.SPEAKING else PetExpression.IDLE_CALM
            IslandState.EXECUTING, IslandState.VERIFYING -> PetExpression.EXECUTING
            IslandState.PROCESSING, IslandState.PLANNING -> PetExpression.THINKING
            IslandState.CONFIRMATION -> PetExpression.CONFIRMING
            IslandState.RECOVERING -> PetExpression.RECOVERING
            IslandState.LISTENING, IslandState.PARTIAL_TRANSCRIPT -> PetExpression.LISTENING_ATTENTIVE
            IslandState.STOPPED -> PetExpression.PAUSED_SLEEPING
            IslandState.IDLE -> when {
                isDueTimer -> PetExpression.TIMER_ALERT
                isMusicPlaying -> PetExpression.MUSIC_VIBING
                isLowBattery -> PetExpression.LOW_BATTERY
                isCharging -> PetExpression.CHARGING
                timeOfDay == PetTimeOfDay.NIGHT -> PetExpression.IDLE_SLEEPY
                else -> PetExpression.IDLE_CALM
            }
        }

        fun resolveTimeOfDay(hour24: Int): PetTimeOfDay = when (hour24) {
            in 5..10 -> PetTimeOfDay.MORNING
            in 11..16 -> PetTimeOfDay.DAY
            in 17..20 -> PetTimeOfDay.EVENING
            else -> PetTimeOfDay.NIGHT
        }
    }
}
