package com.education.offlineslm.tamil

import com.education.offlineslm.pack.CitationBuilder
import com.education.offlineslm.pack.LessonRecord
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pack.TamilKeywordSearch
import com.education.offlineslm.pipeline.AnswerCard
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.TamilLookupOutput

/**
 * Page 3 Path B: Deterministic Tamil lesson-fact lookup (no model).
 *
 * 1. Full-text title match against `lessons.title_ta` / `lessons.title_en`
 *    (handles quoted titles; threshold from [PipelineConfig.TamilLookupConfig.lessonTitleMatchThreshold]).
 * 2. Detects asked field (`author`, `genre`, `page`, `chapter`) from config TA+EN rule lists.
 * 3. Returns asked field first, then other known fields (or all known fields if unclear), verbatim.
 * 4. If no title matches, signals fall-through to `CONCEPT_RETRIEVAL`.
 */
object TamilLessonFactRoute {

    enum class LessonField {
        AUTHOR,
        GENRE,
        PAGE,
        CHAPTER,
    }

    fun run(
        question: String,
        repository: PackRepository,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): TamilLookupOutput {
        val startNanos = System.nanoTime()
        val matches = repository.searchLessonsByTitle(question, config)
        if (matches.isEmpty()) {
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
            return TamilLookupOutput(
                answerCard = AnswerCard(body = ""),
                lookupLane = "no_lesson_match",
                matchedEntryKeys = emptyList(),
                fallThroughToConcept = true,
                lookupMs = elapsedMs,
            )
        }

        val topLesson = matches.first().lesson
        val askedFields = detectAskedFields(question, config)
        val lines = formatLessonLines(topLesson, askedFields)
        val citation = CitationBuilder.fromLesson(repository.meta, topLesson)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0

        return TamilLookupOutput(
            answerCard = AnswerCard(
                body = lines.firstOrNull() ?: topLesson.titleTa.ifBlank { topLesson.titleEn },
                steps = if (lines.size > 1) lines.drop(1) else emptyList(),
                citations = listOf(citation),
                fallbackReason = null,
                tryAnywayAvailable = false,
            ),
            lookupLane = "lesson_table",
            matchedEntryKeys = listOf(topLesson.lessonId),
            fallThroughToConcept = false,
            lookupMs = elapsedMs,
        )
    }

    fun detectAskedFields(
        question: String,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): List<LessonField> {
        val lower = TamilKeywordSearch.normalize(question)
        val found = linkedSetOf<LessonField>()
        if (matchesAny(lower, config.lessonFieldKeywordsAuthorTa) || matchesAny(lower, config.lessonFieldKeywordsAuthorEn)) {
            found += LessonField.AUTHOR
        }
        if (matchesAny(lower, config.lessonFieldKeywordsGenreTa) || matchesAny(lower, config.lessonFieldKeywordsGenreEn)) {
            found += LessonField.GENRE
        }
        if (matchesAny(lower, config.lessonFieldKeywordsPageTa) || matchesAny(lower, config.lessonFieldKeywordsPageEn)) {
            found += LessonField.PAGE
        }
        if (matchesAny(lower, config.lessonFieldKeywordsChapterTa) || matchesAny(lower, config.lessonFieldKeywordsChapterEn)) {
            found += LessonField.CHAPTER
        }
        return found.toList()
    }

    private fun formatLessonLines(lesson: LessonRecord, askedFields: List<LessonField>): List<String> {
        val available = linkedMapOf<LessonField, String>()
        if (lesson.author.isNotBlank()) available[LessonField.AUTHOR] = "Author: ${lesson.author}"
        if (lesson.genre.isNotBlank()) available[LessonField.GENRE] = "Genre: ${lesson.genre}"
        if (lesson.chapter.isNotBlank()) available[LessonField.CHAPTER] = "Chapter: ${lesson.chapter}"
        if (lesson.firstPage > 0) available[LessonField.PAGE] = "Page: ${lesson.firstPage}"

        val titleLine = buildString {
            append(lesson.titleTa.ifBlank { lesson.titleEn })
            if (lesson.titleTa.isNotBlank() && lesson.titleEn.isNotBlank()) {
                append(" (").append(lesson.titleEn).append(')')
            }
        }

        val ordered = mutableListOf<String>()
        if (askedFields.isNotEmpty()) {
            for (field in askedFields) {
                available[field]?.let { ordered += it }
            }
            if (titleLine.isNotBlank()) ordered += "Lesson: $titleLine"
            for ((field, line) in available) {
                if (field !in askedFields) ordered += line
            }
        } else {
            if (titleLine.isNotBlank()) ordered += "Lesson: $titleLine"
            ordered += available.values
        }
        return ordered
    }

    private fun matchesAny(lower: String, keywords: Set<String>): Boolean {
        return keywords.any { kw ->
            val k = TamilKeywordSearch.normalize(kw)
            if (k.any { it.code in 0x0B80..0x0BFF }) {
                lower.contains(k)
            } else {
                Regex("\\b${Regex.escape(k)}\\b").containsMatchIn(lower)
            }
        }
    }
}
