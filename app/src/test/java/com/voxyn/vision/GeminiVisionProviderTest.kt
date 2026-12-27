package com.voxyn.vision

import com.voxyn.utils.SimpleJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiVisionProviderTest {

    @Test
    fun `buildRequestPayload serializes base64 inlineData and prompt`() {
        val provider = GeminiVisionProvider("fake-key")
        val bytes = byteArrayOf(1, 2, 3, 4)
        val jsonStr = provider.buildRequestPayload(bytes, "image/png", "What price is shown?")
        val parsed = SimpleJson.parse(jsonStr) as Map<*, *>
        val contents = parsed["contents"] as List<*>
        val parts = (contents.first() as Map<*, *>)["parts"] as List<*>
        val textPart = parts[0] as Map<*, *>
        val imagePart = (parts[1] as Map<*, *>)["inlineData"] as Map<*, *>

        assertTrue(textPart["text"].toString().contains("What price is shown?"))
        assertEquals("image/png", imagePart["mimeType"])
        assertEquals("AQIDBA==", imagePart["data"])
    }

    @Test
    fun `parseGeminiResponse extracts clean text across parts`() {
        val provider = GeminiVisionProvider("fake-key")
        val body = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "text": "The screen shows" },
                      { "text": "an alarm for 7:00 AM." }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = provider.parseGeminiResponse(body)
        assertNotNull(result)
        assertEquals("The screen shows an alarm for 7:00 AM.", result?.answer)
        assertEquals("Gemini Vision (gemini-2.0-flash)", result?.source)
    }

    @Test
    fun `analyzeImage rejects empty key or oversized payload safely without network call`() = runBlocking {
        val noKey = GeminiVisionProvider("")
        assertNull(noKey.analyzeImage(byteArrayOf(1, 2, 3), "image/jpeg", "hello"))

        val withKey = GeminiVisionProvider("fake-key")
        val oversized = ByteArray(GeminiVisionProvider.MAX_IMAGE_BYTES + 1)
        assertNull(withKey.analyzeImage(oversized, "image/jpeg", "hello"))
    }
}
