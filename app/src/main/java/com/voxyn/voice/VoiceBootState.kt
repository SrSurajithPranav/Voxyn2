package com.voxyn.voice

import android.content.Context

/** One SharedPreferences file keeps boot eligibility and terminal state in one atomic edit. */
internal object VoiceBootState {
    private const val FILE = "voxyn_voice_state"
    private const val LISTENING_ENABLED = "listening_enabled"
    private const val TERMINAL_UNAVAILABLE = "terminal_unavailable"

    @Synchronized
    fun set(context: Context, enabled: Boolean? = null, terminal: Boolean? = null): Boolean = try {
        val edit = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
        if (enabled != null) edit.putBoolean(LISTENING_ENABLED, enabled)
        if (terminal != null) edit.putBoolean(TERMINAL_UNAVAILABLE, terminal)
        edit.commit()
    } catch (_: Exception) { false }

    fun explicitStart(context: Context): Boolean = set(context, enabled = true, terminal = false)
    fun explicitStop(context: Context): Boolean = set(context, enabled = false)
    fun markTerminal(context: Context): Boolean = set(context, terminal = true)

    @Synchronized
    fun canRecover(context: Context): Boolean = try {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        VoiceRecoveryPolicy.canRecover(
            prefs.getBoolean(LISTENING_ENABLED, false),
            prefs.getBoolean(TERMINAL_UNAVAILABLE, false)
        )
    } catch (_: Exception) { false }
}

/** Pure fail-closed policy shared by boot and service recovery checks. */
internal object VoiceRecoveryPolicy {
    data class Snapshot(val listeningEnabled: Boolean?, val terminalUnavailable: Boolean?)

    fun canRecover(listeningEnabled: Boolean?, terminalUnavailable: Boolean?): Boolean =
        listeningEnabled == true && terminalUnavailable == false

    fun explicitStart() = Snapshot(listeningEnabled = true, terminalUnavailable = false)
    fun explicitStop(current: Snapshot) = current.copy(listeningEnabled = false)
    fun markTerminal(current: Snapshot) = current.copy(terminalUnavailable = true)
    fun bootRecovery(current: Snapshot) = current
}
