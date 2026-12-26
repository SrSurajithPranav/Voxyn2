package com.voxyn.memory

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.voxyn.utils.SimpleJson
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "voxyn_memory")

data class ExplicitMemory(
    val id: String,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val tags: List<String> = emptyList()
)

class MemoryRepository(private val context: Context) {

    // ─── Trust / Outcome Memory ──────────────────────────────────────────────

    suspend fun getTrustScore(action: String): Float {
        val success = getInt("${action}_success")
        val failure = getInt("${action}_failure")
        val total = success + failure
        return if (total == 0) 0.5f
        else (success.toFloat() / total).coerceIn(0.1f, 0.95f)
    }

    suspend fun recordOutcome(action: String, success: Boolean) {
        val key = if (success) "${action}_success" else "${action}_failure"
        val current = getInt(key)
        setInt(key, current + 1)
        VoxynLogger.i(
            "Memory: $action ${if (success) "✓" else "✗"} " +
            "trust=${getTrustScore(action)}", "MEMORY"
        )
    }

    // ─── Explicit User Notes & Facts ("remember that my gym is at 6 PM") ─────

    private val notesKey = stringPreferencesKey("memory_notes_json")
    private val preferencesKey = stringPreferencesKey("user_preferences_json")
    private val contactAliasesKey = stringPreferencesKey("contact_aliases_json")
    private val autoMemoryEnabledKey = booleanPreferencesKey("memory_auto_extract_enabled")

    private val contactAliasesCache = ConcurrentHashMap<String, String>()

    suspend fun isAutoMemoryEnabled(): Boolean = runCatching {
        context.dataStore.data.first()[autoMemoryEnabledKey] ?: true
    }.getOrDefault(true)

    suspend fun setAutoMemoryEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[autoMemoryEnabledKey] = enabled
        }
        VoxynLogger.i("Auto memory extraction enabled=$enabled", "MEMORY")
    }

    suspend fun saveNote(content: String) {
        val trimmed = content.trim()
        if (trimmed.isBlank()) return
        val current = notesList().toMutableList()
        if (current.any { it.equals(trimmed, ignoreCase = true) }) return
        current.add(trimmed)
        context.dataStore.edit { prefs ->
            prefs[notesKey] = SimpleJson.stringify(current)
        }
        VoxynLogger.i("Explicit memory saved: \"$trimmed\"", "MEMORY")
    }

    suspend fun notesList(): List<String> = runCatching {
        val raw = context.dataStore.data.first()[notesKey] ?: return emptyList()
        val parsed = SimpleJson.parse(raw) as? List<*> ?: return emptyList()
        parsed.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())

    suspend fun deleteNoteAt(index: Int): Boolean {
        val current = notesList().toMutableList()
        if (index !in current.indices) return false
        current.removeAt(index)
        context.dataStore.edit { prefs ->
            prefs[notesKey] = SimpleJson.stringify(current)
        }
        return true
    }

    suspend fun forgetAllNotes(): Int {
        val count = notesList().size
        if (count == 0) return 0
        context.dataStore.edit { prefs ->
            prefs[notesKey] = SimpleJson.stringify(emptyList<String>())
        }
        VoxynLogger.i("Cleared all $count explicit memory notes", "MEMORY")
        return count
    }

    /** Recalls explicit memories matching keywords or topic. */
    suspend fun recallNotes(topic: String): List<String> {
        val all = notesList()
        if (all.isEmpty()) return emptyList()
        val words = topic.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 }
        if (words.isEmpty()) return all
        return all.filter { note ->
            val n = note.lowercase()
            words.any { n.contains(it) }
        }
    }

    /** Removes explicit memories matching a given topic. Returns number of removed notes. */
    suspend fun forgetNotes(topic: String): Int {
        val current = notesList()
        if (current.isEmpty()) return 0

        val words = topic.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 }
        val remaining = if (words.isEmpty()) {
            emptyList()
        } else {
            current.filterNot { note ->
                val n = note.lowercase()
                words.any { n.contains(it) }
            }
        }

        val removedCount = current.size - remaining.size
        if (removedCount > 0) {
            context.dataStore.edit { prefs ->
                prefs[notesKey] = SimpleJson.stringify(remaining)
            }
            VoxynLogger.i("Forgot $removedCount memory notes matching '$topic'", "MEMORY")
        }
        return removedCount
    }

    /** Removes the most recently added memory note. Returns true if removed. */
    suspend fun forgetLast(): Boolean {
        val current = notesList().toMutableList()
        if (current.isEmpty()) return false
        val removed = current.removeLastOrNull()
        if (removed != null) {
            context.dataStore.edit { prefs ->
                prefs[notesKey] = SimpleJson.stringify(current)
            }
            VoxynLogger.i("Forgot last memory note: '$removed'", "MEMORY")
            return true
        }
        return false
    }

    // ─── Contact Aliases ("amma" -> "Amma Jio") ───────────────────────────────

    fun cachedContactAliases(): Map<String, String> = contactAliasesCache.toMap()

    suspend fun saveContactAlias(alias: String, contactName: String) {
        val cleanAlias = alias.trim().lowercase()
        val cleanTarget = contactName.trim()
        if (cleanAlias.isBlank() || cleanTarget.isBlank()) return
        val current = getContactAliases().toMutableMap()
        current[cleanAlias] = cleanTarget
        contactAliasesCache[cleanAlias] = cleanTarget
        context.dataStore.edit { prefs ->
            prefs[contactAliasesKey] = SimpleJson.stringify(current)
        }
        VoxynLogger.i("Saved contact alias: '$cleanAlias' -> '$cleanTarget'", "MEMORY")
    }

    suspend fun getContactAliases(): Map<String, String> = runCatching {
        val raw = context.dataStore.data.first()[contactAliasesKey] ?: return emptyMap()
        val obj = SimpleJson.parse(raw) as? Map<*, *> ?: return emptyMap()
        val parsed = buildMap {
            obj.forEach { (k, v) ->
                val key = k?.toString()?.trim()?.lowercase().orEmpty()
                val valStr = v?.toString()?.trim().orEmpty()
                if (key.isNotEmpty() && valStr.isNotEmpty()) put(key, valStr)
            }
        }
        contactAliasesCache.clear()
        contactAliasesCache.putAll(parsed)
        parsed
    }.getOrDefault(emptyMap())

    suspend fun removeContactAlias(alias: String): Boolean {
        val cleanAlias = alias.trim().lowercase()
        val current = getContactAliases().toMutableMap()
        if (current.remove(cleanAlias) == null) return false
        contactAliasesCache.remove(cleanAlias)
        context.dataStore.edit { prefs ->
            prefs[contactAliasesKey] = SimpleJson.stringify(current)
        }
        return true
    }

    // ─── User Preferences Memory ─────────────────────────────────────────────

    suspend fun setPreference(key: String, value: String) {
        val current = getAllPreferences().toMutableMap()
        current[key.trim().lowercase()] = value.trim()
        context.dataStore.edit { prefs ->
            prefs[preferencesKey] = SimpleJson.stringify(current)
        }
        VoxynLogger.i("Preference set: $key -> $value", "MEMORY")
    }

    suspend fun getPreference(key: String): String? {
        val all = getAllPreferences()
        return all[key.trim().lowercase()]
    }

    suspend fun getAllPreferences(): Map<String, String> = runCatching {
        val raw = context.dataStore.data.first()[preferencesKey] ?: return emptyMap()
        val obj = SimpleJson.parse(raw) as? Map<*, *> ?: return emptyMap()
        buildMap {
            obj.forEach { (k, v) ->
                val key = k?.toString().orEmpty()
                if (key.isNotEmpty() && v != null) put(key, v.toString())
            }
        }
    }.getOrDefault(emptyMap())

    // ─── DataStore Helpers ───────────────────────────────────────────────────

    private suspend fun getInt(key: String): Int {
        return context.dataStore.data.first()[intPreferencesKey(key)] ?: 0
    }

    private suspend fun setInt(key: String, value: Int) {
        context.dataStore.edit { prefs ->
            prefs[intPreferencesKey(key)] = value
        }
    }
}
