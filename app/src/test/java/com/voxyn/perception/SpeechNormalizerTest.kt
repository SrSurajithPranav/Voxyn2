package com.voxyn.perception

import org.junit.Assert.assertEquals
import org.junit.Test

private class FakeAppNameResolver : AppNameResolver {
    private val apps = mapOf(
        "whatsapp" to "WhatsApp",
        "youtube" to "YouTube",
        "instagram" to "Instagram",
        "insta" to "Instagram",
        "chatgpt" to "ChatGPT",
        "hungerbox" to "HungerBox",
        "hungerbooks" to "HungerBox",
        "hungrybox" to "HungerBox",
        "maps" to "Maps",
        "googlemaps" to "Maps",
        "x" to "X",
        "twitter" to "X",
        "telegram" to "Telegram",
        "calculator" to "Calculator"
    )

    override fun resolveLabel(spoken: String): String? {
        val key = spoken.trim().lowercase().replace(Regex("[^a-z0-9]+"), "")
        return apps[key]
    }
}

class SpeechNormalizerTest {

    private val normalizer = SpeechNormalizer(FakeAppNameResolver())

    @Test
    fun `open whats app becomes open WhatsApp`() {
        assertEquals("open WhatsApp", normalizer.normalize("open whats app"))
        assertEquals("open WhatsApp", normalizer.normalize("open what sap"))
    }

    @Test
    fun `open chat gpt becomes open ChatGPT`() {
        assertEquals("open ChatGPT", normalizer.normalize("open chat gpt"))
        assertEquals("open ChatGPT", normalizer.normalize("open chat jeep tee"))
        assertEquals("open ChatGPT", normalizer.normalize("open chat gp tea"))
    }

    @Test
    fun `open you tube becomes open YouTube`() {
        assertEquals("open YouTube", normalizer.normalize("open you tube"))
        assertEquals("open YouTube", normalizer.normalize("open you do"))
        assertEquals("open YouTube", normalizer.normalize("open your job"))
    }

    @Test
    fun `open insta becomes open Instagram`() {
        assertEquals("open Instagram", normalizer.normalize("open insta"))
        assertEquals("open Instagram", normalizer.normalize("in settlement"))
        assertEquals("open Instagram", normalizer.normalize("open instant"))
    }

    @Test
    fun `open hunger books becomes open HungerBox`() {
        assertEquals("open HungerBox", normalizer.normalize("open hunger books"))
        assertEquals("open HungerBox", normalizer.normalize("open hungry box"))
    }

    @Test
    fun `open google maps becomes open Maps`() {
        assertEquals("open Maps", normalizer.normalize("open google maps"))
    }

    @Test
    fun `open twitter becomes open X`() {
        assertEquals("open X", normalizer.normalize("open twitter"))
    }

    @Test
    fun `bare whatsapp means open WhatsApp`() {
        assertEquals("open WhatsApp", normalizer.normalize("whatsapp"))
    }

    @Test
    fun `conversation phrases are left untouched`() {
        assertEquals("how are you", normalizer.normalize("how are you"))
        assertEquals("what is the weather in paris", normalizer.normalize("what is the weather in paris"))
        assertEquals("tell me a joke", normalizer.normalize("tell me a joke"))
    }

    @Test
    fun `unrelated phrases are not turned into app opens`() {
        assertEquals("what's app development", normalizer.normalize("what's app development"))
        assertEquals("set a timer for 10 minutes", normalizer.normalize("set a timer for 10 minutes"))
        assertEquals("time sheet is due on friday", normalizer.normalize("time sheet is due on friday"))
    }

    @Test
    fun `unknown app name is left as open command`() {
        assertEquals("open zoomly", normalizer.normalize("open zoomly"))
    }

    @Test
    fun `system toggle mishearings normalize to canonical commands`() {
        assertEquals("turn on location", normalizer.normalize("turn on lock up"))
        assertEquals("turn on location", normalizer.normalize("turn on low cation"))
        assertEquals("turn on mobile data", normalizer.normalize("turn on mobile date"))
        assertEquals("turn on hotspot", normalizer.normalize("turn on hot sport"))
        assertEquals("turn on airplane mode", normalizer.normalize("turn on aeroplane mode"))
        assertEquals("turn on do not disturb", normalizer.normalize("turn on dnd"))
        assertEquals("turn on auto rotate", normalizer.normalize("turn on screen rotation"))
        assertEquals("turn on battery saver", normalizer.normalize("turn on power saver"))
    }

    @Test
    fun `contextual rules do not corrupt normal conversational prose`() {
        assertEquals("i like your job", normalizer.normalize("I like your job"))
        assertEquals("what can you do today", normalizer.normalize("what can you do today"))
        assertEquals("lock up the house", normalizer.normalize("lock up the house"))
        assertEquals("hey wassup bro", normalizer.normalize("hey wassup bro"))
        assertEquals("instant coffee is ready", normalizer.normalize("instant coffee is ready"))
        assertEquals("open WhatsApp", normalizer.normalize("open wassup"))
        assertEquals("open X", normalizer.normalize("open twitter"))
    }
}
