package com.voxyn.gesture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import com.voxyn.utils.VoxynLogger
import com.voxyn.voice.VoiceInputService
import kotlin.math.sqrt

enum class GestureEvent {
    SHAKE_TO_WAKE,
    FLIP_FACE_DOWN_SLEEP
}

/**
 * Pure hysteresis detector for accelerometer gestures so sensor math is
 * unit-testable on JVM without hardware sensors.
 */
internal class AccelerometerGestureDetector(
    private val shakeThresholdMps2: Float = 20.5f,
    private val shakeWindowMs: Long = 900L,
    private val cooldownMs: Long = 2_500L
) {
    private var firstShakeMs: Long = 0L
    private var lastTriggerMs: Long = 0L
    private var wasFaceUp: Boolean = false
    private var faceDownFrames: Int = 0

    fun onSample(x: Float, y: Float, z: Float, nowMs: Long): GestureEvent? {
        if (lastTriggerMs > 0L && nowMs - lastTriggerMs < cooldownMs) {
            return null
        }

        // Flip-to-standby: device was face-up (z > +7.5) and is now held face-down (z < -8.0)
        if (z > 7.5f) {
            wasFaceUp = true
            faceDownFrames = 0
        } else if (wasFaceUp && z < -8.0f) {
            faceDownFrames++
            if (faceDownFrames >= 2) {
                wasFaceUp = false
                faceDownFrames = 0
                lastTriggerMs = nowMs
                return GestureEvent.FLIP_FACE_DOWN_SLEEP
            }
        } else if (z > -6.0f) {
            faceDownFrames = 0
        }

        // Double-peak shake detection to reject accidental single bumps
        val magnitude = sqrt(x * x + y * y + z * z)
        if (magnitude >= shakeThresholdMps2) {
            if (firstShakeMs == 0L || nowMs - firstShakeMs > shakeWindowMs) {
                firstShakeMs = nowMs
            } else if (nowMs - firstShakeMs >= 120L) {
                firstShakeMs = 0L
                lastTriggerMs = nowMs
                return GestureEvent.SHAKE_TO_WAKE
            }
        }
        return null
    }
}

class GestureListenerService : Service(), SensorEventListener {

    private var sensorManager: SensorManager? = null
    private val detector = AccelerometerGestureDetector()

    companion object {
        const val CHANNEL_ID = "voxyn_gesture"
        const val NOTIF_ID   = 3004
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIF_ID, buildNotification())
        val mgr = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accel = mgr?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (mgr != null && accel != null) {
            sensorManager = mgr
            mgr.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
            VoxynLogger.i("GestureListenerService listening to accelerometer (shake=wake, flip=sleep)", "GESTURE")
        } else {
            VoxynLogger.w("GestureListenerService: accelerometer sensor unavailable on this device", "GESTURE")
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor?.type != Sensor.TYPE_ACCELEROMETER || event.values.size < 3) return
        val triggered = detector.onSample(
            event.values[0],
            event.values[1],
            event.values[2],
            System.currentTimeMillis()
        ) ?: return

        when (triggered) {
            GestureEvent.SHAKE_TO_WAKE -> {
                VoxynLogger.i("Gesture detected: SHAKE_TO_WAKE", "GESTURE")
                runCatching {
                    val intent = Intent(this, VoiceInputService::class.java).apply {
                        action = VoiceInputService.ACTION_START_LISTENING
                        putExtra(VoiceInputService.EXTRA_ACTIVATE_MODE, true)
                    }
                    startForegroundService(intent)
                }
            }
            GestureEvent.FLIP_FACE_DOWN_SLEEP -> {
                VoxynLogger.i("Gesture detected: FLIP_FACE_DOWN_SLEEP", "GESTURE")
                runCatching {
                    val intent = Intent(this, VoiceInputService::class.java).apply {
                        action = VoiceInputService.ACTION_STOP_LISTENING
                    }
                    startService(intent)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { sensorManager?.unregisterListener(this) }
        sensorManager = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("VOXYN").setContentText("Gesture detection active (shake to wake)")
            .setSmallIcon(android.R.drawable.ic_dialog_info).build()

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "VOXYN Gestures", NotificationManager.IMPORTANCE_MIN)
                        .apply { setShowBadge(false) }
                )
        }
    }
}
