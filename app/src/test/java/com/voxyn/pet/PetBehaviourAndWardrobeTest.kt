package com.voxyn.pet

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PetBehaviourAndWardrobeTest {

    @Test
    fun deterministicSeedProducesIdenticalIdleMotion() {
        val a = PetBehaviourEngine(seed = 42L)
        val b = PetBehaviourEngine(seed = 42L)
        var snapA = PetMotionSnapshot()
        var snapB = PetMotionSnapshot()
        repeat(200) {
            snapA = a.advance(50L, PetExpression.IDLE_CALM, PetCharacters.VOXI, 0f, isSpeaking = false, canAnimate = true)
            snapB = b.advance(50L, PetExpression.IDLE_CALM, PetCharacters.VOXI, 0f, isSpeaking = false, canAnimate = true)
        }
        assertEquals(snapA, snapB)
    }

    @Test
    fun reduceMotionFreezesBreathAndGazeWithoutFakeSpeech() {
        val engine = PetBehaviourEngine(seed = 7L)
        val paused = engine.advance(100L, PetExpression.IDLE_CALM, PetCharacters.VOXI, 0f, isSpeaking = false, canAnimate = false)
        assertEquals(1f, paused.squashX, 0.001f)
        assertEquals(1f, paused.squashY, 0.001f)
        assertEquals(0f, paused.mouthOpen, 0.001f)
        assertEquals(0f, paused.lookX, 0.001f)
    }

    @Test
    fun tapAndDoubleTapTriggerReactionsAndExpireCleanly() {
        val engine = PetBehaviourEngine(seed = 123L)
        val tapExpr = engine.triggerInteraction(PetInteractionType.TAP, PetCharacters.VOXI)
        assertTrue(tapExpr == PetExpression.POKE_HAPPY || tapExpr == PetExpression.POKE_SURPRISED)
        assertNotNull(engine.currentReaction())

        // Advance past reaction duration
        repeat(10) {
            engine.advance(200L, PetExpression.IDLE_CALM, PetCharacters.VOXI, 0f, isSpeaking = false, canAnimate = true)
        }
        assertNull(engine.currentReaction())

        val doubleTapExpr = engine.triggerInteraction(PetInteractionType.DOUBLE_TAP, PetCharacters.PIP)
        assertEquals(PetExpression.DOUBLE_TAP_PLAYFUL, doubleTapExpr)
        assertEquals("Let's go!", engine.currentReaction()?.second)
    }

    @Test
    fun wardrobeAndPreferencesPersistAcrossUpdatesAndReset() = runBlocking {
        val dir = Files.createTempDirectory("voxyn-pet-prefs-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val ds = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "pet.preferences_pb") }
            val repo = PetPreferencesRepository(ds, scope)

            // Sound is disabled by default
            assertFalse(repo.config.value.soundEnabled)
            assertEquals(PetCharacterId.VOXI, repo.config.value.characterId)

            repo.selectCharacter(PetCharacterId.PIP)
            repo.equipAccessory(AccessorySlot.HAT, PetAccessoryId.CROWN_STAR)
            repo.equipAccessory(AccessorySlot.GLASSES, PetAccessoryId.GLASSES_ROUND)
            repo.selectColorTheme(PetThemeCatalog.LAVENDER_DUSK.id)
            repo.selectRoomTheme(PetRoomCatalog.RAINY_WINDOW.id)
            repo.setSoundEnabled(true)
            repo.setAnimationsEnabled(false)

            val updated = withTimeout(2_000L) {
                repo.config.first {
                    it.characterId == PetCharacterId.PIP &&
                        it.equippedAccessories[AccessorySlot.HAT] == PetAccessoryId.CROWN_STAR &&
                        it.equippedAccessories[AccessorySlot.GLASSES] == PetAccessoryId.GLASSES_ROUND &&
                        it.colorThemeId == PetThemeCatalog.LAVENDER_DUSK.id &&
                        it.roomThemeId == PetRoomCatalog.RAINY_WINDOW.id &&
                        it.soundEnabled &&
                        !it.animationsEnabled
                }
            }
            assertEquals(2, updated.equippedAccessories.size)

            repo.removeAccessory(AccessorySlot.GLASSES)
            val afterRemove = withTimeout(2_000L) {
                repo.config.first { it.equippedAccessories[AccessorySlot.GLASSES] == null }
            }
            assertEquals(1, afterRemove.equippedAccessories.size)

            repo.resetWardrobeToDefault()
            val reset = withTimeout(2_000L) {
                repo.config.first {
                    it.characterId == PetCharacterId.VOXI &&
                        it.equippedAccessories.isEmpty() &&
                        it.colorThemeId == null &&
                        it.roomThemeId == PetRoomCatalog.COZY_STUDY.id
                }
            }
            assertEquals(PetCharacterId.VOXI, reset.characterId)
            assertEquals(PetCharacterId.VOXI, PetCharacterId.fromId("unknown-pet"))
            assertEquals("Done!", PetDialogueProvider.bubbleFor(PetExpression.CELEBRATING, PetCharacters.VOXI))
            assertEquals("Oops, that didn't work.", PetDialogueProvider.bubbleFor(PetExpression.CONCERNED, PetCharacters.VOXI, hasFailedReason = true))
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
