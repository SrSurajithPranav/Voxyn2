package com.voxyn.billing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EntitlementPolicyTest {

    @Test
    fun `free plan allows offline core and basic pet only`() {
        val free = EntitlementSnapshot(VoxynPlan.FREE)
        assertTrue(EntitlementPolicy.isAllowed(free, EntitlementFeature.OFFLINE_CORE_COMMANDS))
        assertTrue(EntitlementPolicy.isAllowed(free, EntitlementFeature.BASIC_PET_COMPANION))
        assertFalse(EntitlementPolicy.isAllowed(free, EntitlementFeature.CLOUD_FALLBACK_CHAIN))
        assertFalse(EntitlementPolicy.isAllowed(free, EntitlementFeature.NEURAL_TTS_VOICES))
        assertFalse(EntitlementPolicy.hasCosmeticPack(free, "neon_room_pack"))
    }

    @Test
    fun `byok lifetime unlocks fallback briefings and plugin sdk`() {
        val lifetime = EntitlementSnapshot(
            plan = VoxynPlan.BYOK_LIFETIME,
            ownedCosmeticPacks = setOf("neon_room_pack")
        )
        assertTrue(EntitlementPolicy.isAllowed(lifetime, EntitlementFeature.CLOUD_FALLBACK_CHAIN))
        assertTrue(EntitlementPolicy.isAllowed(lifetime, EntitlementFeature.PROACTIVE_BRIEFINGS))
        assertTrue(EntitlementPolicy.isAllowed(lifetime, EntitlementFeature.PLUGIN_SDK_ACCESS))
        assertFalse(EntitlementPolicy.isAllowed(lifetime, EntitlementFeature.NEURAL_TTS_VOICES))
        assertTrue(EntitlementPolicy.hasCosmeticPack(lifetime, "neon_room_pack"))
    }

    @Test
    fun `pro subscription unlocks all features and cosmetic packs`() {
        val pro = EntitlementSnapshot(VoxynPlan.PRO_SUBSCRIPTION)
        EntitlementFeature.values().forEach { feature ->
            assertTrue("Expected $feature allowed on PRO", EntitlementPolicy.isAllowed(pro, feature))
        }
        assertTrue(EntitlementPolicy.hasCosmeticPack(pro, "any_future_pack"))
    }
}
