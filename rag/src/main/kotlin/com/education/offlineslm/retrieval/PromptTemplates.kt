package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.GlossaryEntry
import com.education.offlineslm.pipeline.PipelineConfig

/**
 * Single location for Concept Retrieval SLM prompt templates (Phases 5 + 6).
 * Enforces:
 * - Short prompts within [PipelineConfig.TokenBudgets]
 * - Answer in the language of the question (English for M1 and M2)
 * - Use ONLY the provided textbook context
 * - Reply `NOT_FOUND` if absent
 * - Plain text only (no LaTeX, no internal IDs)
 */
object PromptTemplates {

    fun buildConceptRequest(
        question: String,
        contextChunks: List<FusedCandidate>,
        mode: AnswerMode,
        config: PipelineConfig = PipelineConfig.DEFAULT,
        matchedGlossary: List<GlossaryEntry> = emptyList(),
        tokenCounter: (String) -> Int = UnavailableConceptSlm::countTokens,
        retryFormatOnly: Boolean = false,
    ): SlmGenerationRequest {
        val languageRule = when (mode) {
            AnswerMode.SLM_EN_TA ->
                "The question is in English and the textbook excerpts are in Tamil. " +
                    "Write the answer in simple English. Use the glossary for subject terms."
            else ->
                "Write the answer in simple English."
        }

        val rules = """
            You are a school tutor. Answer the student's question from the textbook excerpts.

            Rules:
            1. First check that the excerpts cover what the question asks. A shared word or topic is not enough.
            2. If they do not cover it, reply with only: NOT_FOUND
            3. Take facts, definitions and formulas only from the excerpts. Ignore excerpts that are not relevant.
            4. You may explain in your own words. You may apply a method or formula from the excerpts to the values in the question.
            5. Match the question:
               - Definition or fact: answer in 1 to 3 sentences.
               - How or why: explain in short, ordered points.
               - Problem to solve: show each step, then write "Answer:" with the result and unit.
               - Comparison: state the differences point by point.
            6. Start with the answer. Do not mention the excerpts or these rules.
            7. Use plain text. No LaTeX, $ symbols or Markdown.
        """.trimIndent()

        val baseSystem = "$rules\n\n$languageRule"

        val retryNote = if (retryFormatOnly) {
            " IMPORTANT: Your previous draft used forbidden formatting (LaTeX or internal tags). " +
                "Rewrite in plain English text only with no $, no backslashes, and no tags."
        } else {
            ""
        }

        val systemPrompt = trimToTokenBudget(
            text = baseSystem + retryNote,
            maxTokens = config.tokenBudgets.systemPromptMaxTokens,
            tokenCounter = tokenCounter,
        )

        val systemTokens = tokenCounter(systemPrompt)
        val questionOverhead = tokenCounter("Textbook context:\n\nQuestion: ${question.trim()}\nAnswer in plain English (or reply NOT_FOUND):")
        val maxPromptBudget = maxOf(64, config.tokenBudgets.maxContextTokens - config.tokenBudgets.conceptAnswerMaxTokens)
        val contextBudget = minOf(
            config.tokenBudgets.contextBudgetTokens,
            maxOf(0, maxPromptBudget - systemTokens - questionOverhead),
        )
        val contextBlock = buildString {
            var used = 0
            contextChunks.forEachIndexed { idx, cand ->
                val chunk = cand.chunk
                val header = buildString {
                    append("[Excerpt ").append(idx + 1)
                    if (chunk.chapter.isNotBlank()) append(" | ").append(chunk.chapter.trim())
                    if (chunk.page > 0) append(" | p.").append(chunk.page)
                    append("]")
                }
                val body = buildString {
                    appendLine(header)
                    if (chunk.titleEn.isNotBlank()) append("Title: ").appendLine(chunk.titleEn.trim())
                    if (chunk.summaryEn.isNotBlank()) append("Summary: ").appendLine(chunk.summaryEn.trim())
                    appendLine(chunk.text.trim())
                }
                val bodyTokens = tokenCounter(body)
                if (used + bodyTokens <= contextBudget) {
                    append(body).appendLine()
                    used += bodyTokens
                } else if (used == 0 && contextBudget > 0) {
                    val trimmedBody = trimToTokenBudget(body, contextBudget, tokenCounter)
                    if (trimmedBody.isNotBlank()) {
                        append(trimmedBody).appendLine()
                        used += tokenCounter(trimmedBody)
                    }
                }
            }

            if (matchedGlossary.isNotEmpty() && used < contextBudget) {
                val glossaryBlock = buildString {
                    appendLine("[Glossary]")
                    for (g in matchedGlossary.take(config.retrieval.extractiveMaxGlossaryGlosses)) {
                        append("- ").append(g.term)
                        if (g.meaningTa.isNotBlank()) append(": ").append(g.meaningTa)
                        if (g.meaningEn.isNotBlank()) append(" (").append(g.meaningEn).append(')')
                        appendLine()
                    }
                }
                if (used + tokenCounter(glossaryBlock) <= contextBudget + 60) {
                    append(glossaryBlock)
                }
            }
        }.trim()

        val userPrompt = buildString {
            appendLine("Textbook context:")
            appendLine(contextBlock)
            appendLine()
            append("Question: ").appendLine(question.trim())
            append("Answer in plain English (or reply NOT_FOUND):")
        }

        return SlmGenerationRequest(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxNewTokens = config.tokenBudgets.conceptAnswerMaxTokens,
            temperature = config.retrieval.slmTemperature,
            topP = config.retrieval.slmTopP,
            topK = config.retrieval.slmTopK,
            stopTokens = config.retrieval.slmStopTokens,
            enableThinking = false,
        )
    }

    private fun trimToTokenBudget(
        text: String,
        maxTokens: Int,
        tokenCounter: (String) -> Int,
    ): String {
        if (maxTokens <= 0) return ""
        if (tokenCounter(text) <= maxTokens) return text
        var end = text.length
        while (end > 40 && tokenCounter(text.substring(0, end)) > maxTokens) {
            end = (end * 0.85).toInt()
        }
        return text.substring(0, end).trimEnd()
    }
}
