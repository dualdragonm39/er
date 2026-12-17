package com.gaplearrow.app

/** Conservative text signal detector. A pass is only emitted when explicit PASS text is seen. */
class PassDetection {
    private val passTokens = setOf("PASS", "LEWAT", "LEWATI")
    fun detect(recognizedText: String): Boolean {
        val tokens = recognizedText.uppercase()
            .replace(Regex("[^A-Z ]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() }
        return tokens.any { it in passTokens }
    }
}
