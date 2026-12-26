package com.voxyn.execution.capabilities

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import com.voxyn.core.ActionStep
import com.voxyn.core.PhaseResult
import com.voxyn.core.VerificationOutcome
import com.voxyn.execution.Capability
import com.voxyn.execution.CapabilityRisk
import com.voxyn.perception.VoxynAccessibilityService
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

class SystemCapability(
    private val context: Context
) : Capability {

    override val id: String = "system"

    override val supportedActions: Set<String> = setOf(
        "WIFI_ON",
        "WIFI_OFF",
        "BLUETOOTH_ON",
        "BLUETOOTH_OFF",
        "VOLUME_UP",
        "VOLUME_DOWN",
        "SET_VOLUME",
        "SILENT_MODE",
        "VIBRATE_MODE",
        "NORMAL_MODE",
        "FLASHLIGHT_ON",
        "FLASHLIGHT_OFF",
        "BRIGHTNESS_UP",
        "BRIGHTNESS_DOWN",
        "AIRPLANE_ON",
        "AIRPLANE_OFF",
        "BATTERY_SAVER_ON",
        "BATTERY_STATUS",
        "SCREENSHOT",
        "LOCK_PHONE",
        "VOLUME_MAX",
        "VOLUME_MIN",
        "MUTE",
        "UNMUTE",
        "OPEN_SETTINGS",
        "OPEN_WIFI_SETTINGS",
        "OPEN_BLUETOOTH_SETTINGS",
        "HOTSPOT_ON",
        "HOTSPOT_OFF",
        "LOCATION_ON",
        "LOCATION_OFF",
        "MOBILE_DATA_ON",
        "MOBILE_DATA_OFF"
    )

    override val riskLevel: CapabilityRisk = CapabilityRisk.LOW

    override val requiredPermissions: Set<String> = emptySet()

    override val requiresNetwork: Boolean = false

    private val audioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    private val notificationManager by lazy {
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    }

    private val cameraManager by lazy {
        context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    }

    private val wifiManager by lazy {
        context.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    }

    private val powerManager by lazy {
        context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }

    private val locationManager by lazy {
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    }

    private val torchStates = ConcurrentHashMap<String, Boolean>()
    @Volatile private var torchCallbackRegistered = false
    @Volatile private var lastVolumeBefore: Int? = null
    @Volatile private var lastVolumeTarget: Int? = null
    @Volatile private var lastBrightnessTarget: Int? = null
    @Volatile private var lastTorchCameraId: String? = null
    @Volatile private var lastGlobalActionType: String? = null
    @Volatile private var lastGlobalActionSucceeded: Boolean = false

    private fun ensureTorchCallback() {
        if (torchCallbackRegistered) return
        val cm = cameraManager ?: return
        runCatching {
            val handler = Looper.getMainLooper()?.let { Handler(it) }
            cm.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        torchStates[cameraId] = enabled
                    }

                    override fun onTorchModeUnavailable(cameraId: String) {
                        torchStates.remove(cameraId)
                    }
                },
                handler
            )
            torchCallbackRegistered = true
        }
    }

    override suspend fun execute(step: ActionStep): PhaseResult<String> {
        VoxynLogger.i("System capability executing: ${step.actionType}", "CAPABILITY")

        return try {
            when (step.actionType) {
                "WIFI_ON", "WIFI_OFF" -> openWifiSettings()
                "BLUETOOTH_ON", "BLUETOOTH_OFF" -> openBluetoothSettings()

                "VOLUME_UP" -> {
                    val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
                    lastVolumeBefore = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    lastVolumeTarget = null
                    am.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_RAISE,
                        AudioManager.FLAG_SHOW_UI
                    )
                    PhaseResult.Success("Volume increased")
                }

                "VOLUME_DOWN" -> {
                    val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
                    lastVolumeBefore = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    lastVolumeTarget = null
                    am.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI
                    )
                    PhaseResult.Success("Volume decreased")
                }

                "SET_VOLUME" -> {
                    val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
                    val rawLevel = step.params["level"] ?: step.params["percent"] ?: "50"
                    val percent = when (rawLevel.lowercase()) {
                        "zero" -> 0
                        "ten" -> 10
                        "twenty" -> 20
                        "thirty" -> 30
                        "forty" -> 40
                        "fifty" -> 50
                        "sixty" -> 60
                        "seventy" -> 70
                        "eighty" -> 80
                        "ninety" -> 90
                        "hundred" -> 100
                        else -> rawLevel.toIntOrNull() ?: 50
                    }
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val target = ((percent / 100f) * max).toInt().coerceIn(0, max)
                    lastVolumeBefore = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    lastVolumeTarget = target
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                    PhaseResult.Success("Volume set to $percent percent")
                }

                "SILENT_MODE" -> silentMode()

                "VIBRATE_MODE" -> {
                    val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
                    am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    PhaseResult.Success("Vibrate mode enabled")
                }

                "NORMAL_MODE" -> {
                    val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    PhaseResult.Success("Normal mode enabled")
                }

                "VOLUME_MAX" -> {
                    val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    lastVolumeBefore = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    lastVolumeTarget = max
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                    PhaseResult.Success("Volume set to maximum")
                }

                "VOLUME_MIN" -> {
                    val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
                    lastVolumeBefore = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    lastVolumeTarget = 1
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, 1, AudioManager.FLAG_SHOW_UI)
                    PhaseResult.Success("Volume set to minimum")
                }

                "MUTE" -> {
                    val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
                    lastVolumeBefore = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    lastVolumeTarget = 0
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    PhaseResult.Success("Volume muted")
                }

                "UNMUTE" -> {
                    val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
                    lastVolumeBefore = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    lastVolumeTarget = null
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    PhaseResult.Success("Volume unmuted")
                }

                "OPEN_SETTINGS" -> {
                    val intent = Intent(Settings.ACTION_SETTINGS).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                    context.startActivity(intent)
                    PhaseResult.Success("Settings opened")
                }

                "OPEN_WIFI_SETTINGS" -> openWifiSettings()
                "OPEN_BLUETOOTH_SETTINGS" -> openBluetoothSettings()

                "FLASHLIGHT_ON" -> {
                    val cm = cameraManager ?: return PhaseResult.Failure("Camera service unavailable")
                    ensureTorchCallback()
                    val cameraId = cm.cameraIdList.firstOrNull()
                        ?: return PhaseResult.Failure("No camera flash available")
                    lastTorchCameraId = cameraId
                    cm.setTorchMode(cameraId, true)
                    torchStates[cameraId] = true
                    PhaseResult.Success("Flashlight turned on")
                }

                "FLASHLIGHT_OFF" -> {
                    val cm = cameraManager ?: return PhaseResult.Failure("Camera service unavailable")
                    ensureTorchCallback()
                    val cameraId = cm.cameraIdList.firstOrNull()
                        ?: return PhaseResult.Failure("No camera flash available")
                    lastTorchCameraId = cameraId
                    cm.setTorchMode(cameraId, false)
                    torchStates[cameraId] = false
                    PhaseResult.Success("Flashlight turned off")
                }

                "BRIGHTNESS_UP" -> {
                    val current = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                    val newLevel = (current + 50).coerceAtMost(255)
                    if (Settings.System.canWrite(context)) {
                        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, newLevel)
                        lastBrightnessTarget = newLevel
                        PhaseResult.Success("Brightness increased")
                    } else {
                        lastBrightnessTarget = null
                        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        context.startActivity(intent)
                        PhaseResult.Success("Please grant write settings permission for brightness")
                    }
                }

                "BRIGHTNESS_DOWN" -> {
                    val current = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                    val newLevel = (current - 50).coerceAtLeast(20)
                    if (Settings.System.canWrite(context)) {
                        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, newLevel)
                        lastBrightnessTarget = newLevel
                        PhaseResult.Success("Brightness decreased")
                    } else {
                        lastBrightnessTarget = null
                        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        context.startActivity(intent)
                        PhaseResult.Success("Please grant write settings permission for brightness")
                    }
                }

                "AIRPLANE_ON", "AIRPLANE_OFF" -> openAirplaneSettings()
                "BATTERY_SAVER_ON" -> openBatterySettings()
                "LOCATION_ON", "LOCATION_OFF" -> {
                    val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(intent)
                    PhaseResult.Success("Location settings opened")
                }
                "MOBILE_DATA_ON", "MOBILE_DATA_OFF" -> {
                    val intent = Intent(Settings.ACTION_DATA_ROAMING_SETTINGS).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    try {
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        })
                    }
                    PhaseResult.Success("Mobile data settings opened")
                }
                "HOTSPOT_ON", "HOTSPOT_OFF" -> {
                    val intent = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(intent)
                    PhaseResult.Success("Tethering & Hotspot settings opened")
                }

                "BATTERY_STATUS" -> {
                    val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                    val level = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                    if (level >= 0) {
                        PhaseResult.Success("Battery is at $level%")
                    } else {
                        openBatterySettings()
                    }
                }

                "SCREENSHOT" -> {
                    val accessibility = VoxynAccessibilityService.instance
                    if (accessibility != null) {
                        val success = accessibility.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                        lastGlobalActionType = "SCREENSHOT"
                        lastGlobalActionSucceeded = success
                        if (success) PhaseResult.Success("Screenshot taken")
                        else PhaseResult.Failure("Screenshot action failed")
                    } else {
                        lastGlobalActionType = "SCREENSHOT"
                        lastGlobalActionSucceeded = false
                        PhaseResult.Failure("Accessibility Service needed for screenshot")
                    }
                }

                "LOCK_PHONE" -> {
                    val accessibility = VoxynAccessibilityService.instance
                    if (accessibility != null) {
                        val success = accessibility.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                        lastGlobalActionType = "LOCK_PHONE"
                        lastGlobalActionSucceeded = success
                        if (success) PhaseResult.Success("Phone locked")
                        else PhaseResult.Failure("Lock screen action failed")
                    } else {
                        lastGlobalActionType = "LOCK_PHONE"
                        lastGlobalActionSucceeded = false
                        PhaseResult.Failure("Accessibility Service needed to lock phone")
                    }
                }

                else -> PhaseResult.Failure("Unsupported system action: ${step.actionType}", canFallback = false)
            }
        } catch (e: Exception) {
            VoxynLogger.e("System capability failed: ${e.message}", e, "CAPABILITY")
            PhaseResult.Failure(e.message ?: "System action failed", canFallback = true)
        }
    }

    override suspend fun verify(step: ActionStep, executionResult: String): VerificationOutcome {
        return runCatching {
            when (step.actionType) {
                "VOLUME_UP" -> verifyVolumeAdjust(raise = true)
                "VOLUME_DOWN" -> verifyVolumeAdjust(raise = false)
                "SET_VOLUME", "VOLUME_MAX", "VOLUME_MIN" -> verifyVolumeTarget()
                "MUTE" -> {
                    val am = audioManager ?: return@runCatching VerificationOutcome.Unverified
                    if (am.isStreamMute(AudioManager.STREAM_MUSIC) || am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                        VerificationOutcome.Success
                    } else VerificationOutcome.PartialSuccess
                }
                "UNMUTE" -> {
                    val am = audioManager ?: return@runCatching VerificationOutcome.Unverified
                    if (!am.isStreamMute(AudioManager.STREAM_MUSIC)) VerificationOutcome.Success
                    else VerificationOutcome.PartialSuccess
                }
                "SILENT_MODE" -> {
                    val am = audioManager ?: return@runCatching VerificationOutcome.Unverified
                    if (am.ringerMode == AudioManager.RINGER_MODE_SILENT) VerificationOutcome.Success
                    else if (executionResult.contains("permission", ignoreCase = true) || executionResult.contains("grant", ignoreCase = true)) VerificationOutcome.Unverified
                    else VerificationOutcome.PartialSuccess
                }
                "VIBRATE_MODE" -> {
                    val am = audioManager ?: return@runCatching VerificationOutcome.Unverified
                    if (am.ringerMode == AudioManager.RINGER_MODE_VIBRATE) VerificationOutcome.Success
                    else VerificationOutcome.PartialSuccess
                }
                "NORMAL_MODE" -> {
                    val am = audioManager ?: return@runCatching VerificationOutcome.Unverified
                    if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) VerificationOutcome.Success
                    else VerificationOutcome.PartialSuccess
                }
                "FLASHLIGHT_ON", "FLASHLIGHT_OFF" -> {
                    val id = lastTorchCameraId ?: return@runCatching VerificationOutcome.Unverified
                    val expected = step.actionType == "FLASHLIGHT_ON"
                    delay(40L)
                    when (torchStates[id]) {
                        expected -> VerificationOutcome.Success
                        !expected -> VerificationOutcome.PartialSuccess
                        else -> VerificationOutcome.Unverified
                    }
                }
                "BRIGHTNESS_UP", "BRIGHTNESS_DOWN" -> {
                    val expected = lastBrightnessTarget ?: return@runCatching VerificationOutcome.Unverified
                    val actual = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
                    if (actual == expected) VerificationOutcome.Success else VerificationOutcome.PartialSuccess
                }
                "BATTERY_STATUS" -> {
                    if (executionResult.contains("%")) VerificationOutcome.Success
                    else VerificationOutcome.Unverified
                }
                "BATTERY_SAVER_ON" -> {
                    val pm = powerManager ?: return@runCatching VerificationOutcome.Unverified
                    if (pm.isPowerSaveMode) VerificationOutcome.Success else VerificationOutcome.Unverified
                }
                "LOCATION_ON", "LOCATION_OFF" -> {
                    val lm = locationManager ?: return@runCatching VerificationOutcome.Unverified
                    val enabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        lm.isLocationEnabled
                    } else {
                        @Suppress("DEPRECATION")
                        lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
                    }
                    val wantOn = step.actionType == "LOCATION_ON"
                    if (enabled == wantOn) VerificationOutcome.Success else VerificationOutcome.Unverified
                }
                "AIRPLANE_ON", "AIRPLANE_OFF" -> {
                    val state = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, -1)
                    val wantOn = if (step.actionType == "AIRPLANE_ON") 1 else 0
                    if (state == wantOn) VerificationOutcome.Success else VerificationOutcome.Unverified
                }
                "WIFI_ON", "WIFI_OFF" -> {
                    val enabled = wifiManager?.isWifiEnabled
                    if (enabled != null) {
                        if (step.actionType == "WIFI_ON" && enabled) VerificationOutcome.Success
                        else if (step.actionType == "WIFI_OFF" && !enabled) VerificationOutcome.Success
                        else VerificationOutcome.Unverified
                    } else VerificationOutcome.Unverified
                }
                "BLUETOOTH_ON", "BLUETOOTH_OFF" -> {
                    @Suppress("DEPRECATION")
                    val bt = BluetoothAdapter.getDefaultAdapter()?.isEnabled
                    if (bt != null) {
                        if (step.actionType == "BLUETOOTH_ON" && bt) VerificationOutcome.Success
                        else if (step.actionType == "BLUETOOTH_OFF" && !bt) VerificationOutcome.Success
                        else VerificationOutcome.Unverified
                    } else VerificationOutcome.Unverified
                }
                "SCREENSHOT", "LOCK_PHONE" -> {
                    if (lastGlobalActionType == step.actionType && lastGlobalActionSucceeded) VerificationOutcome.Success
                    else VerificationOutcome.Failure
                }
                "OPEN_SETTINGS", "OPEN_WIFI_SETTINGS", "OPEN_BLUETOOTH_SETTINGS" -> {
                    val fg = VoxynAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
                    if (fg == "com.android.settings") VerificationOutcome.Success else VerificationOutcome.Unverified
                }
                else -> VerificationOutcome.Unverified
            }
        }.getOrDefault(VerificationOutcome.Unverified)
    }

    private fun verifyVolumeAdjust(raise: Boolean): VerificationOutcome {
        val am = audioManager ?: return VerificationOutcome.Unverified
        val before = lastVolumeBefore ?: return VerificationOutcome.Unverified
        val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return when {
            raise && (current > before || (before >= max && current == max)) -> VerificationOutcome.Success
            !raise && (current < before || (before <= 0 && current == 0)) -> VerificationOutcome.Success
            else -> VerificationOutcome.PartialSuccess
        }
    }

    private fun verifyVolumeTarget(): VerificationOutcome {
        val am = audioManager ?: return VerificationOutcome.Unverified
        val target = lastVolumeTarget ?: return VerificationOutcome.Unverified
        val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        return if (kotlin.math.abs(current - target) <= 1) VerificationOutcome.Success
        else VerificationOutcome.PartialSuccess
    }

    private fun openWifiSettings(): PhaseResult<String> {
        val intent = Intent(Settings.Panel.ACTION_WIFI).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        return PhaseResult.Success("WiFi settings opened")
    }

    private fun openBluetoothSettings(): PhaseResult<String> {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        return PhaseResult.Success("Bluetooth settings opened")
    }

    private fun silentMode(): PhaseResult<String> {
        return try {
            val nm = notificationManager ?: return PhaseResult.Failure("Notification service unavailable")
            val am = audioManager ?: return PhaseResult.Failure("Audio service unavailable")
            if (nm.isNotificationPolicyAccessGranted) {
                am.ringerMode = AudioManager.RINGER_MODE_SILENT
                PhaseResult.Success("Silent mode enabled")
            } else {
                val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
                PhaseResult.Success("Please grant notification policy access")
            }
        } catch (e: Exception) {
            PhaseResult.Failure("Silent mode failed: ${e.message}", canFallback = true)
        }
    }

    private fun openAirplaneSettings(): PhaseResult<String> {
        val intent = Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        return PhaseResult.Success("Airplane mode settings opened")
    }

    private fun openBatterySettings(): PhaseResult<String> {
        val intent = Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        return PhaseResult.Success("Battery settings opened")
    }
}
