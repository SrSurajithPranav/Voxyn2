package com.voxyn.ai

import com.voxyn.proactive.BriefingContext
import com.voxyn.proactive.MorningBriefingBuilder
import com.voxyn.proactive.StudyScheduleHelper
import com.voxyn.voice.ConversationSession
import com.voxyn.web.DistanceProvider
import com.voxyn.web.DistanceResult
import com.voxyn.web.DuckDuckGoSearchProvider
import com.voxyn.web.NewsSearchProvider
import com.voxyn.web.WeatherProvider
import com.voxyn.web.WeatherResult
import com.voxyn.web.WebSearchResult
import com.voxyn.web.WikipediaSearchProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3IntelligenceIntegrationTest {

    @Test
    fun `webAnswer synthesizes complementary DuckDuckGo and Wikipedia sources`() = runBlocking {
        val ddg = object : DuckDuckGoSearchProvider() {
            override suspend fun search(query: String): WebSearchResult =
                WebSearchResult("Primary brief fact.", "DuckDuckGo", "https://duck.example/q", 1_700_000_000_000L)
        }
        val wiki = object : WikipediaSearchProvider() {
            override suspend fun search(query: String): WebSearchResult =
                WebSearchResult("Extra encyclopedic context.", "Wikipedia", "https://wiki.example/q", 1_700_000_001_000L)
        }
        val resolver = HybridGeneralResolver(
            localLlm = null,
            localKnowledge = LocalKnowledgeProvider(),
            worldTime = WorldTimeProvider(),
            wikipedia = wiki,
            news = NewsSearchProvider(),
            duckDuckGo = ddg,
            weather = object : WeatherProvider {
                override suspend fun forecast(location: String, dayOffset: Int): WeatherResult? = null
            },
            distance = object : DistanceProvider {
                override suspend fun distance(origin: String, destination: String): DistanceResult? = null
            },
            session = ConversationSession()
        )

        val result = resolver.resolve("explain CRISPR right now", "", forceWeb = true)
        assertNotNull(result)
        assertEquals("DuckDuckGo", result!!.source)
        assertEquals("https://duck.example/q", result.sourceUrl)
        assertEquals("Wikipedia", result.params["secondary_source"])
        assertEquals("https://wiki.example/q", result.params["secondary_url"])
        assertTrue(result.text.contains("Primary brief fact"))
        assertTrue(result.text.contains("Extra encyclopedic context"))
    }

    @Test
    fun `study deadlines integrate cleanly with morning briefing`() {
        val notes = listOf(
            "OS lab due Friday",
            "User lives in Bengaluru",
            "Compiler project due next Monday"
        )
        val deadlines = notes.mapNotNull { StudyScheduleHelper.parseDeadline(it) }
        val line = StudyScheduleHelper.formatBriefingLine(deadlines)
        val briefing = MorningBriefingBuilder.build(
            BriefingContext(hourOfDay = 8, weatherSummary = "25 degrees in Bengaluru", openTodoCount = 2)
        )
        val combined = if (line != null) "${briefing.spokenText} $line" else briefing.spokenText
        assertTrue(combined.contains("Good morning, Sir."))
        assertTrue(combined.contains("2 pending tasks"))
        assertTrue(combined.contains("2 deadlines"))
        assertTrue(combined.contains("OS lab due Friday"))
    }
}
