package com.education.offlineslm.pipeline

import eval.GoldenSet
import java.nio.file.Files
import java.nio.file.Path

/**
 * Unified golden-set item loaded from either JSONL (`golden_rag_b_draft.jsonl`)
 * or the Math/Tamil Markdown evaluation sets.
 */
data class GoldenEvalEntry(
    val id: String,
    val question: String,
    val language: String,
    val packId: String,
    val sourceFile: String,
    val rawType: String,
    val reference: String = "",
    val note: String? = null,
    val languageMode: String = "same",
)

/**
 * Single-format sidecar label from `golden_set/golden_route_labels.json`.
 * Each entry is `{ "route": "<ROUTE|UNLABELED>", "expectedOutcome": "<OUTCOME|UNLABELED>" }`.
 */
data class GoldenRouteLabel(
    val route: String,
    val expectedOutcome: String,
)

/**
 * Loads existing golden question sets without modifying their format.
 * Reuses [eval.GoldenSet] for JSONL and adds Markdown parsing for the Math & Tamil eval docs.
 */
object GoldenSetLoader {
    private val PART_HEADER_REGEX = Regex("^#\\s+Part\\s+(\\d+)", RegexOption.IGNORE_CASE)
    private val SECTION_HEADER_REGEX = Regex("^##\\s+(.+)$")
    private val LABELED_Q_REGEX = Regex("^\\*\\*(Q\\d+|BB\\d+)\\.\\*\\*\\s*(.+)$")
    private val NUMBERED_Q_REGEX = Regex("^(\\d+)\\\\?\\.\\s+(.+)$")
    private val ANSWER_LINE_REGEX = Regex("^>\\s*\\*\\*(?:Answer|விடை)\\s+[^*]+:\\*\\*\\s*(.*)$")
    private val ITALIC_TAG_REGEX = Regex("^\\*\\\\?\\[(.*?)\\\\?]\\*\\s*")
    // Eval-set artifact cleanup ONLY (not a production pipeline rule).
    private val TRAILING_TAMIL_PAGE_REGEX = Regex("\\s*\\((?:பக்கங்கள்|பக்கம்)\\s*[^)]*\\)\\s*$")

    fun loadJsonl(path: Path, defaultPackId: String = PipelineConfig.DEFAULT_MATH_PACK.id): List<GoldenEvalEntry> {
        val fileName = path.fileName.toString()
        return loadJsonlLines(Files.readAllLines(path, Charsets.UTF_8), fileName, defaultPackId)
    }

    fun loadJsonlLines(
        lines: List<String>,
        fileName: String,
        defaultPackId: String = PipelineConfig.DEFAULT_MATH_PACK.id,
    ): List<GoldenEvalEntry> {
        val langModeRegex = Regex("\"language_mode\"\\s*:\\s*\"([^\"]+)\"")
        return lines.mapNotNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            val q = GoldenSet.parseLine(trimmed) ?: return@mapNotNull null
            val langMode = langModeRegex.find(trimmed)?.groupValues?.get(1) ?: "same"
            val isCrossTaToEn = langMode.equals("ta_to_en", ignoreCase = true) ||
                langMode.equals("cross_ta_en", ignoreCase = true)
            val isCrossEnToTa = langMode.equals("en_to_ta", ignoreCase = true) ||
                langMode.equals("cross_en_ta", ignoreCase = true)
            val packId = when {
                isCrossEnToTa -> PipelineConfig.DEFAULT_TAMIL_PACK.id
                isCrossTaToEn -> defaultPackId
                q.language.lowercase() in setOf("ta", "tamil") -> PipelineConfig.DEFAULT_TAMIL_PACK.id
                else -> defaultPackId
            }
            GoldenEvalEntry(
                id = q.id,
                question = q.question,
                language = q.language,
                packId = packId,
                sourceFile = fileName,
                rawType = q.type,
                reference = q.reference,
                note = q.note,
                languageMode = langMode,
            )
        }
    }

    fun loadMarkdown(
        path: Path,
        language: String,
        packId: String,
        idPrefix: String,
    ): List<GoldenEvalEntry> {
        require(Files.exists(path)) { "Golden markdown file not found: $path" }
        val fileName = path.fileName.toString()
        val lines = Files.readAllLines(path, Charsets.UTF_8)
        return loadMarkdownLines(lines, fileName, language, packId, idPrefix)
    }

    fun loadMarkdownLines(
        lines: List<String>,
        fileName: String,
        language: String,
        packId: String,
        idPrefix: String,
    ): List<GoldenEvalEntry> {

        val entries = mutableListOf<GoldenEvalEntry>()
        var currentPart = 0
        var currentSection = ""

        var activeId: String? = null
        var activeQuestionLines = mutableListOf<String>()
        var activeAnswerLines = mutableListOf<String>()
        var readingAnswer = false

        fun flushCurrent() {
            val qId = activeId ?: return
            val rawQuestion = activeQuestionLines.joinToString(" ").trim()
            if (rawQuestion.isNotEmpty()) {
                val tagMatch = ITALIC_TAG_REGEX.find(rawQuestion)
                val tag = tagMatch?.groupValues?.get(1)?.trim()
                val withoutTag = unescapeMarkdown(
                    if (tagMatch != null) rawQuestion.removeRange(tagMatch.range) else rawQuestion
                ).replace(Regex("\\s+"), " ").trim()
                val cleanedQuestion = if (language.lowercase() in setOf("ta", "tamil")) {
                    TRAILING_TAMIL_PAGE_REGEX.replace(withoutTag, "").trim()
                } else {
                    withoutTag
                }
                val rawType = when {
                    currentPart == 3 -> "out-of-book"
                    currentPart == 2 -> "book-back"
                    !tag.isNullOrBlank() -> tag
                    else -> "custom"
                }
                val noteParts = buildList {
                    if (currentSection.isNotBlank()) add(currentSection)
                    if (!tag.isNullOrBlank()) add(tag)
                }
                entries += GoldenEvalEntry(
                    id = "$idPrefix-$qId",
                    question = cleanedQuestion,
                    language = language,
                    packId = packId,
                    sourceFile = fileName,
                    rawType = rawType,
                    reference = unescapeMarkdown(activeAnswerLines.joinToString(" ").trim()),
                    note = noteParts.joinToString(" | ").ifBlank { null },
                )
            }
            activeId = null
            activeQuestionLines = mutableListOf()
            activeAnswerLines = mutableListOf()
            readingAnswer = false
        }

        for (rawLine in lines) {
            val line = rawLine.trim()
            val partMatch = PART_HEADER_REGEX.find(line)
            if (partMatch != null) {
                flushCurrent()
                currentPart = partMatch.groupValues[1].toInt()
                currentSection = ""
                continue
            }
            val sectionMatch = SECTION_HEADER_REGEX.find(line)
            if (sectionMatch != null) {
                flushCurrent()
                currentSection = sectionMatch.groupValues[1].trim()
                continue
            }
            val labeledMatch = LABELED_Q_REGEX.find(line)
            if (labeledMatch != null) {
                flushCurrent()
                activeId = labeledMatch.groupValues[1]
                activeQuestionLines.add(labeledMatch.groupValues[2])
                readingAnswer = false
                continue
            }
            if (currentPart == 3) {
                val numMatch = NUMBERED_Q_REGEX.find(line)
                if (numMatch != null) {
                    flushCurrent()
                    activeId = "R${numMatch.groupValues[1]}"
                    activeQuestionLines.add(numMatch.groupValues[2])
                    readingAnswer = false
                    continue
                }
            }

            if (activeId != null) {
                val ansMatch = ANSWER_LINE_REGEX.find(line)
                if (ansMatch != null) {
                    readingAnswer = true
                    if (ansMatch.groupValues[1].isNotBlank()) {
                        activeAnswerLines.add(ansMatch.groupValues[1].trim())
                    }
                    continue
                }
                if (line.isBlank()) {
                    if (readingAnswer || currentPart == 3) {
                        flushCurrent()
                    }
                    continue
                }
                if (readingAnswer) {
                    if (line.startsWith(">")) {
                        activeAnswerLines.add(line.removePrefix(">").trim())
                    } else {
                        flushCurrent()
                    }
                } else {
                    activeQuestionLines.add(line)
                }
            }
        }
        flushCurrent()
        return entries
    }

    fun loadAll(goldenSetDir: Path): List<GoldenEvalEntry> {
        val result = mutableListOf<GoldenEvalEntry>()
        val jsonl = goldenSetDir.resolve("golden_rag_b_draft.jsonl")
        if (Files.exists(jsonl)) {
            result += loadJsonl(jsonl)
        }
        val crossJsonl = goldenSetDir.resolve("golden_cross_language.jsonl")
        if (Files.exists(crossJsonl)) {
            result += loadJsonl(crossJsonl)
        }
        val mathMd = goldenSetDir.resolve("math_eval_100_questions_and_answers.md")
        if (Files.exists(mathMd)) {
            result += loadMarkdown(
                path = mathMd,
                language = "en",
                packId = PipelineConfig.DEFAULT_MATH_PACK.id,
                idPrefix = "m",
            )
        }
        val tamilMd = goldenSetDir.resolve("tamil_eval_110_questions_and_answers_v2.md")
        if (Files.exists(tamilMd)) {
            result += loadMarkdown(
                path = tamilMd,
                language = "ta",
                packId = PipelineConfig.DEFAULT_TAMIL_PACK.id,
                idPrefix = "t",
            )
        }
        return result
    }

    /**
     * Loads the single-format `golden_route_labels.json` where every entry must be an object:
     * `{ "route": "...", "expectedOutcome": "..." }`. No legacy string format is accepted.
     */
    fun loadRouteLabels(path: Path): Map<String, GoldenRouteLabel> {
        require(Files.exists(path)) { "Golden route labels file not found: $path" }
        return loadRouteLabelsText(Files.readString(path, Charsets.UTF_8), path.toString())
    }

    fun loadRouteLabelsText(text: String, sourceLabel: String = "golden_route_labels.json"): Map<String, GoldenRouteLabel> {
        val entryRegex = Regex(
            "\"([^\"]+)\"\\s*:\\s*\\{\\s*\"route\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"expectedOutcome\"\\s*:\\s*\"([^\"]+)\"\\s*\\}"
        )
        val parsed = linkedMapOf<String, GoldenRouteLabel>()
        for (m in entryRegex.findAll(text)) {
            parsed[m.groupValues[1]] = GoldenRouteLabel(
                route = m.groupValues[2],
                expectedOutcome = m.groupValues[3],
            )
        }
        require(parsed.isNotEmpty()) {
            "No valid {route, expectedOutcome} entries parsed from $sourceLabel"
        }
        return parsed
    }

    private fun unescapeMarkdown(s: String): String = s
        .replace("\\[", "[")
        .replace("\\]", "]")
        .replace("\\<", "<")
        .replace("\\>", ">")
        .replace("\\|", "|")
        .replace("\\.", ".")
        .replace("**", "")
}
