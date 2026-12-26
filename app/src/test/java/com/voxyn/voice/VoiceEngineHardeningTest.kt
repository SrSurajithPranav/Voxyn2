package com.voxyn.voice

import android.content.ContextWrapper
import com.voxyn.apps.AppCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VoiceEngineHardeningTest {

    @Test
    fun `parakeet failure recovers automatically after cooldown and resets on success`() {
        var clockMs = 1_000L
        val tempDir = File.createTempFile("parakeet_test", "").apply {
            delete()
            mkdir()
            deleteOnExit()
        }
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = tempDir
        }
        val parakeetManager = ParakeetModelManager(ctx)
        val voskProvider = VoskModelProvider(ctx)
        val appCatalog = AppCatalog(ctx)

        val provider = SpeechRecognizerEngineProvider(
            context = ctx,
            parakeetModelManager = parakeetManager,
            voskModelProvider = voskProvider,
            appCatalog = appCatalog,
            nowMs = { clockMs },
            isParakeetInstalled = { true },
            isVoskReady = { true }
        )

        assertTrue(provider.isParakeetPreferred())
        assertTrue(provider.engineForMode(ListeningMode.STANDBY) is VoskCommandRecognizer)
        assertTrue(provider.engineForMode(ListeningMode.ACTIVE) is SherpaParakeetRecognizer)

        val parakeetStub = SherpaParakeetRecognizer(ctx, parakeetManager)
        provider.reportEngineFailure(parakeetStub, "transient error")

        // Immediately after failure -> cooling down on Vosk fallback
        assertFalse(provider.isParakeetPreferred())
        assertTrue(provider.engineForMode(ListeningMode.ACTIVE) is VoskCommandRecognizer)

        // Still cooling down at 29 seconds
        clockMs += 29_000L
        assertFalse(provider.isParakeetPreferred())

        // After 30 seconds -> eligible for Parakeet probe again
        clockMs += 1_000L
        assertTrue(provider.isParakeetPreferred())

        // Healthy completion clears failure counter completely
        provider.reportEngineSuccess(parakeetStub)
        assertTrue(provider.isParakeetPreferred())
    }

    @Test
    fun `parakeet utterance helper merges multi-segment clauses and detects fast-exit commands`() {
        val merged = SherpaParakeetRecognizer.mergeTranscriptSegments(
            listOf("  open youtube ", "search for latest trailer  ", " and play it ")
        )
        assertEquals("open youtube search for latest trailer and play it", merged)

        assertTrue(SherpaParakeetRecognizer.shouldFinalizeImmediately("turn off"))
        assertTrue(SherpaParakeetRecognizer.shouldFinalizeImmediately("Cancel."))
        assertFalse(SherpaParakeetRecognizer.shouldFinalizeImmediately("open youtube"))
    }
}
