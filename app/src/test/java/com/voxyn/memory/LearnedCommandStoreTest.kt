package com.voxyn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedCommandStoreTest {

    @Test
    fun `learn and lookup normalize punctuation and case`() {
        val store = LearnedCommandStore()
        store.learn("Turn on the Flashlight!", "TOGGLE_FLASHLIGHT", mapOf("state" to "on"))

        val hit = store.lookup("  turn on the flashlight  ")
        assertNotNull(hit)
        assertEquals("TOGGLE_FLASHLIGHT", hit?.action)
        assertEquals("on", hit?.params?.get("state"))
        assertEquals(2, hit?.hitCount)
    }

    @Test
    fun `evicts least recently used entry when capacity is reached`() {
        var now = 100L
        val store = LearnedCommandStore(maxEntries = 2, clockMs = { now })

        store.learn("first command", "ACTION_1")
        now += 10
        store.learn("second command", "ACTION_2")
        now += 10
        // Touch first so second becomes LRU
        store.lookup("first command")
        now += 10
        store.learn("third command", "ACTION_3")

        assertEquals(2, store.size())
        assertNotNull(store.lookup("first command"))
        assertNull(store.lookup("second command"))
        assertNotNull(store.lookup("third command"))
    }

    @Test
    fun `forget removes normalized entry`() {
        val store = LearnedCommandStore()
        store.learn("Play Music.", "MEDIA_PLAY")
        assertTrue(store.forget("play music"))
        assertNull(store.lookup("play music"))
    }
}
