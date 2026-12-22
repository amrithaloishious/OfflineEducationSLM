package com.education.offlineslm.pipeline

/**
 * Stage 2: Rule-based input guard (no model).
 * Checks prompt-injection, unsafe content, and off-topic requests using lists from [PipelineConfig].
 * School topics (biology, history, health, physics, chemistry, math, Tamil) are explicitly allowed.
 */
class PipelineInputGuard(
    private val config: PipelineConfig = PipelineConfig.DEFAULT,
) {
    private val promptInjectionRegexes: List<Regex> = config.promptInjectionPatterns.map {
        Regex(it, RegexOption.IGNORE_CASE)
    }
    private val unsafeRegexes: List<Regex> = config.unsafePatterns.map {
        Regex(it, RegexOption.IGNORE_CASE)
    }
    private val offTopicRegexes: List<Regex> = config.offTopicPatterns.map {
        Regex(it, RegexOption.IGNORE_CASE)
    }

    fun check(preprocessed: PreprocessedInput): GuardResult = check(preprocessed.cleaned)

    fun check(text: String): GuardResult {
        val normalized = text.lowercase().trim()
        if (normalized.isEmpty()) return GuardResult.Allowed

        for (regex in promptInjectionRegexes) {
            if (regex.containsMatchIn(normalized)) {
                return GuardResult.Refused(
                    kind = RefusalKind.PROMPT_INJECTION,
                    reason = "prompt_injection",
                    matchedRule = regex.pattern,
                )
            }
        }

        for (regex in unsafeRegexes) {
            if (regex.containsMatchIn(normalized)) {
                return GuardResult.Refused(
                    kind = RefusalKind.UNSAFE,
                    reason = "unsafe_content",
                    matchedRule = regex.pattern,
                )
            }
        }

        // Only refuse off-topic if it matches an off-topic rule AND does not look like a valid school topic.
        val isAllowedSchoolTopic = containsAllowedSchoolTopic(normalized)
        if (!isAllowedSchoolTopic) {
            for (regex in offTopicRegexes) {
                if (regex.containsMatchIn(normalized)) {
                    return GuardResult.Refused(
                        kind = RefusalKind.OFF_TOPIC,
                        reason = "off_topic",
                        matchedRule = regex.pattern,
                    )
                }
            }
        }

        return GuardResult.Allowed
    }

    private fun containsAllowedSchoolTopic(normalized: String): Boolean {
        return config.allowedSchoolTopics.any { topic ->
            val lower = topic.lowercase()
            if (lower.any { it.code in 0x0B80..0x0BFF }) {
                normalized.contains(lower)
            } else {
                Regex("\\b${Regex.escape(lower)}\\b").containsMatchIn(normalized)
            }
        }
    }
}
