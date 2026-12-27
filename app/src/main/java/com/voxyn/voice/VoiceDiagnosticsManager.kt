package com.voxyn.voice

import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Per-utterance diagnostic telemetry shown in the debug-only Voice Diagnostics screen.
 */
data class UtteranceDiagnosticRecord(
    val id: String,
    val sessionId: String,
    val timestampMs: Long,
    val engineName: String,
    val listeningMode: String,
    val wakeResult: String,
    val transcript: String,
    val speakerOutcome: String,
    val speakerScore: Float? = null,
    val speakerThreshold: Float? = null,
    val audioRoute: String = "Unknown",
    val capturedAudioDurationMs: Long = 0L,
    val vadAudioDurationMs: Long? = null,
    val rmsEnergyDb: Float = -90f,
    val isClipping: Boolean = false,
    val asrLatencyMs: Long = 0L,
    val rejectionReason: String = "",
    val accepted: Boolean = true
)

data class VoiceDiagnosticSnapshot(
    val sessionId: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val activeEngine: String = "Unknown",
    val modelReady: Boolean = false,
    val wakeState: String = "IDLE",
    val wakeResult: String = "NONE",
    val micState: String = "CLOSED",
    val sampleRate: Int = 16000,
    val audioRoute: String = "Unknown",
    val audioDurationMs: Long = 0L,
    val vadAudioDurationMs: Long? = null,
    val rmsEnergyDb: Float = 0.0f,
    val isClipping: Boolean = false,
    val partialTranscript: String = "",
    val finalTranscript: String = "",
    val asrLatencyMs: Long = 0L,
    val speakerVerificationResult: String = "NOT_EVALUATED",
    val speakerScore: Float? = null,
    val speakerThreshold: Float? = null,
    val authorizationOutcome: String = "NOT_EVALUATED",
    val pipelineStage: String = "IDLE",
    val commandOutcome: String = "NONE",
    val fallbackEngaged: Boolean = false,
    val rejectionReason: String = "",
    val failureReason: String = ""
)

class VoiceDiagnosticsManager(
    private val tempDir: File? = null,
    private val ttlMs: Long = DEFAULT_TEMP_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis
) {

    companion object {
        private const val MAX_LOG_EVENTS = 50
        const val MAX_UTTERANCE_HISTORY = 100
        const val DEFAULT_TEMP_TTL_MS = 60L * 60L * 1000L // 1 hour
        private const val TEMP_PREFIX = "diag_"
        private const val TEMP_SUFFIX = ".tmp"
    }

    private val sessionCounter = AtomicLong(0)
    private val utteranceCounter = AtomicLong(0)
    private val snapshotLock = Any()
    private val currentSnapshot = AtomicReference(VoiceDiagnosticSnapshot())
    private val eventHistory = ConcurrentLinkedQueue<String>()

    private val _snapshotFlow = MutableStateFlow(VoiceDiagnosticSnapshot())
    val snapshotFlow: StateFlow<VoiceDiagnosticSnapshot> = _snapshotFlow.asStateFlow()

    private val _utteranceHistory = MutableStateFlow<List<UtteranceDiagnosticRecord>>(emptyList())
    val utteranceHistory: StateFlow<List<UtteranceDiagnosticRecord>> = _utteranceHistory.asStateFlow()

    init {
        purgeExpiredTempFiles()
    }

    private fun updateSnapshot(transform: (VoiceDiagnosticSnapshot) -> VoiceDiagnosticSnapshot) {
        val next = synchronized(snapshotLock) {
            val updated = transform(currentSnapshot.get())
            currentSnapshot.set(updated)
            updated
        }
        _snapshotFlow.value = next
    }

    fun startSession(engineName: String): String {
        purgeExpiredTempFiles()
        val now = clockMs()
        val id = "vses_${now}_${sessionCounter.incrementAndGet()}"
        val fresh = VoiceDiagnosticSnapshot(
            sessionId = id,
            timestampMs = now,
            activeEngine = engineName,
            micState = "CAPTURING",
            wakeState = "WAKE_TRIGGERED"
        )
        synchronized(snapshotLock) {
            currentSnapshot.set(fresh)
        }
        _snapshotFlow.value = fresh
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

    fun recordAudioRoute(route: String) {
        if (route.isBlank()) return
        updateSnapshot { it.copy(audioRoute = route) }
    }

    fun recordAudioQuality(
        durationMs: Long,
        rmsDb: Float,
        clipping: Boolean,
        vadDurationMs: Long? = null,
        audioRoute: String? = null
    ) {
        updateSnapshot { current ->
            current.copy(
                audioDurationMs = durationMs,
                vadAudioDurationMs = vadDurationMs ?: current.vadAudioDurationMs,
                audioRoute = audioRoute?.takeIf { it.isNotBlank() } ?: current.audioRoute,
                rmsEnergyDb = rmsDb,
                isClipping = clipping
            )
        }
        val vadText = vadDurationMs?.let { ", vad=${it}ms" }.orEmpty()
        recordEvent("Audio: ${durationMs}ms$vadText, RMS=${"%.1f".format(rmsDb)}dB, clipping=$clipping")
    }

    fun recordTranscript(partial: String? = null, final: String? = null, latencyMs: Long = 0L) {
        updateSnapshot { current ->
            current.copy(
                partialTranscript = partial ?: current.partialTranscript,
                finalTranscript = final ?: current.finalTranscript,
                asrLatencyMs = if (latencyMs > 0) latencyMs else current.asrLatencyMs
            )
        }
        if (final != null) {
            recordEvent("Transcript: \"$final\" (${latencyMs}ms)")
        }
    }

    fun recordSpeakerVerification(
        result: String,
        authorized: Boolean,
        score: Float? = null,
        threshold: Float? = null
    ) {
        updateSnapshot { current ->
            current.copy(
                speakerVerificationResult = result,
                speakerScore = score ?: current.speakerScore,
                speakerThreshold = threshold ?: current.speakerThreshold,
                authorizationOutcome = if (authorized) "AUTHORIZED" else "DENIED"
            )
        }
        val scoreInfo = if (score != null && threshold != null) {
            " score=${"%.3f".format(score)} thr=${"%.3f".format(threshold)}"
        } else ""
        recordEvent("Speaker verification: $result, authorized=$authorized$scoreInfo")
    }

    fun recordUtterance(record: UtteranceDiagnosticRecord) {
        val nextRecord = if (record.id.isBlank()) {
            record.copy(id = "utt_${clockMs()}_${utteranceCounter.incrementAndGet()}")
        } else {
            record
        }
        updateSnapshot { current ->
            current.copy(
                activeEngine = nextRecord.engineName,
                wakeResult = nextRecord.wakeResult,
                audioRoute = nextRecord.audioRoute,
                audioDurationMs = nextRecord.capturedAudioDurationMs,
                vadAudioDurationMs = nextRecord.vadAudioDurationMs,
                rmsEnergyDb = nextRecord.rmsEnergyDb,
                isClipping = nextRecord.isClipping,
                finalTranscript = nextRecord.transcript,
                asrLatencyMs = nextRecord.asrLatencyMs,
                speakerVerificationResult = nextRecord.speakerOutcome,
                speakerScore = nextRecord.speakerScore,
                speakerThreshold = nextRecord.speakerThreshold,
                authorizationOutcome = if (nextRecord.accepted) "AUTHORIZED" else "DENIED",
                rejectionReason = nextRecord.rejectionReason
            )
        }
        synchronized(snapshotLock) {
            val updated = buildList(MAX_UTTERANCE_HISTORY) {
                add(nextRecord)
                addAll(_utteranceHistory.value.take(MAX_UTTERANCE_HISTORY - 1))
            }
            _utteranceHistory.value = updated
        }
        recordEvent(
            "Utterance[${nextRecord.engineName}/${nextRecord.listeningMode}] " +
                "wake=${nextRecord.wakeResult} route=${nextRecord.audioRoute} " +
                "vadMs=${nextRecord.vadAudioDurationMs ?: -1} " +
                "score=${nextRecord.speakerScore?.let { "%.3f".format(it) } ?: "N/A"}/" +
                "${nextRecord.speakerThreshold?.let { "%.3f".format(it) } ?: "N/A"} " +
                (if (nextRecord.rejectionReason.isNotBlank()) "reject=${nextRecord.rejectionReason}" else "accepted")
        )
    }

    fun nextUtteranceId(): String = "utt_${clockMs()}_${utteranceCounter.incrementAndGet()}"

    fun clearUtteranceHistory() {
        _utteranceHistory.value = emptyList()
    }

    fun recordPipelineOutcome(stage: String, outcome: String) {
        updateSnapshot { current ->
            current.copy(
                pipelineStage = stage,
                commandOutcome = outcome,
                micState = "CLOSED"
            )
        }
        recordEvent("Pipeline: $stage -> $outcome")
    }

    fun recordFallback(reason: String) {
        updateSnapshot { current ->
            current.copy(
                fallbackEngaged = true,
                failureReason = reason
            )
        }
        recordEvent("Fallback engaged: $reason")
    }

    fun recordFailure(reason: String, fallbackUsed: Boolean = false) {
        updateSnapshot { current ->
            current.copy(
                failureReason = reason,
                fallbackEngaged = fallbackUsed || current.fallbackEngaged
            )
        }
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
            appendLine("Audio Route: ${snap.audioRoute}")
            appendLine("Wake Result: ${snap.wakeResult}")
            appendLine("Fallback Used: ${snap.fallbackEngaged}")
            appendLine("Audio Duration: ${snap.audioDurationMs} ms (post-VAD: ${snap.vadAudioDurationMs ?: -1} ms)")
            appendLine("Signal RMS: ${snap.rmsEnergyDb} dB (Clipping: ${snap.isClipping})")
            appendLine("ASR Latency: ${snap.asrLatencyMs} ms")
            appendLine("Speaker Verification: ${snap.speakerVerificationResult}")
            if (snap.speakerScore != null || snap.speakerThreshold != null) {
                appendLine(
                    "Speaker Score/Threshold: ${snap.speakerScore?.let { "%.3f".format(it) } ?: "N/A"} / " +
                        "${snap.speakerThreshold?.let { "%.3f".format(it) } ?: "N/A"}"
                )
            }
            appendLine("Authorization: ${snap.authorizationOutcome}")
            if (snap.rejectionReason.isNotEmpty()) {
                appendLine("Rejection Reason: ${snap.rejectionReason}")
            }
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
            ?.filter { it.isFile && fileMatchesPrefixAndSuffix(it) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    private fun fileMatchesPrefixAndSuffix(file: File): Boolean =
        file.name.startsWith(TEMP_PREFIX) && file.name.endsWith(TEMP_SUFFIX)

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
