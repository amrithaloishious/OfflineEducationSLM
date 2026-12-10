package com.education.offlineslm.rag

import com.education.offlineslm.contracts.Generator
import com.education.offlineslm.contracts.GlossaryEntry
import com.education.offlineslm.contracts.TextbookChunk

/**
 * Builds Qwen3 non-thinking prompts with strict context grounding and token budgeting.
 * Exposes staticSystemPrefix() so LlamaCppGenerator can pin its KV-cache prefix.
 */
class PromptBuilder(
    private val gradeLevel: String = "Class 10"
) {
    fun staticSystemPrefix(strict: Boolean = false): String {
        val strictLine = if (strict) {
            "\nCRITICAL: Use ONLY facts explicitly written in the Context below. Do not add any outside knowledge."
        } else {
            ""
        }
        return buildString {
            append("<|im_start|>system\n")
            append("You are an offline $gradeLevel study assistant. ")
            append("Answer ONLY from the provided textbook Context. ")
            append("Keep your answer clear, short, and student-friendly (give a helpful hint or step first for problem questions). ")
            append("Reply in the same language as the Question (Tamil if asked in Tamil, English if asked in English). ")
            append("Write all text and math in clean plain Unicode (e.g. ax² + bx + c, a ≠ 0, √x). Never use LaTeX, $ signs, or Markdown ** symbols. ")
            append("If the Context does not contain the answer, say \"Not in your textbook.\"$strictLine")
            append("<|im_end|>\n")
        }
    }

    fun buildPrompt(
        question: String,
        chunks: List<TextbookChunk>,
        glossary: List<GlossaryEntry>,
        generator: Generator,
        maxContextTokens: Int = 1024,
        strict: Boolean = false
    ): String {
        val systemPrefix = staticSystemPrefix(strict)
        val suffix = "\nQuestion: $question<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
        val header = "<|im_start|>user\nContext:\n"

        var usedTokens = generator.countTokens(systemPrefix + header + suffix)
        val contextBuilder = StringBuilder()

        if (glossary.isNotEmpty()) {
            val glossaryBlock = glossary.joinToString("\n") { "- ${it.term}: ${it.meaningEn}" } + "\n\n"
            val gTokens = generator.countTokens(glossaryBlock)
            if (usedTokens + gTokens < maxContextTokens) {
                contextBuilder.append(glossaryBlock)
                usedTokens += gTokens
            }
        }

        for (chunk in chunks) {
            val heading = chunk.headingPath.ifBlank { chunk.chapter }
            val block = "[${chunk.chunkId} | $heading | p.${chunk.page}]\n${chunk.text}\n\n"
            val blockTokens = generator.countTokens(block)
            if (usedTokens + blockTokens > maxContextTokens) {
                // Trim chunk text to fit remaining budget if no chunks added yet
                if (contextBuilder.isEmpty()) {
                    val safeChars = ((maxContextTokens - usedTokens).coerceAtLeast(120)) * 3
                    contextBuilder.append(block.take(safeChars)).append("\n\n")
                }
                break
            }
            contextBuilder.append(block)
            usedTokens += blockTokens
        }

        return systemPrefix + header + contextBuilder.toString() + suffix
    }
}
