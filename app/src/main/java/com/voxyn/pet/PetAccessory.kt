package com.voxyn.pet

enum class AccessorySlot(val label: String) {
    HAT("Hat"),
    GLASSES("Glasses"),
    SCARF("Neck"),
    AURA("Detail")
}

enum class PetAccessoryId(val id: String, val displayName: String, val slot: AccessorySlot) {
    NONE("none", "None", AccessorySlot.HAT),
    CAP_CYAN("cap_cyan", "Sky Cap", AccessorySlot.HAT),
    BEANIE_COZY("beanie_cozy", "Cozy Beanie", AccessorySlot.HAT),
    CROWN_STAR("crown_star", "Star Crown", AccessorySlot.HAT),
    HEADPHONES("headphones", "Tiny Cans", AccessorySlot.HAT),
    GLASSES_ROUND("glasses_round", "Round Glasses", AccessorySlot.GLASSES),
    SHADES_COOL("shades_cool", "Cool Shades", AccessorySlot.GLASSES),
    SCARF_WARM("scarf_warm", "Warm Scarf", AccessorySlot.SCARF),
    BOWTIE_MINT("bowtie_mint", "Mint Bowtie", AccessorySlot.SCARF),
    SPARKLE_HALO("sparkle_halo", "Starlight", AccessorySlot.AURA),
    SPROUT_FLOWER("sprout_flower", "Bloom", AccessorySlot.AURA);

    companion object {
        fun fromId(raw: String?): PetAccessoryId? =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) }
    }
}

data class PetRoomTheme(
    val id: String,
    val displayName: String,
    val wallTopArgb: Int,
    val wallBottomArgb: Int,
    val floorArgb: Int,
    val accentArgb: Int,
    val hasRainOption: Boolean = false
)

object PetThemeCatalog {
    val VOXYN_CYAN = PetCharacters.VOXI.defaultTheme
    val SUNSET_AMBER = PetCharacters.PIP.defaultTheme
    val FOREST_MINT = PetCharacters.NORI.defaultTheme

    val LAVENDER_DUSK = PetColorTheme(
        id = "lavender_dusk",
        displayName = "Lavender Dusk",
        bodyTopArgb = 0xFFE2C6FF.toInt(),
        bodyMidArgb = 0xFFB07EFF.toInt(),
        bodyBottomArgb = 0xFF673AB7.toInt(),
        rimArgb = 0xFFF3E8FF.toInt(),
        cheekArgb = 0xFFFF8AB8.toInt(),
        eyeArgb = 0xFF1F0D3D.toInt(),
        accentArgb = 0xFFCE93D8.toInt()
    )

    val MIDNIGHT_STAR = PetColorTheme(
        id = "midnight_star",
        displayName = "Midnight Star",
        bodyTopArgb = 0xFF9FB8FF.toInt(),
        bodyMidArgb = 0xFF4C6EF5.toInt(),
        bodyBottomArgb = 0xFF1E2B6F.toInt(),
        rimArgb = 0xFFDCE6FF.toInt(),
        cheekArgb = 0xFFFF8DA1.toInt(),
        eyeArgb = 0xFF0A102E.toInt(),
        accentArgb = 0xFF74C0FC.toInt()
    )

    val all: List<PetColorTheme> = listOf(
        VOXYN_CYAN,
        SUNSET_AMBER,
        FOREST_MINT,
        LAVENDER_DUSK,
        MIDNIGHT_STAR
    )

    fun byId(id: String?, fallback: PetColorTheme = VOXYN_CYAN): PetColorTheme =
        all.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: fallback
}

object PetRoomCatalog {
    val COZY_STUDY = PetRoomTheme(
        id = "cozy_study",
        displayName = "Cozy Study",
        wallTopArgb = 0xFF121C28.toInt(),
        wallBottomArgb = 0xFF1A2838.toInt(),
        floorArgb = 0xFF233242.toInt(),
        accentArgb = 0xFF80DEEA.toInt()
    )

    val NIGHT_OBSERVATORY = PetRoomTheme(
        id = "night_observatory",
        displayName = "Observatory",
        wallTopArgb = 0xFF0A1024.toInt(),
        wallBottomArgb = 0xFF151F3E.toInt(),
        floorArgb = 0xFF1B2749.toInt(),
        accentArgb = 0xFFFFD54F.toInt()
    )

    val SUNLIT_LOFT = PetRoomTheme(
        id = "sunlit_loft",
        displayName = "Warm Loft",
        wallTopArgb = 0xFF251E2A.toInt(),
        wallBottomArgb = 0xFF342A36.toInt(),
        floorArgb = 0xFF423540.toInt(),
        accentArgb = 0xFFFFB74D.toInt()
    )

    val RAINY_WINDOW = PetRoomTheme(
        id = "rainy_window",
        displayName = "Rainy Window",
        wallTopArgb = 0xFF0F1A22.toInt(),
        wallBottomArgb = 0xFF182934.toInt(),
        floorArgb = 0xFF213542.toInt(),
        accentArgb = 0xFF64B5F6.toInt(),
        hasRainOption = true
    )

    val all: List<PetRoomTheme> = listOf(
        COZY_STUDY,
        NIGHT_OBSERVATORY,
        SUNLIT_LOFT,
        RAINY_WINDOW
    )

    fun byId(id: String?): PetRoomTheme =
        all.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: COZY_STUDY
}

object PetAccessoryCatalog {
    val all: List<PetAccessoryId> = PetAccessoryId.entries.filter { it != PetAccessoryId.NONE }

    fun forSlot(slot: AccessorySlot): List<PetAccessoryId> =
        all.filter { it.slot == slot }
}

/**
 * Persisted wardrobe & preference configuration.
 */
data class PetWardrobeConfig(
    val characterId: PetCharacterId = PetCharacterId.VOXI,
    val colorThemeId: String? = null, // null = use character's default theme
    val equippedAccessories: Map<AccessorySlot, PetAccessoryId> = emptyMap(),
    val roomThemeId: String = PetRoomCatalog.COZY_STUDY.id,
    val roomEnabled: Boolean = true,
    val animationsEnabled: Boolean = true,
    val reduceMotionOverride: Boolean = false,
    val soundEnabled: Boolean = false, // Disabled by default per privacy/quiet-first policy
    val hapticsEnabled: Boolean = true,
    val bondXp: Int = 0,
    val streakDays: Int = 0,
    val completedTasksCount: Int = 0,
    val lastCareDayEpochDay: Long = -1L
)
