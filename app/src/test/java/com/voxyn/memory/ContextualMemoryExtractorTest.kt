package com.voxyn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextualMemoryExtractorTest {

    @Test
    fun `extracts identity and location facts without llm`() {
        val facts = ContextualMemoryExtractor.extract("Hi, my name is Suraj. I live in Bengaluru.")
        assertTrue(facts.any { it.category == ExtractedMemoryCategory.IDENTITY && it.note.contains("Suraj") })
        assertTrue(facts.any { it.category == ExtractedMemoryCategory.LOCATION && it.note.contains("Bengaluru") })
    }

    @Test
    fun `extracts preference and relationship facts`() {
        val facts = ContextualMemoryExtractor.extract("My favorite drink is filter coffee. My brother's name is Arun.")
        assertTrue(facts.any { it.category == ExtractedMemoryCategory.PREFERENCE && it.note.contains("filter coffee") })
        assertTrue(facts.any { it.category == ExtractedMemoryCategory.RELATIONSHIP && it.note.contains("Arun") })
    }

    @Test
    fun `respects minConfidence threshold`() {
        val strict = ContextualMemoryExtractor.extract("I prefer dark mode.", minConfidence = 0.85f)
        assertEquals(0, strict.size)

        val normal = ContextualMemoryExtractor.extract("I prefer dark mode.", minConfidence = 0.70f)
        assertEquals(1, normal.size)
    }

    @Test
    fun `ignores short unrelated commands`() {
        assertTrue(ContextualMemoryExtractor.extract("hi").isEmpty())
        assertTrue(ContextualMemoryExtractor.extract("turn on bluetooth").isEmpty())
    }
}
