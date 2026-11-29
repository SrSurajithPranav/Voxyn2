package com.voxyn.pet

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.voxyn.overlay.IslandActivity
import com.voxyn.overlay.IslandActivityAlarmScheduler
import com.voxyn.overlay.IslandActivityKind
import com.voxyn.overlay.IslandActivityRepository
import com.voxyn.overlay.IslandMediaRepository
import com.voxyn.overlay.IslandMediaState
import com.voxyn.overlay.IslandState
import com.voxyn.overlay.IslandSurfaceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PetStateBridgeTest {

    @Test
    fun pipelineStatesMapToAccuratePetExpressionsWithoutFakeSuccess() = runBlocking {
        val f = createFixture(hour = 14)
        try {
            f.surfaceStore.beginCapture("cap-1")
            awaitExpr(f.bridge, PetExpression.LISTENING_ATTENTIVE)
            assertTrue(f.bridge.state.value.isListening)

            f.surfaceStore.setVoiceState(IslandState.PROCESSING)
            awaitExpr(f.bridge, PetExpression.THINKING)

            f.surfaceStore.setVoiceState(IslandState.PLANNING)
            awaitExpr(f.bridge, PetExpression.THINKING)

            f.surfaceStore.setVoiceState(IslandState.EXECUTING)
            awaitExpr(f.bridge, PetExpression.EXECUTING)

            // Speaking without TTS active must NOT animate speech
            f.surfaceStore.setVoiceState(IslandState.SPEAKING)
            awaitExpr(f.bridge, PetExpression.IDLE_CALM)
            assertFalse(f.bridge.state.value.isSpeaking)

            // Speaking with active TTS animates speech
            f.bridge.setSpeakingActive(true)
            awaitExpr(f.bridge, PetExpression.SPEAKING)
            assertTrue(f.bridge.state.value.isSpeaking)
            f.bridge.setSpeakingActive(false)

            // Only actual SUCCESS maps to CELEBRATING
            f.surfaceStore.setVoiceState(IslandState.SUCCESS)
            awaitExpr(f.bridge, PetExpression.CELEBRATING)

            // ERROR maps to CONCERNED, never CELEBRATING
            f.surfaceStore.setVoiceState(IslandState.ERROR)
            awaitExpr(f.bridge, PetExpression.CONCERNED)
            assertNotEquals(PetExpression.CELEBRATING, f.bridge.state.value.expression)

            // STOPPED maps to PAUSED_SLEEPING
            f.surfaceStore.setVoiceState(IslandState.STOPPED)
            awaitExpr(f.bridge, PetExpression.PAUSED_SLEEPING)
            assertFalse(f.bridge.state.value.isListening)
        } finally {
            f.close()
        }
    }

    @Test
    fun idleAmbientPriorityRespectsTimerMusicLowBatteryChargingAndNight() = runBlocking {
        val f = createFixture(hour = 23)
        try {
            // Night idle -> sleepy
            f.surfaceStore.setVoiceState(IslandState.IDLE)
            awaitExpr(f.bridge, PetExpression.IDLE_SLEEPY)

            // Charging overrides night sleepy
            f.surfaceStore.setBattery(50, isCharging = true)
            awaitExpr(f.bridge, PetExpression.CHARGING)

            // Low battery (<=15% and not charging)
            f.surfaceStore.setBattery(12, isCharging = false)
            awaitExpr(f.bridge, PetExpression.LOW_BATTERY)

            // Music playing takes priority over low battery when idle
            f.mediaRepo.updateAccess(true)
            f.mediaRepo.updateSnapshot(IslandMediaState(accessGranted = true, sessionAvailable = true, isPlaying = true, title = "Track"))
            awaitExpr(f.bridge, PetExpression.MUSIC_VIBING)

            // Pipeline state (LISTENING) always overrides ambient music
            f.surfaceStore.beginCapture("cap-2")
            awaitExpr(f.bridge, PetExpression.LISTENING_ATTENTIVE)

            // PARTIAL_TRANSCRIPT, CONFIRMATION, RECOVERING
            f.surfaceStore.setPartialTranscript("cap-2", "set timer")
            awaitExpr(f.bridge, PetExpression.LISTENING_ATTENTIVE)
            f.surfaceStore.setVoiceState(IslandState.CONFIRMATION)
            awaitExpr(f.bridge, PetExpression.CONFIRMING)
            f.surfaceStore.setVoiceState(IslandState.RECOVERING)
            awaitExpr(f.bridge, PetExpression.RECOVERING)

            // Due timer/reminder overrides music & low battery when IDLE
            val dueResult = f.bridge.computePresentation(
                island = f.surfaceStore.state.value.copy(voiceState = IslandState.IDLE),
                media = f.mediaRepo.state.value,
                activities = listOf(IslandActivity("t1", "Stretch", dueAtMillis = 1000L, kind = IslandActivityKind.REMINDER)),
                config = f.prefsRepo.config.value,
                speaking = false,
                audioLevel = 0f,
                networkAvailable = true
            )
            assertEquals(PetExpression.TIMER_ALERT, dueResult.expression)
            assertTrue(dueResult.isTimerDueAlert)
        } finally {
            f.close()
        }
    }

    @Test
    fun systemReduceMotionDisablesAnimation() = runBlocking {
        val f = createFixture(hour = 12, systemReduceMotion = true)
        try {
            f.surfaceStore.setVoiceState(IslandState.IDLE)
            val state = withTimeout(2_000L) {
                f.bridge.state.first { it.reduceMotion }
            }
            assertTrue(state.reduceMotion)
            assertFalse(state.canAnimate)
        } finally {
            f.close()
        }
    }

    private suspend fun awaitExpr(bridge: PetStateBridge, target: PetExpression) {
        withTimeout(2_000L) {
            bridge.state.first { it.expression == target }
        }
    }

    private class Fixture(
        val dir: File,
        val scope: CoroutineScope,
        val surfaceStore: IslandSurfaceStore,
        val mediaRepo: IslandMediaRepository,
        val activityRepo: IslandActivityRepository,
        val prefsRepo: PetPreferencesRepository,
        val bridge: PetStateBridge
    ) {
        fun close() {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    private fun createFixture(hour: Int, systemReduceMotion: Boolean = false): Fixture {
        val dir = Files.createTempDirectory("voxyn-pet-bridge-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val islandDs = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "island.preferences_pb") }
        val activityDs = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "activity.preferences_pb") }
        val petDs = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "pet.preferences_pb") }
        val surfaceStore = IslandSurfaceStore(islandDs, scope)
        val mediaRepo = IslandMediaRepository()
        val scheduler = object : IslandActivityAlarmScheduler {
            override fun schedule(activity: IslandActivity) = Unit
            override fun cancel(id: String) = Unit
        }
        val activityRepo = IslandActivityRepository(activityDs, scope, scheduler)
        val prefsRepo = PetPreferencesRepository(petDs, scope)
        val bridge = PetStateBridge(
            surfaceStore = surfaceStore,
            mediaRepository = mediaRepo,
            activityRepository = activityRepo,
            preferencesRepository = prefsRepo,
            scope = scope,
            systemReduceMotionProvider = { systemReduceMotion },
            hourOfDayProvider = { hour }
        )
        return Fixture(dir, scope, surfaceStore, mediaRepo, activityRepo, prefsRepo, bridge)
    }
}
