package com.voxyn.voice

import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * SherpaParakeetRecognizer — command STT via sherpa-onnx + NVIDIA
 * Parakeet-TDT 0.6B v3 INT8 (offline transducer, greedy search).
 *
 * Command capture is segment-based, never "re-run the whole buffer":
 *
 *   AudioRecord (16 kHz mono PCM16)
 *        ↓ 512-sample chunks → float
 *   Silero VAD (sherpa-onnx Vad)
 *        ↓ speech start → listen, speech end → segment
 *   OfflineRecognizer (Parakeet, loaded once & cached by ParakeetModelManager)
 *        ↓ one inference per complete segment
 *   final transcript
 *
 * The engine stops itself after emitting a result or a no-speech event.
 * Nothing is recorded to disk and nothing leaves the device.
 */
class SherpaParakeetRecognizer(
    private val context: Context,
    private val modelManager: ParakeetModelManager,
    private val captureMode: CaptureMode = CaptureMode.ACTIVE_COMMAND
) : SpeechRecognizerEngine {

    enum class CaptureMode {
        SINGLE_SEGMENT,
        ACTIVE_COMMAND
    }

    companion object {
        private const val SAMPLE_RATE          = 16000
        private const val SILENCE_TIMEOUT_MS   = 8_000L   // no speech at all -> give up
        private const val CONTINUATION_HOLD_MS = 700L     // extra wait after 0.45s VAD pause for multi-clause speech
        private const val MAX_SESSION_MS       = 20_000L  // hard cap per listen
        private const val CHUNK_SAMPLES        = 512      // 32 ms at 16 kHz

        private val FAST_EXIT_COMMANDS = setOf(
            "turn off", "stop listening", "go to sleep", "cancel", "stop", "yes", "no", "send", "confirm"
        )

        internal fun shouldFinalizeImmediately(text: String): Boolean {
            val clean = text.trim().lowercase().trimEnd('.', '?', '!', ',')
            return clean in FAST_EXIT_COMMANDS
        }

        internal fun mergeTranscriptSegments(segments: List<String>): String =
            segments
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .replace(Regex("\\s+"), " ")
                .trim()
    }

    @Volatile
    override var isRunning = false
        private set

    private var listener: SpeechRecognizerEngine.Listener? = null
    @Volatile private var job: Job? = null
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var audioRecord: AudioRecord? = null
    private val audioRecordLock = Any()
    private var vad: Vad? = null

    override fun start(listener: SpeechRecognizerEngine.Listener): Boolean {
        if (isRunning || audioRecord != null || job?.isCompleted == false) return false
        this.listener = listener
        isRunning = true
        job = scope.launch {
            // The ~650 MB model load is heavy; never block the caller (main thread).
            val recognizer = modelManager.getRecognizer()
            if (!isRunning || !isActive) return@launch
            if (recognizer == null) {
                VoxynLogger.e("ASR model unavailable", tag = "ASR")
                this@SherpaParakeetRecognizer.listener?.onError("ASR model unavailable")
                isRunning = false
                return@launch
            }
            captureAndRecognize(recognizer)
        }
        return true
    }

    override fun stop() {
        isRunning = false
        job?.cancel()
        releaseAudioRecord()
        // NOTE: Do NOT call vad?.release() here — captureAndRecognize owns the
        // native Silero VAD handle and releases it in its finally block once
        // acceptWaveform() has exited, preventing SIGSEGV crashes.
        listener = null
    }

    override suspend fun stopAndAwait(timeoutMs: Long): Boolean {
        val worker = job
        stop()
        val workerStopped = worker == null || withTimeoutOrNull(timeoutMs) { worker.join(); true } == true
        return workerStopped && audioRecord == null && vad == null
    }

    /** Audio session for optional effects managed by the owning voice service. */
    fun getAudioSessionId(): Int = audioRecord?.audioSessionId ?: -1

    private suspend fun CoroutineScope.captureAndRecognize(recognizer: OfflineRecognizer) {
        val vadEngine = createVad() ?: run {
            listener?.onError("VAD init failed")
            isRunning = false
            return
        }
        vad = vadEngine

        val record = createAudioRecord() ?: run {
            listener?.onError("AudioRecord init failed")
            isRunning = false
            return
        }
        audioRecord = record
        try {
            synchronized(audioRecordLock) {
                if (!isRunning || !isActive) return
                if (!ProcessMicrophoneLease.acquire(record)) {
                    throw IllegalStateException("Another recognizer still owns the microphone")
                }
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IllegalStateException("AudioRecord failed to enter recording state")
                }
            }
            listener?.onAudioSessionReady(record.audioSessionId)

            VoxynLogger.i("ASR: command capture started (mode=$captureMode)", "ASR")
            val sessionStartedAtMs = SystemClock.elapsedRealtime()
            var startTime = sessionStartedAtMs
            var speechNotified = false
            var consecutiveReadFailures = 0
            var routeReported = false
            var detectedAudioRoute = AudioRouteResolver.resolveCaptureRoute(record, context)
            listener?.onCaptureStats(RecognitionCaptureStats(audioRoute = detectedAudioRoute))
            val buffer = ShortArray(CHUNK_SAMPLES)

            val aggregatedTexts = mutableListOf<String>()
            val aggregatedFloats = ArrayList<Float>(SAMPLE_RATE * 4)
            var totalInferenceMs = 0L
            var lastSegmentEndedAtMs = 0L
            var vadSamplesTotal = 0L

            fun currentCaptureStats(capturedEndMs: Long = SystemClock.elapsedRealtime()): RecognitionCaptureStats {
                val vadMs = vadSamplesTotal * 1000L / SAMPLE_RATE
                val capturedMs = (capturedEndMs - sessionStartedAtMs).coerceAtLeast(vadMs)
                return RecognitionCaptureStats(
                    audioRoute = detectedAudioRoute,
                    capturedAudioDurationMs = capturedMs,
                    vadAudioDurationMs = vadMs
                )
            }

            fun emitAggregatedResult() {
                val mergedText = mergeTranscriptSegments(aggregatedTexts)
                if (mergedText.isNotEmpty()) {
                    val totalAudioMs = aggregatedFloats.size * 1000L / SAMPLE_RATE
                    val shortSamples = ShortArray(aggregatedFloats.size) { idx ->
                        (aggregatedFloats[idx] * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
                    }
                    listener?.onCaptureStats(currentCaptureStats())
                    VoxynLogger.i("ASR: transcript = \"$mergedText\"", "ASR")
                    listener?.onResult(mergedText, totalAudioMs, totalInferenceMs, shortSamples)
                }
            }

            while (isActive && isRunning) {
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) {
                    consecutiveReadFailures++
                    if (read < 0 || consecutiveReadFailures >= 30) {
                        throw IllegalStateException("Microphone read stalled (code=$read)")
                    }
                    delay(15L)
                    continue
                }
                consecutiveReadFailures = 0
                if (!routeReported) {
                    routeReported = true
                    detectedAudioRoute = AudioRouteResolver.resolveCaptureRoute(record, context)
                    listener?.onCaptureStats(currentCaptureStats())
                }
                val now = SystemClock.elapsedRealtime()

                val samples = FloatArray(read) { buffer[it] / 32768.0f }
                var energy = 0.0
                for (sample in samples) energy += sample * sample
                val rms = kotlin.math.sqrt(energy / read)
                listener?.onAudioLevel(if (rms > 0.0) (20.0 * kotlin.math.log10(rms)).toFloat() else -90f)
                vadEngine.acceptWaveform(samples)

                if (vadEngine.isSpeechDetected() && !speechNotified) {
                    speechNotified = true
                    VoxynLogger.i("ASR: speech detected", "ASR")
                    listener?.onSpeechDetected()
                }

                while (!vadEngine.empty()) {
                    val segment = vadEngine.front()
                    vadEngine.pop()
                    val segSamples = segment.samples
                    vadSamplesTotal += segSamples.size
                    val audioMs = segSamples.size * 1000L / SAMPLE_RATE
                    VoxynLogger.i("ASR: speech segment complete (audio duration = ${audioMs} ms)", "ASR")

                    val t0 = SystemClock.elapsedRealtime()
                    val text = runInference(recognizer, segSamples)
                    val inferenceMs = SystemClock.elapsedRealtime() - t0
                    totalInferenceMs += inferenceMs
                    VoxynLogger.i("ASR: inference completed in ${inferenceMs} ms", "ASR")

                    if (text.isNotBlank()) {
                        aggregatedTexts.add(text)
                        for (s in segSamples) aggregatedFloats.add(s)
                        lastSegmentEndedAtMs = SystemClock.elapsedRealtime()

                        val combinedSoFar = mergeTranscriptSegments(aggregatedTexts)
                        listener?.onPartial(combinedSoFar)

                        if (captureMode == CaptureMode.SINGLE_SEGMENT || shouldFinalizeImmediately(combinedSoFar)) {
                            emitAggregatedResult()
                            isRunning = false
                            return
                        }
                    } else if (aggregatedTexts.isEmpty()) {
                        // Noise that VAD treated as speech before any real words; keep waiting.
                        VoxynLogger.i("ASR: empty transcript — continuing listening", "ASR")
                        speechNotified = false
                        startTime = now
                    }
                }

                val hasBufferedTranscript = aggregatedTexts.isNotEmpty()
                if (hasBufferedTranscript &&
                    !vadEngine.isSpeechDetected() &&
                    now - lastSegmentEndedAtMs >= CONTINUATION_HOLD_MS
                ) {
                    emitAggregatedResult()
                    isRunning = false
                    return
                }

                if (!speechNotified && !hasBufferedTranscript && now - startTime >= SILENCE_TIMEOUT_MS) {
                    listener?.onCaptureStats(currentCaptureStats(now))
                    listener?.onNoSpeech()
                    isRunning = false
                    return
                }

                if (now - startTime >= MAX_SESSION_MS) {
                    if (hasBufferedTranscript) {
                        emitAggregatedResult()
                        isRunning = false
                        return
                    } else if (speechNotified) {
                        VoxynLogger.i("ASR: session cap reached — resetting segment", "ASR")
                        speechNotified = false
                        startTime = now
                    }
                }
                kotlinx.coroutines.yield()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            VoxynLogger.e("ASR capture failed: ${e.message}", tag = "ASR")
            listener?.onCaptureStats(
                RecognitionCaptureStats(
                    audioRoute = AudioRouteResolver.resolveCaptureRoute(record, context),
                    capturedAudioDurationMs = 0L,
                    vadAudioDurationMs = null
                )
            )
            listener?.onError(e.message ?: "Audio capture failed")
        } finally {
            // Natural completion must release the mic and native VAD on this thread.
            isRunning = false
            releaseAudioRecord()
            try { vadEngine.release() } catch (_: Exception) {}
            vad = null
        }
    }

    private fun runInference(recognizer: OfflineRecognizer, samples: FloatArray): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            try { stream.release() } catch (_: Exception) {}
        }
    }

    private fun createVad(): Vad? = runCatching {
        val vadConfig = VadModelConfig().apply {
            sampleRate = SAMPLE_RATE
            numThreads = 1
            provider = "cpu"
            sileroVadModelConfig = SileroVadModelConfig().apply {
                model = modelManager.file("silero_vad.onnx").absolutePath
                threshold = 0.58f
                minSilenceDuration = 0.45f
                minSpeechDuration = 0.20f
                maxSpeechDuration = 10f
                windowSize = 512
            }
        }
        Vad(assetManager = null, config = vadConfig)
    }.onFailure {
        VoxynLogger.e("ASR: VAD init failed: ${it.message}", tag = "ASR")
    }.getOrNull()

    private fun createAudioRecord(): AudioRecord? = runCatching {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("RECORD_AUDIO permission is not granted")
        }
        val bufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize * 4
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            try { record.release() } catch (_: Exception) {}
            null
        } else {
            record
        }
    }.onFailure {
        VoxynLogger.e("ASR: AudioRecord init failed: ${it.message}", tag = "ASR")
    }.getOrNull()

    private fun releaseAudioRecord(): Boolean = synchronized(audioRecordLock) {
        val record = audioRecord ?: return@synchronized true
        try {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
        } catch (e: Exception) {
            VoxynLogger.w("ASR: AudioRecord stop failed during release: ${e.message}", "ASR")
        }
        try {
            record.release()
            ProcessMicrophoneLease.release(record)
            if (audioRecord === record) audioRecord = null
            true
        } catch (e: Exception) {
            VoxynLogger.e("ASR: AudioRecord release failed; microphone ownership is unconfirmed: ${e.message}", tag = "ASR")
            false
        }
    }
}
