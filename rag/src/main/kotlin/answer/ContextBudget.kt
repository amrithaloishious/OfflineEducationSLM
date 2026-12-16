package answer

import kotlin.math.min

/**
 * Computes the context chunk token budget from Inference's measured prompt-processing speed
 * so first-token latency stays within a target prefill budget on low-end phones.
 */
object ContextBudget {
    fun fromPromptSpeed(
        promptTokensPerSec: Double,
        targetPrefillSeconds: Double = 2.0,
        maxContextWindow: Int = 2048,
        promptOverheadTokens: Int = 120,
        maxGenTokens: Int = 200,
        minBudget: Int = 150,
        maxBudget: Int = 1200,
    ): Int {
        require(promptTokensPerSec > 0.0) { "promptTokensPerSec must be positive" }
        val speedCap = (promptTokensPerSec * targetPrefillSeconds).toInt() - promptOverheadTokens
        val windowCap = maxContextWindow - promptOverheadTokens - maxGenTokens
        return min(speedCap, windowCap).coerceIn(minBudget, maxBudget)
    }
}
