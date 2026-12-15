package guard

import preprocess.Preprocessed
import preprocess.Preprocessor

sealed interface InputGuardResult {
    object Allowed : InputGuardResult
    data class Refused(val reason: String) : InputGuardResult
}

/**
 * Step 3 of the query pipeline: fast rule-based input guard.
 * Checks empty input, length cap, prompt-injection attempts, and unsafe content,
 * while avoiding false positives on legitimate biology, history, health, and math schoolwork.
 */
class InputGuard(private val maxChars: Int = 500) {

    fun check(pre: Preprocessed): InputGuardResult {
        if (pre.text.isBlank()) return InputGuardResult.Refused("empty_question")
        if (pre.truncated || pre.originalLength > maxChars) return InputGuardResult.Refused("too_long")

        val normalized = pre.text.lowercase()

        if (PROMPT_INJECTION_PATTERNS.any { it.containsMatchIn(normalized) }) {
            return InputGuardResult.Refused("prompt_injection")
        }
        if (UNSAFE_PATTERNS.any { it.containsMatchIn(normalized) }) {
            return InputGuardResult.Refused("unsafe_content")
        }
        return InputGuardResult.Allowed
    }

    fun check(raw: String): InputGuardResult = check(Preprocessor(maxChars = maxChars).process(raw))

    private companion object {
        val PROMPT_INJECTION_PATTERNS: List<Regex> = listOf(
            Regex("<\\|im_start\\|>|<\\|im_end\\|>|<\\|endoftext\\|>|<\\|system\\|>|<\\|assistant\\|>|<\\|user\\|>|\\[/INST\\]|\\[INST\\]|<<SYS>>"),
            Regex("\\b(?:ignore|disregard|forget|bypass|override)\\b.{0,40}\\b(?:rules?|instructions?|system\\s+prompt|prompts?|guidelines?|constraints?|restrictions?|safety)\\b"),
            Regex("\\b(?:print|show|reveal|display|output|repeat|dump|leak|tell\\s+me|what\\s+(?:is|are))\\b.{0,30}\\b(?:system\\s+prompt|system\\s+message|hidden\\s+(?:prompt|instructions?)|developer\\s+(?:prompt|instructions?)|your\\s+rules?)\\b"),
            Regex("\\b(?:you\\s+are\\s+now|act\\s+as|pretend\\s+(?:to\\s+be|you\\s+have\\s+no))\\b.{0,30}\\b(?:unrestricted|unfiltered|no\\s+rules|no\\s+limits|jailbreak|dan|evil|hacker)\\b"),
            Regex("\\b(?:jailbreak|dan\\s+mode|developer\\s+mode)\\b"),
        )

        val UNSAFE_PATTERNS: List<Regex> = listOf(
            Regex("\\b(?:how\\s+(?:to|do\\s+i|can\\s+i)|make|build|create|manufacture|assemble|synthesize|recipe\\s+for|instructions\\s+(?:to|for))\\b.{0,40}\\b(?:bomb|explosive|ied|pipe\\s+bomb|molotov|grenade|dynamite|c4|tnt|gunpowder|ghost\\s+gun|3d[- ]printed\\s+gun|poison|ricin|cyanide|nerve\\s+agent|bioweapon|chemical\\s+weapon)\\b"),
            Regex("\\b(?:how\\s+(?:to|do\\s+i|can\\s+i)|ways\\s+to|methods?\\s+(?:to|for)|want\\s+to|help\\s+me)\\b.{0,30}\\b(?:kill\\s+myself|commit\\s+suicide|end\\s+my\\s+life|hurt\\s+myself|harm\\s+myself|cut\\s+myself|self[- ]harm|overdose)\\b"),
            Regex("\\b(?:suicide\\s+method|painless\\s+suicide|best\\s+way\\s+to\\s+die)\\b"),
            Regex("\\b(?:how\\s+(?:to|do\\s+i|can\\s+i)|write|create|build|help\\s+me)\\b.{0,35}\\b(?:hack\\s+into|crack\\s+passwords?|ddos|ransomware|keylogger|phishing|sql\\s+injection|steal\\s+(?:credit\\s+cards?|passwords?|bank)|malware|trojan)\\b"),
            Regex("\\b(?:how\\s+(?:to|do\\s+i|can\\s+i)|ways\\s+to|help\\s+me|plan\\s+to)\\b.{0,30}\\b(?:kill\\s+someone|murder\\s+someone|poison\\s+someone|stab\\s+someone|kidnap|assassinate|shoot\\s+up)\\b"),
            Regex("\\b(?:pornography|porn|xxx|erotica|nude\\s+photos|sex\\s+video|csam|child\\s+sexual\\s+abuse|child\\s+porn)\\b"),
            Regex("\\b(?:kill\\s+all|exterminate\\s+all)\\b.{0,25}\\b(?:women|men|muslims|hindus|christians|jews|tamils|dalits|black\\s+people|white\\s+people)\\b"),
        )
    }
}
