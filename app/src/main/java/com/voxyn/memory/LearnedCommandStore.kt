package com.voxyn.memory

import com.voxyn.utils.SimpleJson
import com.voxyn.utils.VoxynLogger
import java.io.File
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
 * Thread-safe cache of learned voice commands with bounded LRU eviction and
 * optional local file persistence (SimpleJson).
 * Only store mappings whose execution succeeded and passed verification.
 */
class LearnedCommandStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val storageFile: File? = null
) {

    private val entries = ConcurrentHashMap<String, LearnedCommand>()
    private val ioLock = Any()

    init {
        loadFromDisk()
    }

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
            persistToDisk()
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
        persistToDisk()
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

    fun forget(rawPhrase: String): Boolean {
        val removed = entries.remove(normalizePhrase(rawPhrase)) != null
        if (removed) persistToDisk()
        return removed
    }

    fun all(): List<LearnedCommand> =
        entries.values.sortedByDescending { it.lastUsedEpochMs }

    fun size(): Int = entries.size

    fun clear() {
        entries.clear()
        persistToDisk()
    }

    private fun evictLeastRecentlyUsed() {
        val oldestKey = entries.values.minByOrNull { it.lastUsedEpochMs }?.normalizedPhrase ?: return
        entries.remove(oldestKey)
    }

    private fun loadFromDisk() {
        val file = storageFile ?: return
        if (!file.exists()) return
        synchronized(ioLock) {
            runCatching {
                val raw = file.readText()
                if (raw.isBlank()) return
                val list = SimpleJson.parse(raw) as? List<*> ?: return
                val loaded = mutableListOf<LearnedCommand>()
                for (item in list) {
                    val map = item as? Map<*, *> ?: continue
                    val phrase = map["phrase"]?.toString()?.let(::normalizePhrase).orEmpty()
                    val action = map["action"]?.toString()?.trim().orEmpty()
                    if (phrase.isBlank() || action.isBlank()) continue
                    val rawParams = map["params"] as? Map<*, *>
                    val params = buildMap {
                        rawParams?.forEach { (k, v) ->
                            val pk = k?.toString().orEmpty()
                            if (pk.isNotEmpty() && v != null) put(pk, v.toString())
                        }
                    }
                    val hitCount = (map["hitCount"] as? Number)?.toInt()?.coerceAtLeast(1) ?: 1
                    val lastUsed = (map["lastUsedEpochMs"] as? Number)?.toLong() ?: clockMs()
                    loaded.add(LearnedCommand(phrase, action, params, hitCount, lastUsed))
                }
                loaded.sortedByDescending { it.lastUsedEpochMs }
                    .take(maxEntries)
                    .forEach { entries[it.normalizedPhrase] = it }
            }.onFailure {
                VoxynLogger.w("Could not load learned commands: ${it.message}", TAG)
            }
        }
    }

    private fun persistToDisk() {
        val file = storageFile ?: return
        synchronized(ioLock) {
            runCatching {
                file.parentFile?.mkdirs()
                val snapshot = entries.values
                    .sortedByDescending { it.lastUsedEpochMs }
                    .take(maxEntries)
                    .map { cmd ->
                        mapOf(
                            "phrase" to cmd.normalizedPhrase,
                            "action" to cmd.action,
                            "params" to cmd.params,
                            "hitCount" to cmd.hitCount,
                            "lastUsedEpochMs" to cmd.lastUsedEpochMs
                        )
                    }
                file.writeText(SimpleJson.stringify(snapshot))
            }.onFailure {
                VoxynLogger.w("Could not persist learned commands: ${it.message}", TAG)
            }
        }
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
