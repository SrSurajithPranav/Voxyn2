package com.voxyn.security

/**
 * An enrolled speaker profile.
 * VOXYN supports up to 5 enrolled profiles (including the primary owner).
 */
data class SpeakerProfile(
    val id: String,
    val name: String,
    val isOwner: Boolean,
    val voiceprint: FloatArray,
    val enrolledAtMs: Long = System.currentTimeMillis(),
    val pitch: Float = 1.0f,
    val speechRate: Float = 1.0f,
    val timbre: String = "male",
    val sampleVoiceprints: List<FloatArray> = listOf(voiceprint),
    val voiceprintVersion: Int = SpeakerVerifier.VOICEPRINT_VERSION
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SpeakerProfile) return false
        return id == other.id && name == other.name && isOwner == other.isOwner
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + isOwner.hashCode()
        return result
    }
}
