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
    private val modelManager: ParakeetModelManager
) : SpeechRecognizerEngine {

    companion object {
        private const val SAMPLE_RATE        = 16000
        private const val SILENCE_TIMEOUT_MS = 8_000L   // no speech at all → give up
        private const val MAX_SESSION_MS     = 20_000L  // hard cap per listen
        private const val CHUNK_SAMPLES      = 512      // 32 ms at 16 kHz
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
    private var echoCanceler: android.media.audiofx.AcousticEchoCanceler? = null
    private var noiseSuppressor: android.media.audiofx.NoiseSuppressor? = null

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

            VoxynLogger.i("ASR: command capture started", "ASR")
            var startTime = SystemClock.elapsedRealtime()
            var speechNotified = false
            var consecutiveReadFailures = 0
            val buffer = ShortArray(CHUNK_SAMPLES)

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
                val audioMs = segSamples.size * 1000L / SAMPLE_RATE
                VoxynLogger.i("ASR: speech segment complete (audio duration = ${audioMs} ms)", "ASR")

                VoxynLogger.i("ASR: inference started", "ASR")
                val t0 = SystemClock.elapsedRealtime()
                val text = runInference(recognizer, segSamples)
                val inferenceMs = SystemClock.elapsedRealtime() - t0
                VoxynLogger.i("ASR: inference completed in ${inferenceMs} ms", "ASR")

                if (text.isNotBlank()) {
                    VoxynLogger.i("ASR: transcript = \"$text\"", "ASR")
                    val shortSamples = ShortArray(segSamples.size) {
                        (segSamples[it] * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
                    }
                    listener?.onResult(text, audioMs, inferenceMs, shortSamples)
                    isRunning = false
                    return
                } else {
                    // Noise that VAD treated as speech but the model heard nothing.
                    VoxynLogger.i("ASR: empty transcript — continuing continuous listening", "ASR")
                    speechNotified = false
                    startTime = now
                }
            }

            if (speechNotified && now - startTime >= MAX_SESSION_MS) {
                VoxynLogger.i("ASR: session cap reached — resetting segment", "ASR")
                speechNotified = false
                startTime = now
            }
                kotlinx.coroutines.yield()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            VoxynLogger.e("ASR capture failed: ${e.message}", tag = "ASR")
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
            runCatching {
                if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = android.media.audiofx.AcousticEchoCanceler.create(record.audioSessionId)?.apply {
                        enabled = true
                        VoxynLogger.i("AcousticEchoCanceler enabled on mic session", "ASR")
                    }
                }
                if (android.media.audiofx.NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = android.media.audiofx.NoiseSuppressor.create(record.audioSessionId)?.apply {
                        enabled = true
                        VoxynLogger.i("NoiseSuppressor enabled on mic session", "ASR")
                    }
                }
            }
            record
        }
    }.onFailure {
        VoxynLogger.e("ASR: AudioRecord init failed: ${it.message}", tag = "ASR")
    }.getOrNull()

    private fun releaseAudioRecord(): Boolean = synchronized(audioRecordLock) {
        try { echoCanceler?.release() } catch (_: Exception) {}
        echoCanceler = null
        try { noiseSuppressor?.release() } catch (_: Exception) {}
        noiseSuppressor = null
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
