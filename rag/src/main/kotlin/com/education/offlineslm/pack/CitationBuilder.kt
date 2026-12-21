package com.education.offlineslm.pack

import com.education.offlineslm.pipeline.Citation

/**
 * Builds readable, student-facing citations with NO internal IDs (never chunk IDs, pack IDs,
 * or lesson IDs). Example: "Class 10 Tamil › Lesson 1 › p.14".
 */
object CitationBuilder {

    fun build(
        meta: PackMeta,
        lessonLabel: String? = null,
        page: Int? = null,
    ): Citation {
        val bookLabel = buildBookLabel(meta)
        val cleanLesson = lessonLabel?.trim()?.takeIf { it.isNotEmpty() && !looksLikeInternalId(it) }
        val parts = buildList {
            add(bookLabel)
            if (cleanLesson != null) add(cleanLesson)
            if (page != null && page > 0) add("p.$page")
        }
        return Citation(text = parts.joinToString(" › "))
    }

    fun fromLesson(meta: PackMeta, lesson: LessonRecord, pageOverride: Int? = null): Citation {
        val label = when {
            lesson.chapter.isNotBlank() && lesson.titleTa.isNotBlank() &&
                !lesson.chapter.contains(lesson.titleTa) -> "${lesson.chapter} – ${lesson.titleTa}"
            lesson.titleTa.isNotBlank() -> lesson.titleTa
            lesson.titleEn.isNotBlank() -> lesson.titleEn
            lesson.chapter.isNotBlank() -> lesson.chapter
            else -> null
        }
        val page = pageOverride?.takeIf { it > 0 } ?: lesson.firstPage.takeIf { it > 0 }
        return build(meta = meta, lessonLabel = label, page = page)
    }

    fun fromChunk(meta: PackMeta, chunk: PackChunk, lesson: LessonRecord? = null): Citation {
        val label = when {
            lesson != null && lesson.chapter.isNotBlank() -> lesson.chapter
            chunk.chapter.isNotBlank() && !looksLikeInternalId(chunk.chapter) -> chunk.chapter
            lesson != null && lesson.titleTa.isNotBlank() -> lesson.titleTa
            chunk.section.isNotBlank() && !looksLikeInternalId(chunk.section) -> chunk.section
            else -> null
        }
        val page = chunk.page.takeIf { it > 0 } ?: lesson?.firstPage?.takeIf { it > 0 }
        return build(meta = meta, lessonLabel = label, page = page)
    }

    fun fromGlossary(meta: PackMeta, entry: GlossaryEntry, lesson: LessonRecord? = null): Citation {
        val lessonLabel = lesson?.let {
            when {
                it.titleTa.isNotBlank() -> it.titleTa
                it.titleEn.isNotBlank() -> it.titleEn
                it.chapter.isNotBlank() -> it.chapter
                else -> null
            }
        }
        val page = entry.page?.takeIf { it > 0 } ?: lesson?.firstPage?.takeIf { it > 0 }
        return build(meta = meta, lessonLabel = lessonLabel, page = page)
    }

    private fun buildBookLabel(meta: PackMeta): String {
        val subject = meta.subject.trim().ifBlank { meta.displayName.trim() }.ifBlank { "Textbook" }
        val cls = meta.gradeClass.trim()
        return when {
            cls.isBlank() -> subject
            cls.startsWith("Class", ignoreCase = true) -> "$cls $subject"
            subject.contains("Class $cls", ignoreCase = true) -> subject
            else -> "Class $cls $subject"
        }
    }

    private fun looksLikeInternalId(value: String): Boolean {
        return INTERNAL_ID_PATTERN.containsMatchIn(value)
    }

    private val INTERNAL_ID_PATTERN = Regex(
        "^(?:tn_std|chunk_|lesson_|gloss_|pack_|ch\\d+_)[a-zA-Z0-9_:-]*$"
    )
}
