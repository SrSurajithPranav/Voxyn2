package com.voxyn.pet

/**
 * Identifies an original VOXYN companion character.
 */
enum class PetCharacterId(val id: String) {
    VOXI("voxi"),
    PIP("pip"),
    NORI("nori");

    companion object {
        fun fromId(raw: String?): PetCharacterId =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: VOXI
    }
}

/**
 * Distinct ear/sprout silhouette style for each original character.
 */
enum class PetEarStyle {
    CLOUD_SPROUT,
    ASTRO_TUFT,
    LEAF_BUD
}

/**
 * Lightweight personality trait weights in [0f, 1f].
 */
data class PetPersonalityProfile(
    val playfulness: Float = 0.65f,
    val calmness: Float = 0.72f,
    val curiosity: Float = 0.78f,
    val affection: Float = 0.75f,
    val sleepiness: Float = 0.25f
) {
    fun coerce(): PetPersonalityProfile = copy(
        playfulness = playfulness.coerceIn(0f, 1f),
        calmness = calmness.coerceIn(0f, 1f),
        curiosity = curiosity.coerceIn(0f, 1f),
        affection = affection.coerceIn(0f, 1f),
        sleepiness = sleepiness.coerceIn(0f, 1f)
    )
}

/**
 * ARGB color palette for a pet character or theme override.
 */
data class PetColorTheme(
    val id: String,
    val displayName: String,
    val bodyTopArgb: Int,
    val bodyMidArgb: Int,
    val bodyBottomArgb: Int,
    val rimArgb: Int,
    val cheekArgb: Int,
    val eyeArgb: Int,
    val accentArgb: Int
)

/**
 * Character-specific animation tuning so each pet feels distinct while sharing one renderer.
 */
data class PetAnimationTuning(
    val breathCycleMs: Long = 3200L,
    val breathAmplitude: Float = 0.045f,
    val minBlinkIntervalMs: Long = 2600L,
    val maxBlinkIntervalMs: Long = 5800L,
    val bounceSpringScale: Float = 1.0f,
    val idleLookChance: Float = 0.42f,
    val sleepyAfterIdleMs: Long = 45_000L
)

/**
 * Extensible character contract allowing multiple original VOXYN companions.
 */
data class PetCharacterDefinition(
    val id: PetCharacterId,
    val displayName: String,
    val tagline: String,
    val earStyle: PetEarStyle,
    val defaultTheme: PetColorTheme,
    val defaultPersonality: PetPersonalityProfile,
    val animationTuning: PetAnimationTuning,
    val compatibleSlots: Set<AccessorySlot> = AccessorySlot.entries.toSet()
)

object PetCharacters {
    val VOXI = PetCharacterDefinition(
        id = PetCharacterId.VOXI,
        displayName = "Voxi",
        tagline = "Luminous cloud-sprout companion",
        earStyle = PetEarStyle.CLOUD_SPROUT,
        defaultTheme = PetColorTheme(
            id = "voxyn_cyan",
            displayName = "Voxyn Cyan",
            bodyTopArgb = 0xFF8EF6FF.toInt(),
            bodyMidArgb = 0xFF19D3E6.toInt(),
            bodyBottomArgb = 0xFF007C91.toInt(),
            rimArgb = 0xFFD9FCFF.toInt(),
            cheekArgb = 0xFFFF8A9B.toInt(),
            eyeArgb = 0xFF07222B.toInt(),
            accentArgb = 0xFF00E5FF.toInt()
        ),
        defaultPersonality = PetPersonalityProfile(
            playfulness = 0.68f,
            calmness = 0.74f,
            curiosity = 0.80f,
            affection = 0.78f,
            sleepiness = 0.24f
        ),
        animationTuning = PetAnimationTuning(
            breathCycleMs = 3200L,
            breathAmplitude = 0.045f,
            minBlinkIntervalMs = 2700L,
            maxBlinkIntervalMs = 5600L,
            bounceSpringScale = 1.0f,
            idleLookChance = 0.44f
        )
    )

    val PIP = PetCharacterDefinition(
        id = PetCharacterId.PIP,
        displayName = "Pip",
        tagline = "Curious amber star-tuft",
        earStyle = PetEarStyle.ASTRO_TUFT,
        defaultTheme = PetColorTheme(
            id = "sunset_amber",
            displayName = "Sunset Amber",
            bodyTopArgb = 0xFFFFE099.toInt(),
            bodyMidArgb = 0xFFFFAA3B.toInt(),
            bodyBottomArgb = 0xFFD96B00.toInt(),
            rimArgb = 0xFFFFF4D6.toInt(),
            cheekArgb = 0xFFFF6F7D.toInt(),
            eyeArgb = 0xFF2B1704.toInt(),
            accentArgb = 0xFFFFB300.toInt()
        ),
        defaultPersonality = PetPersonalityProfile(
            playfulness = 0.85f,
            calmness = 0.52f,
            curiosity = 0.90f,
            affection = 0.72f,
            sleepiness = 0.18f
        ),
        animationTuning = PetAnimationTuning(
            breathCycleMs = 2700L,
            breathAmplitude = 0.055f,
            minBlinkIntervalMs = 2200L,
            maxBlinkIntervalMs = 4600L,
            bounceSpringScale = 1.15f,
            idleLookChance = 0.56f
        )
    )

    val NORI = PetCharacterDefinition(
        id = PetCharacterId.NORI,
        displayName = "Nori",
        tagline = "Calm forest-sprout spirit",
        earStyle = PetEarStyle.LEAF_BUD,
        defaultTheme = PetColorTheme(
            id = "forest_mint",
            displayName = "Forest Mint",
            bodyTopArgb = 0xFFC5F5C8.toInt(),
            bodyMidArgb = 0xFF56C57A.toInt(),
            bodyBottomArgb = 0xFF1F7A47.toInt(),
            rimArgb = 0xFFE6FFE8.toInt(),
            cheekArgb = 0xFFFF9AA2.toInt(),
            eyeArgb = 0xFF0B2918.toInt(),
            accentArgb = 0xFF69F0AE.toInt()
        ),
        defaultPersonality = PetPersonalityProfile(
            playfulness = 0.45f,
            calmness = 0.90f,
            curiosity = 0.62f,
            affection = 0.82f,
            sleepiness = 0.36f
        ),
        animationTuning = PetAnimationTuning(
            breathCycleMs = 3800L,
            breathAmplitude = 0.036f,
            minBlinkIntervalMs = 3200L,
            maxBlinkIntervalMs = 6400L,
            bounceSpringScale = 0.88f,
            idleLookChance = 0.30f
        )
    )

    val all: List<PetCharacterDefinition> = listOf(VOXI, PIP, NORI)

    fun byId(id: PetCharacterId): PetCharacterDefinition = when (id) {
        PetCharacterId.VOXI -> VOXI
        PetCharacterId.PIP -> PIP
        PetCharacterId.NORI -> NORI
    }
}
