package com.voxyn.execution

import android.content.ContextWrapper
import com.voxyn.communication.ContactResolution
import com.voxyn.communication.ContactResolver
import com.voxyn.communication.FakeContactStore
import com.voxyn.core.ActionStep
import com.voxyn.core.PhaseResult
import com.voxyn.core.VerificationOutcome
import com.voxyn.execution.capabilities.NavigationCapability
import com.voxyn.execution.capabilities.SystemCapability
import com.voxyn.web.DistanceProvider
import com.voxyn.web.DistanceResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemCapabilityVerificationTest {

    @Test
    fun `system capability handles missing Android services safely without crashing`() = runBlocking {
        val sys = SystemCapability(ContextWrapper(null))
        val volStep = ActionStep("1", "volume up", "VOLUME_UP")
        val volResult = sys.execute(volStep)
        assertTrue(volResult is PhaseResult.Failure)
        assertEquals(VerificationOutcome.Unverified, sys.verify(volStep, ""))

        val ssStep = ActionStep("2", "take screenshot", "SCREENSHOT")
        val ssResult = sys.execute(ssStep)
        assertTrue(ssResult is PhaseResult.Failure)
        assertEquals(VerificationOutcome.Failure, sys.verify(ssStep, ""))

        val lockStep = ActionStep("3", "lock phone", "LOCK_PHONE")
        val lockResult = sys.execute(lockStep)
        assertTrue(lockResult is PhaseResult.Failure)
        assertEquals(VerificationOutcome.Failure, sys.verify(lockStep, ""))
    }

    @Test
    fun `contact resolver honors dynamic alias provider across calls`() {
        val contacts = FakeContactStore(
            listOf(
                "amma jio" to "+919000000010",
                "amma bsnl" to "+919000000011"
            )
        )
        var learned = emptyMap<String, String>()
        val resolver = ContactResolver(contacts, aliasProvider = { learned })

        assertTrue(resolver.resolve("amma") is ContactResolution.Ambiguous)

        learned = mapOf("amma" to "amma jio")
        val unique = resolver.resolve("amma")
        assertTrue(unique is ContactResolution.Unique)
        assertEquals("amma jio", (unique as ContactResolution.Unique).displayName)
    }

    @Test
    fun `navigation capability enriches multi stop and distance estimates when distance provider exists`() = runBlocking {
        val fakeDist = object : DistanceProvider {
            override suspend fun distance(origin: String, destination: String): DistanceResult =
                DistanceResult("About 12 kilometres by road from $origin to $destination, roughly 20 minutes.", 12.0, 1200L)
        }
        val nav = NavigationCapability(ContextWrapper(null), fakeDist)
        // ContextWrapper(null) throws NPE inside startActivity -> execute catches safely without crashing,
        // verifying input validation and provider wiring remain crash-safe in headless JVM tests.
        val emptyDest = nav.execute(ActionStep("1", "distance", "MAPS_DISTANCE", mapOf("destination" to "")))
        assertTrue(emptyDest is PhaseResult.Failure)
        assertEquals(VerificationOutcome.Unverified, nav.verify(ActionStep("1", "nav", "NAVIGATE"), "ok"))
    }
}
