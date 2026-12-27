package com.voxyn.vision

import com.voxyn.perception.VoxynAccessibilityService
import com.voxyn.security.SecureKeyStore
import com.voxyn.security.SensitiveScreenGuard

/**
 * Coordinates multimodal screen/image QA while enforcing sensitive-app guards
 * and falling back gracefully to Accessibility text summaries when offline or
 * when no Gemini BYOK key is configured.
 */
class ScreenVisionAnalyzer(
    private val secureKeyStore: SecureKeyStore,
    private val visionProviderFactory: (String) -> VisionProvider = { key -> GeminiVisionProvider(key) }
) {

    suspend fun analyzeCurrentScreen(
        prompt: String = "Describe what is currently on the screen.",
        accessibilityService: VoxynAccessibilityService? = VoxynAccessibilityService.instance
    ): VisionResult? {
        val service = accessibilityService ?: return null
        val (pkg, snapshot) = service.captureScreenSnapshot()
        if (SensitiveScreenGuard.isBlockedAutomationPackage(pkg)) {
            return VisionResult(
                answer = "Screen analysis skipped for privacy inside a sensitive app.",
                source = "SensitiveScreenGuard"
            )
        }

        val geminiKey = secureKeyStore.getKey(SecureKeyStore.PROVIDER_GEMINI)
        if (!geminiKey.isNullOrBlank()) {
            val screenshotBytes = runCatching { service.captureScreenJpegBytes() }.getOrNull()
            if (screenshotBytes != null && screenshotBytes.isNotEmpty()) {
                val visual = visionProviderFactory(geminiKey)
                    .analyzeImage(screenshotBytes, "image/jpeg", prompt)
                if (visual != null) return visual
            }
        }

        val redactedText = service.currentScreenText()
            ?: snapshot.takeIf { it.isNotBlank() }?.let { SensitiveScreenGuard.redactSensitiveText(it) }
        return if (!redactedText.isNullOrBlank()) {
            VisionResult(
                answer = "On screen: ${redactedText.replace('\n', ' ').take(280)}",
                source = "Accessibility text fallback"
            )
        } else {
            null
        }
    }

    suspend fun analyzeImageBytes(
        imageBytes: ByteArray,
        mimeType: String = "image/jpeg",
        prompt: String = "Describe this image concisely for the user."
    ): VisionResult? {
        if (imageBytes.isEmpty()) return null
        val geminiKey = secureKeyStore.getKey(SecureKeyStore.PROVIDER_GEMINI)
            ?: return VisionResult(
                answer = "Save a free Gemini API key in AI Keys (BYOK) so VOXYN can analyze shared images.",
                source = "Local guidance"
            )
        return visionProviderFactory(geminiKey).analyzeImage(imageBytes, mimeType, prompt)
            ?: VisionResult(
                answer = "Could not analyze this image right now. Check your network connection or Gemini API key.",
                source = "Vision error"
            )
    }
}
