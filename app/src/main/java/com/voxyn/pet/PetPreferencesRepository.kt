package com.voxyn.pet

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Persists companion character selection, wardrobe accessories, room theme, and motion/sound settings.
 */
class PetPreferencesRepository(
    private val preferences: DataStore<Preferences>,
    private val scope: CoroutineScope
) {
    private val _config = MutableStateFlow(PetWardrobeConfig())
    val config: StateFlow<PetWardrobeConfig> = _config.asStateFlow()

    init {
        scope.launch {
            preferences.data.collect { prefs ->
                _config.value = decode(prefs)
            }
        }
    }

    suspend fun selectCharacter(characterId: PetCharacterId) {
        preferences.edit { prefs ->
            prefs[KEY_CHARACTER] = characterId.id
        }
    }

    suspend fun selectColorTheme(themeId: String?) {
        preferences.edit { prefs ->
            if (themeId.isNullOrBlank()) prefs.remove(KEY_COLOR_THEME)
            else prefs[KEY_COLOR_THEME] = themeId
        }
    }

    suspend fun equipAccessory(slot: AccessorySlot, accessoryId: PetAccessoryId) {
        preferences.edit { prefs ->
            val current = decodeAccessories(prefs[KEY_ACCESSORIES]).toMutableMap()
            if (accessoryId == PetAccessoryId.NONE) {
                current.remove(slot)
            } else {
                current[slot] = accessoryId
            }
            prefs[KEY_ACCESSORIES] = encodeAccessories(current)
        }
    }

    suspend fun removeAccessory(slot: AccessorySlot) {
        equipAccessory(slot, PetAccessoryId.NONE)
    }

    suspend fun applyWardrobe(
        characterId: PetCharacterId,
        colorThemeId: String?,
        accessories: Map<AccessorySlot, PetAccessoryId>,
        roomThemeId: String
    ) {
        preferences.edit { prefs ->
            prefs[KEY_CHARACTER] = characterId.id
            if (colorThemeId.isNullOrBlank()) prefs.remove(KEY_COLOR_THEME)
            else prefs[KEY_COLOR_THEME] = colorThemeId
            prefs[KEY_ACCESSORIES] = encodeAccessories(accessories)
            prefs[KEY_ROOM_THEME] = roomThemeId
        }
    }

    suspend fun resetWardrobeToDefault() {
        preferences.edit { prefs ->
            prefs[KEY_CHARACTER] = PetCharacterId.VOXI.id
            prefs.remove(KEY_COLOR_THEME)
            prefs.remove(KEY_ACCESSORIES)
            prefs[KEY_ROOM_THEME] = PetRoomCatalog.COZY_STUDY.id
        }
    }

    suspend fun selectRoomTheme(themeId: String) {
        preferences.edit { prefs ->
            prefs[KEY_ROOM_THEME] = themeId
        }
    }

    suspend fun setRoomEnabled(enabled: Boolean) {
        preferences.edit { prefs -> prefs[KEY_ROOM_ENABLED] = enabled }
    }

    suspend fun setAnimationsEnabled(enabled: Boolean) {
        preferences.edit { prefs -> prefs[KEY_ANIMATIONS_ENABLED] = enabled }
    }

    suspend fun setReduceMotionOverride(reduce: Boolean) {
        preferences.edit { prefs -> prefs[KEY_REDUCE_MOTION] = reduce }
    }

    suspend fun setSoundEnabled(enabled: Boolean) {
        preferences.edit { prefs -> prefs[KEY_SOUND_ENABLED] = enabled }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        preferences.edit { prefs -> prefs[KEY_HAPTICS_ENABLED] = enabled }
    }

    private fun decode(prefs: Preferences): PetWardrobeConfig {
        val characterId = PetCharacterId.fromId(prefs[KEY_CHARACTER])
        val colorThemeId = prefs[KEY_COLOR_THEME]
        val accessories = decodeAccessories(prefs[KEY_ACCESSORIES])
        val roomThemeId = prefs[KEY_ROOM_THEME] ?: PetRoomCatalog.COZY_STUDY.id
        return PetWardrobeConfig(
            characterId = characterId,
            colorThemeId = colorThemeId,
            equippedAccessories = accessories,
            roomThemeId = roomThemeId,
            roomEnabled = prefs[KEY_ROOM_ENABLED] ?: true,
            animationsEnabled = prefs[KEY_ANIMATIONS_ENABLED] ?: true,
            reduceMotionOverride = prefs[KEY_REDUCE_MOTION] ?: false,
            soundEnabled = prefs[KEY_SOUND_ENABLED] ?: false,
            hapticsEnabled = prefs[KEY_HAPTICS_ENABLED] ?: true
        )
    }

    private fun encodeAccessories(map: Map<AccessorySlot, PetAccessoryId>): String =
        map.entries
            .filter { it.value != PetAccessoryId.NONE }
            .joinToString(",") { "${it.key.name}:${it.value.id}" }

    private fun decodeAccessories(raw: String?): Map<AccessorySlot, PetAccessoryId> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<AccessorySlot, PetAccessoryId>()
        raw.split(",").forEach { entry ->
            val parts = entry.split(":")
            if (parts.size == 2) {
                val slot = runCatching { AccessorySlot.valueOf(parts[0]) }.getOrNull()
                val acc = PetAccessoryId.fromId(parts[1])
                if (slot != null && acc != null && acc != PetAccessoryId.NONE) {
                    result[slot] = acc
                }
            }
        }
        return result
    }

    private companion object {
        val KEY_CHARACTER = stringPreferencesKey("pet_character_id")
        val KEY_COLOR_THEME = stringPreferencesKey("pet_color_theme_id")
        val KEY_ACCESSORIES = stringPreferencesKey("pet_equipped_accessories")
        val KEY_ROOM_THEME = stringPreferencesKey("pet_room_theme_id")
        val KEY_ROOM_ENABLED = booleanPreferencesKey("pet_room_enabled")
        val KEY_ANIMATIONS_ENABLED = booleanPreferencesKey("pet_animations_enabled")
        val KEY_REDUCE_MOTION = booleanPreferencesKey("pet_reduce_motion")
        val KEY_SOUND_ENABLED = booleanPreferencesKey("pet_sound_enabled")
        val KEY_HAPTICS_ENABLED = booleanPreferencesKey("pet_haptics_enabled")
    }
}
