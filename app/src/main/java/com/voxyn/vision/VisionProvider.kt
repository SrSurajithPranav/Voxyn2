package com.voxyn.vision

/**
 * Multimodal vision provider contract designed so VOXYN can swap between
 * free cloud VLMs (e.g., Gemini Flash) and future compact on-device models
 * (e.g., Tencent/WePocketModel or Gemma multimodal).
 */
data class VisionResult(
    val answer: String,
    val source: String
)

interface VisionProvider {
    val name: String
    suspend fun analyzeImage(imageBytes: ByteArray, mimeType: String, prompt: String): VisionResult?
}
