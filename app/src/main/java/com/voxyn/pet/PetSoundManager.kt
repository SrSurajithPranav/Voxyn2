package com.voxyn.pet

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

enum class PetSoundEffect {
    GENTLE_TAP,
    SURPRISE,
    HAPPY_REACTION,
    YAWN,
    SUCCESS
}

/**
 * Lightweight synthesized companion sound & haptic feedback manager.
 * Disabled by default for sound, respects ringer mode, never plays over TTS, and never touches mic capture.
 */
class PetSoundManager(
    private val context: Context,
    private val scope: CoroutineScope
) {
    @Volatile
    private var lastPlayedMs: Long = 0L

    fun play(
        effect: PetSoundEffect,
        state: PetPresentationState
    ) {
        if (state.hapticsEnabled) {
            triggerHaptic(effect)
        }
        if (!state.soundEnabled || state.isSpeaking) return
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager != null && audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) return

        val now = System.currentTimeMillis()
        if (now - lastPlayedMs < MIN_INTERVAL_MS) return
        lastPlayedMs = now

        scope.launch(Dispatchers.IO) {
            playTone(effect)
        }
    }

    private fun triggerHaptic(effect: PetSoundEffect) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            val durationMs = when (effect) {
                PetSoundEffect.GENTLE_TAP -> 14L
                PetSoundEffect.SURPRISE -> 22L
                PetSoundEffect.HAPPY_REACTION -> 26L
                PetSoundEffect.SUCCESS -> 32L
                PetSoundEffect.YAWN -> 18L
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(durationMs)
            }
        }
    }

    private fun playTone(effect: PetSoundEffect) {
        val sampleRate = 22050
        val (startHz, endHz, durationMs) = when (effect) {
            PetSoundEffect.GENTLE_TAP -> Triple(520f, 620f, 75)
            PetSoundEffect.SURPRISE -> Triple(480f, 780f, 110)
            PetSoundEffect.HAPPY_REACTION -> Triple(587f, 880f, 150)
            PetSoundEffect.YAWN -> Triple(420f, 280f, 220)
            PetSoundEffect.SUCCESS -> Triple(659f, 988f, 170)
        }
        val numSamples = (sampleRate * durationMs) / 1000
        val samples = ShortArray(numSamples)
        for (i in 0 until numSamples) {
            val t = i.toFloat() / numSamples
            val freq = startHz + (endHz - startHz) * t
            val envelope = sin(PI * t).toFloat()
            val sample = sin(2.0 * PI * freq * i / sampleRate) * envelope * 0.22
            samples[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        var track: AudioTrack? = null
        try {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(numSamples * 2)

            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            track.write(samples, 0, samples.size)
            track.play()
            Thread.sleep(durationMs.toLong() + 30L)
        } catch (e: Exception) {
            VoxynLogger.d("Pet sound playback skipped: ${e.message}", "PET")
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }

    private companion object {
        const val MIN_INTERVAL_MS = 650L
    }
}
