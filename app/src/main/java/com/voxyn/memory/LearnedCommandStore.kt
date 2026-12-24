package com.voxyn.memory

import com.voxyn.utils.VoxynLogger
import java.util.concurrent.ConcurrentHashMap

/**
 * Cached mapping from a normalized spoken phrase to the verified action and
 * parameters it resolved to, so repeated commands bypass LLM resolution in <5ms.
 */
data class LearnedCommand(
    val normalizedPhrase: String,
    val action: String,
    val params: Map<String, String> = emptyMap(),
    val hitCount: Int = 1,
    val lastUsedEpochMs: Long = System.currentTimeMillis()
)

/**
 * Pure, thread-safe in-memory cache of learned voice commands with bounded size.
 * Only store mappings whose execution succeeded and passed verification.
 */
class LearnedCommandStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clockMs: () -> Long = System::currentTimeMillis
) {

    private val entries = ConcurrentHashMap<String, LearnedCommand>()

    fun learn(rawPhrase: String, action: String, params: Map<String, String> = emptyMap()) {
        val key = normalizePhrase(rawPhrase)
        if (key.isBlank() || action.isBlank()) return

        val now = clockMs()
        val existing = entries[key]
        if (existing != null && existing.action == action && existing.params == params) {
            entries[key] = existing.copy(
                hitCount = existing.hitCount + 1,
                lastUsedEpochMs = now
            )
            return
        }

        if (entries.size >= maxEntries && existing == null) {
            evictLeastRecentlyUsed()
        }

        entries[key] = LearnedCommand(
            normalizedPhrase = key,
            action = action,
            params = params.toMap(),
            hitCount = 1,
            lastUsedEpochMs = now
        )
        VoxynLogger.i("Learned command '$key' -> $action", TAG)
    }

    fun lookup(rawPhrase: String): LearnedCommand? {
        val key = normalizePhrase(rawPhrase)
        if (key.isBlank()) return null
        val found = entries[key] ?: return null
        val updated = found.copy(
            hitCount = found.hitCount + 1,
            lastUsedEpochMs = clockMs()
        )
        entries[key] = updated
        return updated
    }

    fun forget(rawPhrase: String): Boolean =
        entries.remove(normalizePhrase(rawPhrase)) != null

    fun all(): List<LearnedCommand> =
        entries.values.sortedByDescending { it.lastUsedEpochMs }

    fun size(): Int = entries.size

    fun clear() {
        entries.clear()
    }

    private fun evictLeastRecentlyUsed() {
        val oldestKey = entries.values.minByOrNull { it.lastUsedEpochMs }?.normalizedPhrase ?: return
        entries.remove(oldestKey)
    }

    companion object {
        private const val TAG = "LEARNED_CMD"
        const val DEFAULT_MAX_ENTRIES = 200
        private val PUNCTUATION = Regex("[^\\p{L}\\p{N}\\s]")
        private val MULTI_SPACE = Regex("\\s+")

        fun normalizePhrase(raw: String): String =
            raw.lowercase()
                .replace(PUNCTUATION, " ")
                .replace(MULTI_SPACE, " ")
                .trim()
    }
}
