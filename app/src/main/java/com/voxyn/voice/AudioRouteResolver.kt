package com.voxyn.voice

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord

/**
 * Resolves the active input microphone route (`Built-in Mic`, `Bluetooth SCO`,
 * `Wired Headset`, `USB Audio`, etc.) without mutating audio routing state.
 */
object AudioRouteResolver {

    private const val TYPE_BLE_HEADSET_INT = 26 // AudioDeviceInfo.TYPE_BLE_HEADSET (API 31+)
    private const val TYPE_USB_HEADSET_INT = 22 // AudioDeviceInfo.TYPE_USB_HEADSET (API 26+)

    fun resolveCaptureRoute(audioRecord: AudioRecord?, context: Context? = null): String {
        val routed = runCatching { audioRecord?.routedDevice }.getOrNull()
        if (routed != null) {
            return formatDevice(routed.type, routed.productName)
        }
        val am = runCatching {
            context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull() ?: return "Built-in Mic (assumed)"

        val inputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrNull().orEmpty()
        @Suppress("DEPRECATION")
        if (am.isBluetoothScoOn) {
            val bt = inputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == TYPE_BLE_HEADSET_INT
            }
            return if (bt != null) formatDevice(bt.type, bt.productName) else "Bluetooth SCO"
        }

        val preferredExternal = inputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == TYPE_USB_HEADSET_INT ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == TYPE_BLE_HEADSET_INT
        }
        if (preferredExternal != null) {
            return formatDevice(preferredExternal.type, preferredExternal.productName)
        }

        val builtin = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (builtin != null) {
            return formatDevice(builtin.type, builtin.productName)
        }

        val firstInput = inputs.firstOrNull()
        return if (firstInput != null) formatDevice(firstInput.type, firstInput.productName) else "Built-in Mic"
    }

    internal fun formatDevice(type: Int, productName: CharSequence? = null): String {
        val base = describeAudioDeviceType(type)
        val label = productName?.toString()?.trim().orEmpty()
        return if (label.isNotEmpty() && !label.equals(base, ignoreCase = true)) {
            "$base ($label)"
        } else {
            base
        }
    }

    internal fun describeAudioDeviceType(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in Mic"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
        TYPE_BLE_HEADSET_INT -> "BLE Headset"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
        TYPE_USB_HEADSET_INT -> "USB Headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB Audio"
        AudioDeviceInfo.TYPE_TELEPHONY -> "Telephony"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "Line In"
        AudioDeviceInfo.TYPE_BUS -> "Audio Bus"
        else -> "Input ($type)"
    }
}
