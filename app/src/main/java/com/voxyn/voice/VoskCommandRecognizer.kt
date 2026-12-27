package com.voxyn.voice

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.voxyn.apps.AppCatalog
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Recognizer

/**
 * VoskCommandRecognizer — fallback command STT using the bundled small Vosk
 * model, kept so VOXYN still understands commands while the Parakeet model is
 * being downloaded (or if it fails). Same behavior as the old in-service Vosk
 * path: grammar-biased dictation, 8 s silence timeout, 1.2 s endpoint silence.
 */
class VoskCommandRecognizer(
    private val modelProvider: VoskModelProvider,
    private val appCatalog: AppCatalog,
    private val standbyWakeMode: Boolean = false
) : SpeechRecognizerEngine {

    companion object {
        private const val SAMPLE_RATE           = 16000
        private const val SILENCE_TIMEOUT_MS    = 8_000L
        private const val ENDPOINT_SILENCE_MS   = 650L
        private const val STANDBY_ENDPOINT_MS   = 500L

        private val COMMAND_WORDS = listOf(
            "open", "launch", "start", "stop", "turn", "on", "off", "enable", "disable",
            "set", "change", "adjust", "increase", "decrease", "raise", "lower", "volume",
            "up", "down", "louder", "quieter", "mute", "unmute", "silent", "vibrate", "ringer",
            "normal", "mode", "flashlight", "light", "torch", "wifi", "wi", "fi",
            "bluetooth", "brightness", "screen", "screenshot", "capture", "lock", "phone",
            "location", "gps", "mobile", "data", "cellular", "internet", "network", "hotspot",
            "tethering", "airplane", "aeroplane", "flight", "nfc", "sync", "auto", "rotate",
            "rotation", "portrait", "landscape", "dark", "night", "theme", "battery", "saver",
            "saving", "power", "level", "percentage", "charge", "charging", "do", "not",
            "disturb", "dnd", "quiet", "focus", "driving", "workout", "study", "meeting",
            "morning", "sleep", "wake", "standby", "pause", "resume", "listening", "listen",
            "bye", "goodbye", "settings", "quick", "recents", "split", "clear", "dismiss",
            "close", "photo", "picture", "selfie", "video", "record", "camera", "maps",
            "call", "message", "messages", "send", "whatsapp", "sms", "play", "next", "previous",
            "music", "song", "track", "navigate", "navigation", "direction", "directions", "alarm",
            "timer", "minute", "minutes", "second", "seconds", "hour", "hours", "clock",
            "am", "pm", "date", "today", "tomorrow", "time", "what", "who", "when", "where", "how",
            "why", "is", "are", "your", "you", "my", "name", "weather", "news", "hello", "hi",
            "hey", "thanks", "thank", "welcome", "help", "please", "okay", "ok", "yes", "no",
            "cancel", "go", "back", "home", "work", "scroll", "swipe", "read", "notifications",
            "remember", "forget", "save", "and", "then", "the", "for", "me", "to", "it", "that",
            "this", "with", "in", "of", "from", "wanna", "want", "voxyn",
            // Real dictionary words Vosk's en-us model emits for "voxyn"
            "vaccine", "boxing", "box", "fox", "vixen", "oxygen", "locks", "option", "walk", "sin", "works"
        )

        private val NUMBER_WORDS = listOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight",
            "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
            "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty",
            "fifty", "sixty", "seventy", "eighty", "ninety", "hundred", "thousand",
            "percent", "degrees"
        )

        private val COMMAND_PHRASES = listOf(
            "hey voxyn", "hi voxyn", "okay voxyn",
            "turn off", "turn off voxyn", "stop listening", "go to sleep", "sleep voxyn",
            "turn on bluetooth", "turn off bluetooth",
            "turn on wifi", "turn off wifi",
            "turn on location", "turn off location",
            "turn on gps", "turn off gps",
            "turn on mobile data", "turn off mobile data",
            "turn on cellular data", "turn off cellular data",
            "turn on hotspot", "turn off hotspot",
            "turn on airplane mode", "turn off airplane mode",
            "turn on flight mode", "turn off flight mode",
            "turn on dark mode", "turn off dark mode",
            "turn on battery saver", "turn off battery saver",
            "turn on do not disturb", "turn off do not disturb",
            "turn on auto rotate", "turn off auto rotate",
            "turn on nfc", "turn off nfc",
            "turn on flashlight", "turn off flashlight", "turn on torch", "turn off torch",
            "set volume to thirty percent", "set volume to fifty percent", "set volume",
            "increase volume", "decrease volume", "mute volume", "unmute volume",
            "battery percentage", "what is my battery",
            "what is the weather today", "what is the weather", "weather today",
            "what time is it", "what is the time",
            "open youtube", "open settings", "open camera", "open whatsapp", "open spotify",
            "open instagram", "open insta", "open telegram", "open maps",
            "take a screenshot", "take a photo", "lock screen", "lock phone",
            "play music", "pause music", "next track", "previous track",
            "set a timer", "set an alarm", "stop timer", "cancel alarm",
            "go back", "go home", "scroll down", "scroll up",
            "read notifications", "clear notifications", "type", "send"
        )
    }

    @Volatile
    override var isRunning = false
        private set

    private var listener: SpeechRecognizerEngine.Listener? = null
    @Volatile private var job: Job? = null
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var audioRecord: AudioRecord? = null
    private val audioRecordLock = Any()

    override fun start(listener: SpeechRecognizerEngine.Listener): Boolean {
        if (isRunning || audioRecord != null || job?.isCompleted == false) return false
        if (!modelProvider.hasRecordAudioPermission()) {
            VoxynLogger.e("ASR: RECORD_AUDIO permission missing for Vosk", tag = "ASR")
            return false
        }
        this.listener = listener
        isRunning = true
        job = scope.launch {
            val model = modelProvider.getModel()
            if (!isRunning || !isActive) return@launch
            if (model == null) {
                VoxynLogger.e("ASR: Vosk model unavailable", tag = "ASR")
                this@VoskCommandRecognizer.listener?.onError("Vosk model unavailable")
                isRunning = false
                return@launch
            }
            captureAndRecognize(model)
        }
        return true
    }

    override fun stop() {
        isRunning = false
        job?.cancel()
        releaseAudioRecord()
        listener = null
    }

    override suspend fun stopAndAwait(timeoutMs: Long): Boolean {
        val worker = job
        stop()
        val workerStopped = worker == null || withTimeoutOrNull(timeoutMs) { worker.join(); true } == true
        return workerStopped && audioRecord == null
    }

    /** Audio session for optional effects managed by the owning voice service. */
    fun getAudioSessionId(): Int = audioRecord?.audioSessionId ?: -1

    private suspend fun CoroutineScope.captureAndRecognize(model: org.vosk.Model) {
        val record = createAudioRecord() ?: run {
            listener?.onError("AudioRecord init failed")
            isRunning = false
            return
        }
        audioRecord = record
        listener?.onAudioSessionReady(record.audioSessionId)

        var recognizer: Recognizer? = null
        try {
            val activeRecognizer = Recognizer(model, SAMPLE_RATE.toFloat(), buildCommandGrammar())
            recognizer = activeRecognizer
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

        VoxynLogger.i("ASR: Vosk fallback capture started (8s silence timeout)", "ASR")
        val startTime = System.currentTimeMillis()
        var lastSpeechTime = startTime
        var hadSpeech = false
        var finalText: String? = null
        var lastPartial = ""
        var consecutiveReadFailures = 0
        var routeReported = false
        var detectedAudioRoute = AudioRouteResolver.resolveCaptureRoute(record, modelProvider.permissionContext)
        listener?.onCaptureStats(RecognitionCaptureStats(audioRoute = detectedAudioRoute, vadAudioDurationMs = null))
        val buffer = ShortArray(
            AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
        )
        val capturedAudio = ArrayList<Short>(48000)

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
                detectedAudioRoute = AudioRouteResolver.resolveCaptureRoute(record, modelProvider.permissionContext)
                listener?.onCaptureStats(RecognitionCaptureStats(audioRoute = detectedAudioRoute, vadAudioDurationMs = null))
            }
            val now = System.currentTimeMillis()

            var energy = 0.0
            for (i in 0 until read) {
                val sample = buffer[i] / 32768.0
                energy += sample * sample
            }
            val rms = kotlin.math.sqrt(energy / read)
            listener?.onAudioLevel(if (rms > 0.0) (20.0 * kotlin.math.log10(rms)).toFloat() else -90f)

            if (capturedAudio.size < 160_000) {
                for (i in 0 until read) {
                    capturedAudio.add(buffer[i])
                }
            }

            if (activeRecognizer.acceptWaveForm(buffer, read)) {
                val text = JSONObject(activeRecognizer.result).optString("text", "").trim()
                if (text.isNotEmpty()) {
                    finalText = text
                    VoxynLogger.i("ASR: Vosk final: \"$text\"", "ASR")
                    break
                }
            } else {
                val partial = JSONObject(activeRecognizer.getPartialResult()).optString("partial", "").trim()
                if (partial.isNotEmpty()) {
                    // Crucial: Only reset the silence timer when NEW partial speech arrives.
                    // Resetting on every tick with an unchanged partial causes the loop to hang.
                    if (partial != lastPartial) {
                        lastPartial = partial
                        lastSpeechTime = now
                        hadSpeech = true
                        listener?.onPartial(partial)
                    }
                }
            }

            val endpointSilenceMs = if (standbyWakeMode) STANDBY_ENDPOINT_MS else ENDPOINT_SILENCE_MS
            if (hadSpeech && now - lastSpeechTime >= endpointSilenceMs) {
                val epText = runCatching {
                    JSONObject(activeRecognizer.result).optString("text", "").trim()
                }.getOrDefault("")
                if (epText.isNotEmpty()) {
                    finalText = epText
                }
                break
            }
            if (!hadSpeech && now - startTime >= SILENCE_TIMEOUT_MS) {
                break
            }
            delay(20L)
        }

            // Flush final decoder result if finalText was not yet obtained
            if (finalText.isNullOrEmpty()) {
                val flushed = runCatching {
                    JSONObject(activeRecognizer.finalResult).optString("text", "").trim()
                }.getOrDefault("")
                if (flushed.isNotEmpty()) {
                    finalText = flushed
                }
            }

            val capturedMs = (System.currentTimeMillis() - startTime).coerceAtLeast(capturedAudio.size * 1000L / SAMPLE_RATE)
            listener?.onCaptureStats(
                RecognitionCaptureStats(
                    audioRoute = detectedAudioRoute,
                    capturedAudioDurationMs = capturedMs,
                    vadAudioDurationMs = null
                )
            )

            val best = finalText ?: lastPartial.takeIf { it.isNotEmpty() }
            val meaningful = best?.replace("[unk]", "")?.trim()
            if (!meaningful.isNullOrBlank()) {
                val duration = capturedAudio.size * 1000L / SAMPLE_RATE
                val samples = ShortArray(capturedAudio.size) { capturedAudio[it] }
                VoxynLogger.i("ASR: transcript = \"$meaningful\"", "ASR")
                listener?.onResult(meaningful, duration, 0L, samples)
            } else {
                listener?.onNoSpeech()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            VoxynLogger.e("ASR: Vosk capture failed: ${e.message}", tag = "ASR")
            listener?.onCaptureStats(
                RecognitionCaptureStats(
                    audioRoute = AudioRouteResolver.resolveCaptureRoute(record, modelProvider.permissionContext),
                    capturedAudioDurationMs = 0L,
                    vadAudioDurationMs = null
                )
            )
            listener?.onError(e.message ?: "Vosk capture failed")
        } finally {
            isRunning = false
            try { recognizer?.close() } catch (_: Exception) {}
            releaseAudioRecord()
        }
    }

    /** Grammar-biased word and phrase list so the small Vosk model hears VOXYN vocabulary. */
    private fun buildCommandGrammar(): String = runCatching {
        val words = linkedSetOf<String>()
        words.add("[unk]")
        words.addAll(COMMAND_PHRASES)
        words.addAll(COMMAND_WORDS)
        words.addAll(NUMBER_WORDS)
        words.addAll(appCatalog.grammarTerms())
        val arr = JSONArray()
        words.forEach { arr.put(it) }
        arr.toString()
    }.getOrElse {
        VoxynLogger.e("Vosk command grammar build failed: ${it.message}", tag = "ASR")
        """["[unk]", "open", "turn", "on", "off", "set", "voxyn"]"""
    }

    private fun createAudioRecord(): AudioRecord? = runCatching {
        if (ContextCompat.checkSelfPermission(modelProvider.permissionContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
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
