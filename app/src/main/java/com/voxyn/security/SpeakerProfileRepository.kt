package com.voxyn.security

import android.content.Context
import com.voxyn.utils.VoxynLogger
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Manages persistence for up to 5 enrolled speaker profiles.
 * Profiles are stored locally in app-private storage (filesDir/speaker_profiles.json).
 */
class SpeakerProfileRepository(
    private val context: Context? = null,
    private val baseDir: File? = null
) {

    companion object {
        const val MAX_PROFILES = 25
        const val MAX_SAMPLES_PER_PROFILE = 25
        private const val PROFILES_FILE = "speaker_profiles.json"
        const val OWNER_ID = "owner"
    }

    private val profiles = CopyOnWriteArrayList<SpeakerProfile>()
    private val legacyNames = CopyOnWriteArrayList<String>()

    init {
        loadProfiles()
    }

    fun getAllProfiles(): List<SpeakerProfile> = profiles.toList()

    fun getLegacyProfileNamesNeedingUpgrade(): List<String> = legacyNames.toList()

    fun hasLegacyProfilesNeedingUpgrade(): Boolean = legacyNames.isNotEmpty()

    fun getProfile(id: String): SpeakerProfile? = profiles.firstOrNull { it.id == id }

    fun getOwnerProfile(): SpeakerProfile? = profiles.firstOrNull { it.isOwner }

    fun isEnrolled(): Boolean = profiles.isNotEmpty()

    @Synchronized
    fun enrollProfile(profile: SpeakerProfile): Boolean {
        if (profiles.size >= MAX_PROFILES && !profiles.any { it.id == profile.id }) {
            VoxynLogger.w("Cannot enroll speaker: maximum of $MAX_PROFILES profiles reached", "SPEAKER")
            return false
        }
        profiles.removeAll { it.id == profile.id }
        profiles.add(profile)
        legacyNames.removeAll { it.equals(profile.name, ignoreCase = true) }
        saveProfiles()
        VoxynLogger.i("Speaker enrolled: \"${profile.name}\" (id=${profile.id}, isOwner=${profile.isOwner})", "SPEAKER")
        return true
    }

    @Synchronized
    fun addSampleToProfile(profileId: String, newVoiceprint: FloatArray): Boolean {
        val existing = profiles.firstOrNull { it.id == profileId } ?: return false
        val currentSamples = existing.sampleVoiceprints.toMutableList()
        if (currentSamples.size >= MAX_SAMPLES_PER_PROFILE) {
            currentSamples.removeAt(0)
        }
        currentSamples.add(newVoiceprint)

        // Compute centroid voiceprint across all samples
        val centroid = FloatArray(SpeakerVerifier.EMBEDDING_DIM)
        for (sample in currentSamples) {
            for (i in 0 until SpeakerVerifier.EMBEDDING_DIM) {
                centroid[i] += sample[i]
            }
        }
        var norm = 0f
        for (i in 0 until SpeakerVerifier.EMBEDDING_DIM) {
            centroid[i] /= currentSamples.size.toFloat()
            norm += centroid[i] * centroid[i]
        }
        norm = kotlin.math.sqrt(norm)
        if (norm > 1e-6f) {
            for (i in 0 until SpeakerVerifier.EMBEDDING_DIM) centroid[i] /= norm
        }

        val updated = existing.copy(
            voiceprint = centroid,
            sampleVoiceprints = currentSamples
        )
        profiles.removeAll { it.id == profileId }
        profiles.add(updated)
        saveProfiles()
        VoxynLogger.i("Added sample to profile '$profileId' (total samples: ${currentSamples.size})", "SPEAKER")
        return true
    }

    @Synchronized
    fun removeProfile(id: String): Boolean {
        val removed = profiles.removeAll { it.id == id }
        if (removed) {
            saveProfiles()
            VoxynLogger.i("Speaker profile removed: $id", "SPEAKER")
        }
        return removed
    }

    @Synchronized
    fun clearProfiles() {
        profiles.clear()
        legacyNames.clear()
        saveProfiles()
        VoxynLogger.i("All speaker profiles cleared", "SPEAKER")
    }

    private fun getStorageFile(): File =
        if (baseDir != null) File(baseDir, PROFILES_FILE)
        else File(context?.filesDir ?: File("."), PROFILES_FILE)

    private fun loadProfiles() {
        val file = getStorageFile()
        if (!file.exists()) {
            return
        }
        try {
            val jsonStr = file.readText(Charsets.UTF_8)
            val arr = com.voxyn.utils.SimpleJson.parseArray(jsonStr) ?: return
            profiles.clear()
            legacyNames.clear()
            for (obj in arr) {
                val id = obj["id"] as? String ?: continue
                val name = obj["name"] as? String ?: continue
                val isOwner = obj["isOwner"] as? Boolean ?: false
                val enrolledAt = (obj["enrolledAtMs"] as? Number)?.toLong() ?: System.currentTimeMillis()
                val pitch = (obj["pitch"] as? Number)?.toFloat() ?: 1.0f
                val speechRate = (obj["speechRate"] as? Number)?.toFloat() ?: 1.0f
                val timbre = (obj["timbre"] as? String) ?: if (pitch > 1.05f) "female" else "male"
                val vpVersion = (obj["voiceprintVersion"] as? Number)?.toInt() ?: 1
                if (vpVersion < SpeakerVerifier.VOICEPRINT_VERSION) {
                    legacyNames.add(name)
                    VoxynLogger.w("Speaker profile '$name' uses v$vpVersion format — flagged for quick re-enrollment to v${SpeakerVerifier.VOICEPRINT_VERSION}", "SPEAKER")
                    continue
                }
                val vpList = obj["voiceprint"] as? List<*> ?: continue
                val voiceprint = FloatArray(vpList.size) { idx -> (vpList[idx] as? Number)?.toFloat() ?: 0f }
                if (voiceprint.size != SpeakerVerifier.EMBEDDING_DIM) {
                    legacyNames.add(name)
                    VoxynLogger.w("Legacy ${voiceprint.size}-dim profile '$name' flagged for re-enrollment", "SPEAKER")
                    continue
                }

                val samples = mutableListOf<FloatArray>()
                val samplesJson = obj["samples"] as? List<*>
                if (samplesJson != null) {
                    for (rawSample in samplesJson) {
                        val sList = rawSample as? List<*> ?: continue
                        if (sList.size == SpeakerVerifier.EMBEDDING_DIM) {
                            samples.add(FloatArray(sList.size) { idx -> (sList[idx] as? Number)?.toFloat() ?: 0f })
                        }
                    }
                }
                if (samples.isEmpty()) {
                    samples.add(voiceprint)
                }

                profiles.add(SpeakerProfile(id, name, isOwner, voiceprint, enrolledAt, pitch, speechRate, timbre, samples, vpVersion))
            }
            VoxynLogger.i("Loaded ${profiles.size} enrolled speaker profiles", "SPEAKER")
        } catch (e: Exception) {
            VoxynLogger.e("Failed to load speaker profiles: ${e.message}", tag = "SPEAKER")
        }
    }

    private fun saveProfiles() {
        try {
            val serialized = profiles.map { p ->
                linkedMapOf(
                    "id" to p.id,
                    "name" to p.name,
                    "isOwner" to p.isOwner,
                    "enrolledAtMs" to p.enrolledAtMs,
                    "pitch" to p.pitch.toDouble(),
                    "speechRate" to p.speechRate.toDouble(),
                    "timbre" to p.timbre,
                    "voiceprintVersion" to p.voiceprintVersion,
                    "voiceprint" to p.voiceprint.map { it.toDouble() },
                    "samples" to p.sampleVoiceprints.map { sample -> sample.map { it.toDouble() } }
                )
            }
            getStorageFile().writeText(com.voxyn.utils.SimpleJson.stringify(serialized), Charsets.UTF_8)
        } catch (e: Exception) {
            VoxynLogger.e("Failed to save speaker profiles: ${e.message}", tag = "SPEAKER")
        }
    }
}
