package com.voxyn.pet

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.voxyn.overlay.IslandActivityAlarmScheduler
import com.voxyn.overlay.IslandActivity
import com.voxyn.overlay.IslandActivityRepository
import com.voxyn.overlay.IslandMediaRepository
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PetCompanionProgressTest {

    @Test
    fun `recordCareActivity persists xp level and day streak logic cleanly`() = runBlocking {
        val dir = Files.createTempDirectory("pet-progress-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(dir, "pet.preferences_pb") })
        try {
            val repo = PetPreferencesRepository(ds, scope)

            // Same day care adds XP without resetting streak beyond 1
            repo.recordCareActivity(xpGain = 50, countAsCompletedTask = true, epochDay = 100L)
            repo.recordCareActivity(xpGain = 60, countAsCompletedTask = true, epochDay = 100L)
            val day1 = withTimeout(2_000L) { repo.config.first { it.bondXp == 110 } }
            assertEquals(1, day1.streakDays)
            assertEquals(2, day1.completedTasksCount)

            // Consecutive day increments streak
            repo.recordCareActivity(xpGain = 15, countAsCompletedTask = false, epochDay = 101L)
            val day2 = withTimeout(2_000L) { repo.config.first { it.bondXp == 125 } }
            assertEquals(2, day2.streakDays)
            assertEquals(2, day2.completedTasksCount)

            // Gap resets streak back to 1
            repo.recordCareActivity(xpGain = 10, countAsCompletedTask = false, epochDay = 105L)
            val gapDay = withTimeout(2_000L) { repo.config.first { it.bondXp == 135 } }
            assertEquals(1, gapDay.streakDays)

            // Bridge maps XP to level (1 + xp / 100) and live network availability
            val surfaceStore = IslandSurfaceStore(
                PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(dir, "island.preferences_pb") }),
                scope
            )
            val bridge = PetStateBridge(
                surfaceStore = surfaceStore,
                mediaRepository = IslandMediaRepository(),
                activityRepository = IslandActivityRepository(
                    PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(dir, "act.preferences_pb") }),
                    scope,
                    object : IslandActivityAlarmScheduler {
                        override fun schedule(activity: IslandActivity) {}
                        override fun cancel(id: String) {}
                    }
                ),
                preferencesRepository = repo,
                scope = scope
            )
            val pres = withTimeout(2_000L) { bridge.state.first { it.bondXp == 135 } }
            assertEquals(2, pres.bondLevel)
            assertEquals(1, pres.streakDays)
            assertTrue(pres.isNetworkAvailable)

            bridge.setNetworkAvailable(false)
            val offline = withTimeout(2_000L) { bridge.state.first { !it.isNetworkAvailable } }
            assertFalse(offline.isNetworkAvailable)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
