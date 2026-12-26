package com.voxyn.voice

import android.content.Context
import com.voxyn.apps.AppCatalog
import com.voxyn.utils.VoxynLogger

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Chooses the command STT engine for the current mode and session:
 *  - STANDBY: lightweight bundled Vosk wake/command recognizer when extracted, avoiding
 *    continuous 650MB Parakeet inference during ambient background noise.
 *  - ACTIVE: sherpa-onnx / Parakeet when installed and healthy (with multi-segment
 *    utterance aggregation and cooldown-based auto-recovery after transient errors),
 *    falling back cleanly to Vosk when Parakeet is absent or cooling down.
 */
class SpeechRecognizerEngineProvider(
    private val context: Context,
    private val parakeetModelManager: ParakeetModelManager,
    private val voskModelProvider: VoskModelProvider,
    private val appCatalog: AppCatalog,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val isParakeetInstalled: () -> Boolean = { parakeetModelManager.isModelPresent() },
    private val isVoskReady: () -> Boolean = { voskModelProvider.isExtracted() }
) {

    companion object {
        const val BASE_COOLDOWN_MS = 30_000L
        const val MAX_COOLDOWN_MS = 300_000L
    }

    private val parakeetFailed = AtomicBoolean(false)
    private val parakeetFailedAtMs = AtomicLong(0L)
    private val fallbackCount = AtomicInteger(0)
    private val failureCount = AtomicInteger(0)

    /**
     * Reports a runtime or initialization failure from an engine.
     * Flags Parakeet for exponential cooldown before retrying automatically.
     */
    fun reportEngineFailure(engine: SpeechRecognizerEngine, reason: String) {
        if (engine is SherpaParakeetRecognizer) {
            val count = failureCount.incrementAndGet()
            parakeetFailed.set(true)
            parakeetFailedAtMs.set(nowMs())
            fallbackCount.incrementAndGet()
            VoxynLogger.w(
                "ASR: Parakeet failure #$count ($reason) — Vosk fallback engaged for ${currentCooldownMs() / 1000}s",
                "ASR"
            )
        }
    }

    /**
     * Reports healthy completion from an engine; clears Parakeet cooldown if it recovered.
     */
    fun reportEngineSuccess(engine: SpeechRecognizerEngine) {
        if (engine is SherpaParakeetRecognizer && parakeetFailed.get()) {
            VoxynLogger.i("ASR: Parakeet recovered after cooldown — restoring primary engine", "ASR")
            resetFailureState()
        }
    }

    /**
     * Resets the failure state, allowing Parakeet to be used immediately.
     */
    fun resetFailureState() {
        parakeetFailed.set(false)
        parakeetFailedAtMs.set(0L)
        failureCount.set(0)
    }

    private fun currentCooldownMs(): Long {
        val shift = (failureCount.get() - 1).coerceIn(0, 4)
        return min(BASE_COOLDOWN_MS shl shift, MAX_COOLDOWN_MS)
    }

    private fun isCooldownElapsed(): Boolean {
        val failedAt = parakeetFailedAtMs.get()
        return failedAt > 0L && (nowMs() - failedAt) >= currentCooldownMs()
    }

    fun isParakeetPreferred(): Boolean {
        if (!isParakeetInstalled()) return false
        if (!parakeetFailed.get()) return true
        return isCooldownElapsed()
    }

    fun engineForMode(mode: ListeningMode): SpeechRecognizerEngine {
        if (mode == ListeningMode.STANDBY && isVoskReady()) {
            VoxynLogger.i("ASR: Standby lightweight Vosk engine selected", "ASR")
            return VoskCommandRecognizer(voskModelProvider, appCatalog, standbyWakeMode = true)
        }
        return currentEngine()
    }

    fun currentEngine(): SpeechRecognizerEngine =
        if (isParakeetPreferred()) {
            if (parakeetFailed.get()) {
                VoxynLogger.i("ASR: Parakeet cooldown elapsed — probing primary engine recovery", "ASR")
            } else {
                VoxynLogger.i("ASR: Parakeet engine selected", "ASR")
            }
            SherpaParakeetRecognizer(
                context = context,
                modelManager = parakeetModelManager,
                captureMode = SherpaParakeetRecognizer.CaptureMode.ACTIVE_COMMAND
            )
        } else {
            if (isParakeetInstalled() && parakeetFailed.get()) {
                VoxynLogger.w("ASR: Parakeet cooling down — routing to Vosk fallback", "ASR")
            } else {
                VoxynLogger.i("ASR: Parakeet model not installed — using Vosk fallback", "ASR")
            }
            getFallbackEngine()
        }

    fun getFallbackEngine(): SpeechRecognizerEngine {
        return VoskCommandRecognizer(voskModelProvider, appCatalog, standbyWakeMode = false)
    }
}
