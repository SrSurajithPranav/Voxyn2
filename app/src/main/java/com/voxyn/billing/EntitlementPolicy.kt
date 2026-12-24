package com.voxyn.billing

/**
 * Product tiers and add-on entitlements for VOXYN monetization.
 * Decoupled from Google Play Billing so sideload/direct-APK and Play Store
 * builds can plug in their respective verification providers.
 */
enum class VoxynPlan {
    FREE,
    PRO_SUBSCRIPTION,
    BYOK_LIFETIME
}

enum class EntitlementFeature {
    OFFLINE_CORE_COMMANDS,
    BASIC_PET_COMPANION,
    CLOUD_FALLBACK_CHAIN,
    NEURAL_TTS_VOICES,
    PROACTIVE_BRIEFINGS,
    PREMIUM_PET_COSMETICS,
    PLUGIN_SDK_ACCESS
}

data class EntitlementSnapshot(
    val plan: VoxynPlan = VoxynPlan.FREE,
    val ownedCosmeticPacks: Set<String> = emptySet()
)

object EntitlementPolicy {

    private val freeFeatures = setOf(
        EntitlementFeature.OFFLINE_CORE_COMMANDS,
        EntitlementFeature.BASIC_PET_COMPANION
    )

    private val byokLifetimeFeatures = freeFeatures + setOf(
        EntitlementFeature.CLOUD_FALLBACK_CHAIN,
        EntitlementFeature.PROACTIVE_BRIEFINGS,
        EntitlementFeature.PLUGIN_SDK_ACCESS
    )

    private val proFeatures = byokLifetimeFeatures + setOf(
        EntitlementFeature.NEURAL_TTS_VOICES,
        EntitlementFeature.PREMIUM_PET_COSMETICS
    )

    fun isAllowed(snapshot: EntitlementSnapshot, feature: EntitlementFeature): Boolean =
        when (snapshot.plan) {
            VoxynPlan.FREE -> feature in freeFeatures
            VoxynPlan.BYOK_LIFETIME -> feature in byokLifetimeFeatures
            VoxynPlan.PRO_SUBSCRIPTION -> feature in proFeatures
        }

    fun hasCosmeticPack(snapshot: EntitlementSnapshot, packId: String): Boolean =
        snapshot.plan == VoxynPlan.PRO_SUBSCRIPTION || packId in snapshot.ownedCosmeticPacks
}
