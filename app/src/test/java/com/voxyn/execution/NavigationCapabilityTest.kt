package com.voxyn.execution

import com.voxyn.execution.capabilities.NavigationCapability
import com.voxyn.intent.IntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationCapabilityTest {

    @Test
    fun `navigation capability metadata and action support`() {
        val cap = NavigationCapability(android.content.ContextWrapper(null))

        assertEquals("navigation", cap.id)
        assertTrue(cap.supportedActions.contains("NAVIGATE"))
        assertTrue(cap.supportedActions.contains("GOOGLE_SEARCH"))
        assertTrue(cap.supportedActions.contains("MAPS_DISTANCE"))
        assertTrue(cap.supportedActions.contains("PLAN_MULTI_STOP"))
        assertTrue(cap.supportedActions.contains("BOOK_MOVIE"))
        assertTrue(cap.requiresNetwork)
    }

    @Test
    fun `intent router matches google search, distance, multi-stop, movie booking, and call`() {
        val router = IntentRouter()

        val search = router.route("check iphone 16 price")
        assertEquals("GOOGLE_SEARCH", search.action)
        assertEquals("iphone 16 price", search.params["query"])

        val dist = router.route("distance between my location and airport")
        assertEquals("MAPS_DISTANCE", dist.action)
        assertEquals("airport", dist.params["destination"])

        val multi = router.route("best order to visit mall, park, museum, cafe, library")
        assertEquals("PLAN_MULTI_STOP", multi.action)

        val movie = router.route("book movie pushpa 2")
        assertEquals("BOOK_MOVIE", movie.action)
        assertEquals("pushpa 2", movie.params["movie"])

        val call = router.route("ring Mom")
        assertEquals("CALL_CONTACT", call.action)
        assertEquals("Mom", call.params["contact"])
    }
}
