package com.voxyn.voice

import com.voxyn.utils.VoxynLogger
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class VoiceDiagnosticSnapshot(
    val sessionId: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val activeEngine: String = "Unknown",
    val modelReady: Boolean = false,
    val wakeState: String = "IDLE",
    val micState: String = "CLOSED",
    val sampleRate: Int = 16000,
    val audioDurationMs: Long = 0L,
    val rmsEnergyDb: Float = 0.0f,
    val isClipping: Boolean = false,
    val partialTranscript: String = "",
    val finalTranscript: String = "",
    val asrLatencyMs: Long = 0L,
    val speakerVerificationResult: String = "NOT_EVALUATED",
    val authorizationOutcome: String = "NOT_EVALUATED",
    val pipelineStage: String = "IDLE",
    val commandOutcome: String = "NONE",
    val fallbackEngaged: Boolean = false,
    val failureReason: String = ""
)

class VoiceDiagnosticsManager(
    private val tempDir: File? = null,
    private val ttlMs: Long = DEFAULT_TEMP_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis
) {

    companion object {
        private const val MAX_LOG_EVENTS = 50
        const val DEFAULT_TEMP_TTL_MS = 60L * 60L * 1000L // 1 hour
        private const val TEMP_PREFIX = "diag_"
        private const val TEMP_SUFFIX = ".tmp"
    }

    private val sessionCounter = AtomicLong(0)
    private val currentSnapshot = AtomicReference(VoiceDiagnosticSnapshot())
    private val eventHistory = ConcurrentLinkedQueue<String>()

    init {
        purgeExpiredTempFiles()
    }

    fun startSession(engineName: String): String {
        purgeExpiredTempFiles()
        val now = clockMs()
        val id = "vses_${now}_${sessionCounter.incrementAndGet()}"
        currentSnapshot.set(
            VoiceDiagnosticSnapshot(
                sessionId = id,
                timestampMs = now,
                activeEngine = engineName,
                micState = "CAPTURING",
                wakeState = "WAKE_TRIGGERED"
            )
        )
        recordEvent("Session $id started with engine $engineName")
        return id
    }

    fun recordEvent(event: String) {
        val timestamp = clockMs()
        val entry = "[$timestamp] $event"
        eventHistory.add(entry)
        while (eventHistory.size > MAX_LOG_EVENTS) {
            eventHistory.poll()
        }
        VoxynLogger.d("DIAG: $event", "VOXYN::DIAG")
        purgeExpiredTempFiles()
    }

    fun recordAudioQuality(durationMs: Long, rmsDb: Float, clipping: Boolean) {
        val current = currentSnapshot.get()
        currentSnapshot.set(
            current.copy(
                audioDurationMs = durationMs,
                rmsEnergyDb = rmsDb,
                isClipping = clipping
            )
        )
        recordEvent("Audio: ${durationMs}ms, RMS=${"%.1f".format(rmsDb)}dB, clipping=$clipping")
    }

    fun recordTranscript(partial: String? = null, final: String? = null, latencyMs: Long = 0L) {
        val current = currentSnapshot.get()
        currentSnapshot.set(
            current.copy(
                partialTranscript = partial ?: current.partialTranscript,
                finalTranscript = final ?: current.finalTranscript,
                asrLatencyMs = if (latencyMs > 0) latencyMs else current.asrLatencyMs
            )
        )
        if (final != null) {
            recordEvent("Transcript: \"$final\" (${latencyMs}ms)")
        }
    }

    fun recordSpeakerVerification(result: String, authorized: Boolean) {
        val current = currentSnapshot.get()
        currentSnapshot.set(
            current.copy(
                speakerVerificationResult = result,
                authorizationOutcome = if (authorized) "AUTHORIZED" else "DENIED"
            )
        )
        recordEvent("Speaker verification: $result, authorized=$authorized")
    }

    fun recordPipelineOutcome(stage: String, outcome: String) {
        val current = currentSnapshot.get()
        currentSnapshot.set(
            current.copy(
                pipelineStage = stage,
                commandOutcome = outcome,
                micState = "CLOSED"
            )
        )
        recordEvent("Pipeline: $stage -> $outcome")
    }

    fun recordFallback(reason: String) {
        val current = currentSnapshot.get()
        currentSnapshot.set(
            current.copy(
                fallbackEngaged = true,
                failureReason = reason
            )
        )
        recordEvent("Fallback engaged: $reason")
    }

    fun recordFailure(reason: String, fallbackUsed: Boolean = false) {
        val current = currentSnapshot.get()
        currentSnapshot.set(
            current.copy(
                failureReason = reason,
                fallbackEngaged = fallbackUsed || current.fallbackEngaged
            )
        )
        recordEvent("Failure: $reason (fallback=$fallbackUsed)")
    }

    fun getSnapshot(): VoiceDiagnosticSnapshot = currentSnapshot.get()

    /**
     * Produces a sanitized, privacy-conscious diagnostic summary.
     * Contains no raw audio, biometric voiceprints, passwords, or personal details.
     */
    fun exportSanitizedReport(): String {
        val snap = currentSnapshot.get()
        return buildString {
            appendLine("=== VOXYN VOICE DIAGNOSTIC REPORT ===")
            appendLine("Session ID: ${snap.sessionId}")
            appendLine("Timestamp: ${snap.timestampMs}")
            appendLine("Active Engine: ${snap.activeEngine}")
            appendLine("Fallback Used: ${snap.fallbackEngaged}")
            appendLine("Audio Duration: ${snap.audioDurationMs} ms")
            appendLine("Signal RMS: ${snap.rmsEnergyDb} dB (Clipping: ${snap.isClipping})")
            appendLine("ASR Latency: ${snap.asrLatencyMs} ms")
            appendLine("Speaker Verification: ${snap.speakerVerificationResult}")
            appendLine("Authorization: ${snap.authorizationOutcome}")
            appendLine("Pipeline Stage: ${snap.pipelineStage}")
            appendLine("Command Outcome: ${snap.commandOutcome}")
            if (snap.failureReason.isNotEmpty()) {
                appendLine("Failure Reason: ${snap.failureReason}")
            }
            appendLine("--- Event History (last ${eventHistory.size}) ---")
            eventHistory.forEach { appendLine(it) }
            appendLine("======================================")
        }.also { report ->
            saveTempReport(report)
        }
    }

    /**
     * Saves the sanitized report into app-private cache storage as a `.tmp` file
     * and deletes any temp files older than [ttlMs] (default: 1 hour).
     */
    fun saveTempReport(content: String): File? {
        val dir = tempDir ?: return null
        return runCatching {
            purgeExpiredTempFiles()
            if (!dir.exists()) dir.mkdirs()
            val now = clockMs()
            val file = File(dir, "$TEMP_PREFIX${now}_${sessionCounter.incrementAndGet()}$TEMP_SUFFIX")
            file.writeText(content, Charsets.UTF_8)
            file.setLastModified(now)
            file
        }.onFailure {
            VoxynLogger.w("Failed to save temp diagnostic report: ${it.message}", "VOXYN::DIAG")
        }.getOrNull()
    }

    /** Deletes any diagnostic `.tmp` files whose age exceeds [ttlMs] (default 1 hour). */
    fun purgeExpiredTempFiles(): Int {
        val dir = tempDir ?: return 0
        if (!dir.exists()) return 0
        val cutoff = clockMs() - ttlMs
        var deleted = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(TEMP_PREFIX) && file.name.endsWith(TEMP_SUFFIX)) {
                if (file.lastModified() <= cutoff) {
                    if (file.delete()) deleted++
                }
            }
        }
        return deleted
    }

    /** Returns non-expired temp diagnostic files ordered newest first. */
    fun activeTempFiles(): List<File> {
        purgeExpiredTempFiles()
        val dir = tempDir ?: return emptyList()
        if (!dir.exists()) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(TEMP_PREFIX) && it.name.endsWith(TEMP_SUFFIX) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    /** Immediately deletes all temp diagnostic files. */
    fun clearAllTempFiles(): Int {
        val dir = tempDir ?: return 0
        if (!dir.exists()) return 0
        var deleted = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(TEMP_PREFIX) && file.name.endsWith(TEMP_SUFFIX)) {
                if (file.delete()) deleted++
            }
        }
        return deleted
    }
}
