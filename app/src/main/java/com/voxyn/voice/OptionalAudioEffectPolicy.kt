package com.voxyn.voice

internal enum class OptionalEffectState { ENABLED, UNAVAILABLE, FAILED }

internal data class OptionalEffectAttempt<T>(
    val effect: T?,
    val state: OptionalEffectState,
    val reason: String? = null
)

internal fun <T : Any> attemptOptionalEffect(
    isAvailable: () -> Boolean,
    create: () -> T?,
    enable: (T) -> Unit
): OptionalEffectAttempt<T> {
    return try {
        if (!isAvailable()) {
            OptionalEffectAttempt(null, OptionalEffectState.UNAVAILABLE, "not supported")
        } else {
            val effect = create()
            if (effect == null) {
                OptionalEffectAttempt(null, OptionalEffectState.FAILED, "creation returned null")
            } else {
                try {
                    enable(effect)
                    OptionalEffectAttempt(effect, OptionalEffectState.ENABLED)
                } catch (e: Exception) {
                    OptionalEffectAttempt(effect, OptionalEffectState.FAILED, "enable failed: ${e.message}")
                }
            }
        }
    } catch (e: Exception) {
        OptionalEffectAttempt(null, OptionalEffectState.FAILED, "creation or availability failed: ${e.message}")
    }
}

internal fun <T> releaseOptionalEffect(
    effect: T?,
    release: (T) -> Unit,
    clear: () -> Unit,
    onFailure: (String) -> Unit
) {
    try {
        if (effect != null) release(effect)
    } catch (e: Exception) {
        onFailure(e.message ?: e.javaClass.simpleName)
    } finally {
        clear()
    }
}
