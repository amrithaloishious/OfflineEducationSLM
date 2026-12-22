package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.GlossaryEntry
import com.education.offlineslm.pack.KeywordSearchField
import com.education.offlineslm.pack.PackChunk
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pack.TamilKeywordSearch
import com.education.offlineslm.pipeline.Intent
import com.education.offlineslm.pipeline.PackEvidence
import com.education.offlineslm.pipeline.PackEvidenceProvider
import com.education.offlineslm.pipeline.PackInfo
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.QueryAnalysis
import com.education.offlineslm.pipeline.ScriptType

/**
 * C1: Active-pack-only Concept Query Builder.
 * - Splits Tamil and English spans from [QueryAnalysis]
 * - Expands Tamil <-> English using ONLY the active pack's glossary (never other packs)
 * - Preserves `questionType` (`analysis.intent`)
 */
object ConceptQueryBuilder {

    fun build(
        question: String,
        analysis: QueryAnalysis,
        repository: PackRepository,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): BuiltConceptQuery {
        val rawTamil = analysis.scriptSpans
            .filter { it.type == ScriptType.TAMIL }
            .flatMap { TamilKeywordSearch.tokenize(it.text, config, dropStopWords = true) }
            .distinct()

        val rawEnglish = analysis.scriptSpans
            .filter { it.type == ScriptType.ENGLISH || it.type == ScriptType.DIGIT }
            .flatMap { TamilKeywordSearch.tokenize(it.text, config, dropStopWords = true) }
            .distinct()

        val tamilStems = rawTamil.map { TamilKeywordSearch.stemToken(it, config) }.toSet()
        val englishSet = rawEnglish.map { it.lowercase() }.toSet()

        val expandedTamil = linkedSetOf<String>().apply { addAll(rawTamil) }
        val expandedEnglish = linkedSetOf<String>().apply { addAll(rawEnglish) }
        val matchedGlossary = linkedMapOf<String, GlossaryEntry>()

        if (rawTamil.isNotEmpty() || englishSet.isNotEmpty()) {
            val allGlossary = repository.getAllGlossaryEntries()
            for (entry in allGlossary) {
                val entryTermNorm = TamilKeywordSearch.normalize(entry.term)
                val entryTermStem = TamilKeywordSearch.stemToken(entry.term, config)
                val synNorms = entry.synonyms.map { TamilKeywordSearch.normalize(it) }
                val synStems = entry.synonyms.map { TamilKeywordSearch.stemToken(it, config) }

                val taMatched = (entryTermNorm in rawTamil || entryTermStem in tamilStems) ||
                    synNorms.any { it in rawTamil } ||
                    synStems.any { it in tamilStems }

                val meaningEnTokens = TamilKeywordSearch.tokenize(entry.meaningEn, config, dropStopWords = true)
                    .map { it.lowercase() }
                    .filter { it.length >= 3 }
                val enMatched = englishSet.isNotEmpty() &&
                    meaningEnTokens.isNotEmpty() &&
                    meaningEnTokens.any { it in englishSet }

                if (taMatched || enMatched) {
                    matchedGlossary[entry.entryId] = entry
                    if (entry.term.isNotBlank()) expandedTamil += entry.term
                    entry.synonyms.filter { it.isNotBlank() }.forEach { expandedTamil += it }
                    meaningEnTokens.forEach { expandedEnglish += it }
                }
            }
        }

        return BuiltConceptQuery(
            wholeQuery = question.trim(),
            tamilSpans = rawTamil,
            englishSpans = rawEnglish,
            expandedTamilTerms = expandedTamil.toList(),
            expandedEnglishTerms = expandedEnglish.toList(),
            matchedGlossaryEntries = matchedGlossary.values.toList(),
            questionType = analysis.intent,
            analysis = analysis,
        )
    }
}

/**
 * C2a: BM25 keyword lane using pre-indexed stemmed tokens.
 * - Searches `concept` + `example` chunks freely.
 * - Searches `qa` chunks ONLY on very close matches (`qaMinBm25Score` & `qaMinTermOverlapRatio`).
 * - Never searches `exercise` chunks.
 * - Tamil spans search chunk text; English spans search `title_en + summary_en` (and `text` for English packs).
 * - Safely handles empty `title_en` / `summary_en`.
 */
object ConceptKeywordLane {

    private val ALLOWED_ALL_TYPES = setOf(ChunkType.CONCEPT, ChunkType.EXAMPLE, ChunkType.QA)

    fun search(
        query: BuiltConceptQuery,
        repository: PackRepository,
        config: PipelineConfig = PipelineConfig.DEFAULT,
    ): List<LaneCandidate> {
        val retrievalCfg = config.retrieval
        val lookupCfg = config.tamilLookup
        val candidateLimit = retrievalCfg.candidateLimitPerLane

        val tamilHits = if (query.expandedTamilTerms.isNotEmpty()) {
            repository.searchPreindexedField(
                query = query.expandedTamilTerms.joinToString(" "),
                chunkTypes = ALLOWED_ALL_TYPES,
                field = KeywordSearchField.TAMIL_TEXT,
                limit = candidateLimit * 2,
                config = lookupCfg,
                minScoreOverride = retrievalCfg.minKeywordScoreConcept,
                preExtractedTerms = query.expandedTamilTerms,
            )
        } else {
            emptyList()
        }

        val englishHits = if (query.expandedEnglishTerms.isNotEmpty()) {
            repository.searchPreindexedField(
                query = query.expandedEnglishTerms.joinToString(" "),
                chunkTypes = ALLOWED_ALL_TYPES,
                field = KeywordSearchField.ENGLISH_FIELDS,
                limit = candidateLimit * 2,
                config = lookupCfg,
                minScoreOverride = retrievalCfg.minKeywordScoreConcept,
                preExtractedTerms = query.expandedEnglishTerms,
            )
        } else {
            emptyList()
        }

        if (tamilHits.isEmpty() && englishHits.isEmpty()) return emptyList()

        val totalQueryTerms = maxOf(
            1,
            (query.tamilSpans + query.englishSpans).distinct().size,
        )

        data class Merged(
            val chunk: PackChunk,
            var score: Double,
            var bestSentence: String,
            val matchedTerms: LinkedHashSet<String>,
        )

        val byChunk = LinkedHashMap<String, Merged>()
        for (hit in tamilHits + englishHits) {
            val existing = byChunk[hit.chunk.chunkId]
            if (existing == null) {
                byChunk[hit.chunk.chunkId] = Merged(
                    chunk = hit.chunk,
                    score = hit.score,
                    bestSentence = hit.bestSentence,
                    matchedTerms = linkedSetOf<String>().apply { addAll(hit.matchedTerms) },
                )
            } else {
                existing.score += hit.score
                existing.matchedTerms.addAll(hit.matchedTerms)
                if (existing.bestSentence.isBlank() && hit.bestSentence.isNotBlank()) {
                    existing.bestSentence = hit.bestSentence
                }
            }
        }

        val filtered = byChunk.values.filter { m ->
            when (m.chunk.chunkType) {
                ChunkType.CONCEPT, ChunkType.EXAMPLE -> true
                ChunkType.QA -> {
                    val overlapRatio = m.matchedTerms.size.toDouble() / totalQueryTerms.toDouble()
                    m.score >= retrievalCfg.qaMinBm25Score && overlapRatio >= retrievalCfg.qaMinTermOverlapRatio
                }
                ChunkType.EXERCISE -> false
            }
        }

        return filtered
            .sortedByDescending { it.score }
            .take(candidateLimit)
            .mapIndexed { idx, m ->
                LaneCandidate(
                    chunk = m.chunk,
                    score = m.score,
                    rank = idx + 1,
                    bestSentence = m.bestSentence,
                    matchedTerms = m.matchedTerms,
                )
            }
    }
}

/**
 * C2b: Dense vector lane over precomputed `chunk_vec` embeddings.
 * Embeds the whole query with [TextEmbedder] and filters to `concept` + `example` (+ close `qa`).
 */
object ConceptVectorLane {

    data class VectorLaneOutput(
        val candidates: List<LaneCandidate>,
        val embedMs: Double,
        val vectorSearchMs: Double,
        val vectorAvailable: Boolean,
        val queryEmbedding: FloatArray? = null,
    )

    suspend fun search(
        queryText: String,
        repository: PackRepository,
        embedder: TextEmbedder,
        config: PipelineConfig = PipelineConfig.DEFAULT,
        precomputedEmbedding: FloatArray? = null,
    ): VectorLaneOutput {
        val store = repository.vectorStore
        if (store == null || (!embedder.isReady && precomputedEmbedding == null)) {
            return VectorLaneOutput(
                candidates = emptyList(),
                embedMs = 0.0,
                vectorSearchMs = 0.0,
                vectorAvailable = false,
            )
        }

        val queryVec: FloatArray
        val embedMs: Double
        if (precomputedEmbedding != null) {
            queryVec = precomputedEmbedding
            embedMs = 0.0
        } else {
            val tEmbed = System.nanoTime()
            queryVec = try {
                embedder.embedQuery(queryText)
            } catch (_: Throwable) {
                return VectorLaneOutput(
                    candidates = emptyList(),
                    embedMs = (System.nanoTime() - tEmbed) / 1_000_000.0,
                    vectorSearchMs = 0.0,
                    vectorAvailable = false,
                )
            }
            embedMs = (System.nanoTime() - tEmbed) / 1_000_000.0
        }

        if (queryVec.isEmpty()) {
            return VectorLaneOutput(
                candidates = emptyList(),
                embedMs = embedMs,
                vectorSearchMs = 0.0,
                vectorAvailable = false,
            )
        }

        val tSearch = System.nanoTime()
        val allowedChunkIds = repository.getAllChunks()
            .asSequence()
            .filter { it.chunkType != ChunkType.EXERCISE }
            .map { it.chunkId }
            .toSet()

        val rawHits = store.search(
            queryEmbedding = queryVec,
            allowedChunkIds = allowedChunkIds.ifEmpty { null },
            limit = config.retrieval.candidateLimitPerLane * 2,
        )

        val candidates = rawHits.mapNotNull { hit ->
            val chunk = repository.getChunkById(hit.chunkId) ?: return@mapNotNull null
            when (chunk.chunkType) {
                ChunkType.CONCEPT, ChunkType.EXAMPLE -> chunk to hit.score
                ChunkType.QA -> if (hit.score >= config.retrieval.qaMinVectorScore) chunk to hit.score else null
                ChunkType.EXERCISE -> null
            }
        }
            .take(config.retrieval.candidateLimitPerLane)
            .mapIndexed { idx, (chunk, score) ->
                LaneCandidate(
                    chunk = chunk,
                    score = score.toDouble(),
                    rank = idx + 1,
                )
            }

        val vectorSearchMs = (System.nanoTime() - tSearch) / 1_000_000.0
        return VectorLaneOutput(
            candidates = candidates,
            embedMs = embedMs,
            vectorSearchMs = vectorSearchMs,
            vectorAvailable = true,
            queryEmbedding = queryVec,
        )
    }
}

/**
 * C3: Reciprocal Rank Fusion (RRF) combining BM25 and Vector lanes -> top K chunks.
 */
object ConceptRrfFusion {

    fun fuse(
        bm25Hits: List<LaneCandidate>,
        vectorHits: List<LaneCandidate>,
        rrfK: Int = PipelineConfig.DEFAULT.retrieval.rrfK,
        limit: Int = PipelineConfig.DEFAULT.retrieval.rrfTopK,
    ): List<FusedCandidate> {
        require(rrfK > 0) { "rrfK must be positive, got $rrfK" }
        if (limit <= 0) return emptyList()

        data class Acc(
            val chunk: PackChunk,
            var rrf: Float = 0f,
            var bm25Score: Double? = null,
            var bm25Rank: Int? = null,
            var vectorScore: Float? = null,
            var vectorRank: Int? = null,
            var bestSentence: String = "",
        )

        val accMap = LinkedHashMap<String, Acc>()

        for (hit in bm25Hits) {
            val acc = accMap.getOrPut(hit.chunk.chunkId) { Acc(hit.chunk) }
            if (acc.bm25Rank == null) {
                acc.bm25Rank = hit.rank
                acc.bm25Score = hit.score
                acc.rrf += 1.0f / (rrfK + hit.rank)
                if (acc.bestSentence.isBlank()) acc.bestSentence = hit.bestSentence
            }
        }

        for (hit in vectorHits) {
            val acc = accMap.getOrPut(hit.chunk.chunkId) { Acc(hit.chunk) }
            if (acc.vectorRank == null) {
                acc.vectorRank = hit.rank
                acc.vectorScore = hit.score.toFloat()
                acc.rrf += 1.0f / (rrfK + hit.rank)
            }
        }

        return accMap.values
            .sortedWith(
                compareByDescending<Acc> { it.rrf }
                    .thenByDescending { it.vectorScore ?: Float.NEGATIVE_INFINITY }
                    .thenByDescending { it.bm25Score ?: Double.NEGATIVE_INFINITY }
                    .thenBy { it.chunk.chunkId }
            )
            .take(limit)
            .map {
                FusedCandidate(
                    chunk = it.chunk,
                    rrfScore = it.rrf,
                    bm25Score = it.bm25Score,
                    bm25Rank = it.bm25Rank,
                    vectorScore = it.vectorScore,
                    vectorRank = it.vectorRank,
                    inBothLanes = it.bm25Rank != null && it.vectorRank != null,
                    bestSentence = it.bestSentence,
                )
            }
    }
}

/**
 * C4: Real-evidence gate producing [GateVerdict.PASS], [GateVerdict.UNCERTAIN], or [GateVerdict.FAIL].
 * All thresholds are PLACEHOLDERS in [PipelineConfig.GateThresholds] to be calibrated in Phase 8.
 */
object ConceptRetrievalGate {

    fun evaluate(
        fused: List<FusedCandidate>,
        bm25Hits: List<LaneCandidate>,
        vectorHits: List<LaneCandidate>,
        isCrossLanguage: Boolean,
        questionType: Intent,
        vectorAvailable: Boolean,
        thresholds: PipelineConfig.GateThresholds = PipelineConfig.DEFAULT.gateThresholds,
    ): GateEvaluation {
        val top = fused.firstOrNull()
        val bm25Top5 = bm25Hits.take(5).map { it.chunk.chunkId }.toSet()
        val vecTop5 = vectorHits.take(5).map { it.chunk.chunkId }.toSet()
        val inBothCount = if (bm25Top5.isNotEmpty() && vecTop5.isNotEmpty()) {
            bm25Top5.intersect(vecTop5).size
        } else {
            fused.count { it.inBothLanes }
        }

        val bestVec = fused.mapNotNull { it.vectorScore }.maxOrNull()
        val vecGap = if (vectorHits.size >= 2) {
            (vectorHits[0].score - vectorHits[1].score).toFloat()
        } else if (vectorHits.size == 1) {
            vectorHits[0].score.toFloat()
        } else {
            null
        }
        val topRrf = top?.rrfScore ?: 0f
        val rrfGap = if (fused.size >= 2) topRrf - fused[1].rrfScore else topRrf
        val topBm25 = bm25Hits.firstOrNull()?.score
        val hasKwEvidence = bm25Hits.isNotEmpty()

        val inputs = GateInputs(
            topRrfScore = topRrf,
            rrfGap = rrfGap,
            bestVectorScore = bestVec,
            vectorGap = vecGap,
            topBm25Score = topBm25,
            inBothLanesCount = inBothCount,
            hasKeywordEvidence = hasKwEvidence,
            isCrossLanguage = isCrossLanguage,
            questionType = questionType,
            vectorAvailable = vectorAvailable,
        )

        if (fused.isEmpty()) {
            return GateEvaluation(GateVerdict.FAIL, "no_fused_candidates", inputs)
        }

        val vecAdj = thresholds.questionTypeVectorAdjust[questionType] ?: 0f
        val bm25Adj = thresholds.questionTypeBm25Adjust[questionType] ?: 0.0

        // Keyword-only fallback evaluation when vector lane is unavailable (e.g. JVM without desktop ONNX)
        if (!vectorAvailable) {
            val passMinBm25 = (if (isCrossLanguage) thresholds.crossLangPassMinBm25 else thresholds.sameLangPassMinBm25) + bm25Adj
            val uncMinBm25 = (if (isCrossLanguage) thresholds.crossLangUncertainMinBm25 else thresholds.sameLangUncertainMinBm25)
            val kwScore = topBm25 ?: 0.0
            return when {
                kwScore >= passMinBm25 -> GateEvaluation(GateVerdict.PASS, "keyword_only_pass", inputs)
                kwScore >= uncMinBm25 -> GateEvaluation(GateVerdict.UNCERTAIN, "keyword_only_uncertain", inputs)
                else -> GateEvaluation(GateVerdict.FAIL, "keyword_only_fail", inputs)
            }
        }

        val passMinRrf = if (isCrossLanguage) thresholds.crossLangPassMinRrf else thresholds.sameLangPassMinRrf
        val passMinVec = (if (isCrossLanguage) thresholds.crossLangPassMinVector else thresholds.sameLangPassMinVector) + vecAdj
        val passMinGap = if (isCrossLanguage) thresholds.crossLangPassMinGap else thresholds.sameLangPassMinGap
        val passMinBm25 = (if (isCrossLanguage) thresholds.crossLangPassMinBm25 else thresholds.sameLangPassMinBm25) + bm25Adj

        val uncMinRrf = if (isCrossLanguage) thresholds.crossLangUncertainMinRrf else thresholds.sameLangUncertainMinRrf
        val uncMinVec = (if (isCrossLanguage) thresholds.crossLangUncertainMinVector else thresholds.sameLangUncertainMinVector) + vecAdj
        val uncMinBm25 = if (isCrossLanguage) thresholds.crossLangUncertainMinBm25 else thresholds.sameLangUncertainMinBm25

        val vecVal = bestVec ?: 0f
        val kwVal = topBm25 ?: 0.0
        val gapVal = vecGap ?: 0f

        // Below uncertain floor on both RRF and vector (and weak BM25) -> FAIL
        if (topRrf < uncMinRrf || (vecVal < uncMinVec && kwVal < uncMinBm25)) {
            return GateEvaluation(GateVerdict.FAIL, "below_uncertain_floor", inputs)
        }

        // Cross-language strong pass requires high vector similarity (or dual-lane agreement) + minimum RRF
        // Same-language strong pass requires PASS thresholds + (dual-lane overlap OR strong gap OR strong BM25)
        val hasStrongEvidence = inBothCount > 0 ||
            gapVal >= passMinGap ||
            kwVal >= passMinBm25

        if (topRrf >= passMinRrf && vecVal >= passMinVec && hasStrongEvidence) {
            return GateEvaluation(GateVerdict.PASS, "strong_evidence_pass", inputs)
        }

        // Also allow strong dual-lane evidence when BM25 + vector agree cleanly above uncertain floor
        if (inBothCount > 0 && kwVal >= passMinBm25 && vecVal >= uncMinVec && topRrf >= passMinRrf) {
            return GateEvaluation(GateVerdict.PASS, "dual_lane_agreement_pass", inputs)
        }

        return GateEvaluation(GateVerdict.UNCERTAIN, "moderate_evidence_uncertain", inputs)
    }
}

/**
 * C5: Clean Context Builder.
 * Selects top 2–3 clean chunks inside [PipelineConfig.TokenBudgets.contextBudgetTokens],
 * dropping garbled OCR chunks and exercise-only chunks.
 */
object ConceptContextBuilder {

    fun build(
        fused: List<FusedCandidate>,
        config: PipelineConfig = PipelineConfig.DEFAULT,
        tokenCounter: (String) -> Int = UnavailableConceptSlm::countTokens,
        queryTerms: List<String> = emptyList(),
        isGenericQuestion: Boolean = false,
    ): List<FusedCandidate> {
        val maxChunks = config.retrieval.maxContextChunks
        val budget = config.tokenBudgets.contextBudgetTokens
        val corpusTexts = fused.map { it.chunk.text }
        val selected = mutableListOf<FusedCandidate>()
        var usedTokens = 0

        for (cand in fused) {
            if (selected.size >= maxChunks) break
            val chunk = cand.chunk
            if (chunk.chunkType == ChunkType.EXERCISE) continue
            if (isExerciseOnlyChunk(chunk, config.retrieval)) continue
            val cleanedText = BestSentenceSelector.trimMidWordStart(chunk.text)
            if (isGarbledChunk(cleanedText, config.retrieval)) continue

            val cleanedCand = if (cleanedText != chunk.text) {
                cand.copy(chunk = chunk.copy(text = cleanedText))
            } else {
                cand
            }

            // Drop chunks with ~0 best-sentence score when queryTerms are available,
            // unless semantic vector score is already above the uncertain floor.
            val scoredCand = if (queryTerms.isNotEmpty()) {
                val sel = BestSentenceSelector.select(
                    text = cleanedText,
                    queryTerms = queryTerms,
                    corpusTexts = corpusTexts,
                    isGeneric = isGenericQuestion,
                    config = config,
                )
                val hasStrongSemantic = cand.vectorScore != null &&
                    cand.vectorScore >= config.gateThresholds.sameLangUncertainMinVector
                if (sel.score < config.retrieval.minChunkSentenceScore && !hasStrongSemantic) continue
                cleanedCand.copy(bestSentence = sel.bestSentence)
            } else {
                cleanedCand
            }

            val remainingBudget = budget - usedTokens
            if (remainingBudget <= 0) break

            var finalText = cleanedText
            var chunkTokens = tokenCounter(finalText)
            if (chunkTokens > remainingBudget) {
                // Hard cap: truncate at a sentence boundary; never include an over-budget chunk whole.
                finalText = truncateAtSentenceBoundary(finalText, remainingBudget, tokenCounter)
                chunkTokens = tokenCounter(finalText)
                if (finalText.isBlank() || chunkTokens <= 0 || chunkTokens > remainingBudget) {
                    continue
                }
            }

            val finalCand = if (finalText != scoredCand.chunk.text) {
                scoredCand.copy(chunk = scoredCand.chunk.copy(text = finalText))
            } else {
                scoredCand
            }
            selected += finalCand
            usedTokens += chunkTokens
        }

        return selected
    }

    private fun truncateAtSentenceBoundary(
        text: String,
        maxTokens: Int,
        tokenCounter: (String) -> Int,
    ): String {
        if (maxTokens <= 0) return ""
        val sentences = BestSentenceSelector.splitSentences(text)
        if (sentences.isEmpty()) return ""
        val sb = StringBuilder()
        for (sent in sentences) {
            val candidate = if (sb.isEmpty()) sent else "${sb} $sent"
            if (tokenCounter(candidate) <= maxTokens) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(sent)
            } else {
                break
            }
        }
        if (sb.isNotEmpty()) return sb.toString().trim()

        // Even the first sentence exceeds maxTokens -> trim at word boundary
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val wSb = StringBuilder()
        for (w in words) {
            val candidate = if (wSb.isEmpty()) w else "${wSb} $w"
            if (tokenCounter(candidate) <= maxTokens) {
                if (wSb.isNotEmpty()) wSb.append(' ')
                wSb.append(w)
            } else {
                break
            }
        }
        return wSb.toString().trim()
    }

    fun isGarbledChunk(
        text: String,
        cfg: PipelineConfig.RetrievalConfig = PipelineConfig.DEFAULT.retrieval,
    ): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true

        var total = 0
        var alphaNum = 0
        var replacement = 0
        var punctuationOrJunk = 0

        var i = 0
        while (i < trimmed.length) {
            val cp = trimmed.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isWhitespace(cp)) continue
            total++
            when {
                cp == 0xFFFD || (cp < 0x20 && cp != '\n'.code && cp != '\r'.code && cp != '\t'.code) -> replacement++
                Character.isLetterOrDigit(cp) || cp in 0x0B80..0x0BFF -> alphaNum++
                else -> punctuationOrJunk++
            }
        }

        if (alphaNum < cfg.garbledMinAlphaNumChars) return true
        if (total == 0) return true
        if (replacement.toDouble() / total > cfg.garbledReplacementCharMaxRatio) return true
        if (punctuationOrJunk.toDouble() / total > cfg.garbledNonWordMaxRatio) return true
        // Detect garbled formula placeholders like "HCF(,,)" or runs of isolated symbols
        if (Regex("\\(\\s*,+\\s*\\)|,{2,}").containsMatchIn(trimmed)) return true
        if (Regex("[^\\p{L}\\p{N}\\s()\\[\\]]{4,}").containsMatchIn(trimmed)) return true
        return false
    }

    fun isExerciseOnlyChunk(
        chunk: PackChunk,
        cfg: PipelineConfig.RetrievalConfig = PipelineConfig.DEFAULT.retrieval,
    ): Boolean {
        if (chunk.chunkType == ChunkType.EXERCISE) return true
        val lowerText = chunk.text.trim().lowercase()
        val lowerSec = chunk.section.trim().lowercase()
        val startsExercise = cfg.exerciseOnlyPrefixes.any { prefix ->
            val p = prefix.lowercase()
            lowerText.startsWith(p) || lowerSec == p
        }
        if (!startsExercise) return false
        // If it's short or mostly numbered prompts without prose explanation, treat as exercise-only.
        val sentenceCount = chunk.text.split('.', '?', '\n').count { it.trim().length > 15 }
        val numberedLines = chunk.text.lines().count { line ->
            val t = line.trim()
            t.matches(Regex("^\\d+[.)].*"))
        }
        return numberedLines >= 2 || sentenceCount <= 2
    }
}

/**
 * Real cross-pack evidence provider reusing [ConceptQueryBuilder], [ConceptKeywordLane],
 * and [ConceptVectorLane] across installed packs.
 */
class RealPackEvidenceProvider(
    private val repositoryProvider: (PackInfo) -> PackRepository?,
    private val embedder: TextEmbedder = NoOpTextEmbedder,
    private val config: PipelineConfig = PipelineConfig.DEFAULT,
) : PackEvidenceProvider {

    override fun compareEvidence(
        question: String,
        activePack: PackInfo,
        installedPacks: List<PackInfo>,
        analysis: QueryAnalysis,
    ): List<PackEvidence> {
        if (installedPacks.size <= 1) return emptyList()

        val queryVec: FloatArray? = if (embedder.isReady) {
            kotlinx.coroutines.runBlocking {
                runCatching { embedder.embedQuery(question) }.getOrNull()?.takeIf { it.isNotEmpty() }
            }
        } else {
            null
        }

        val out = mutableListOf<PackEvidence>()
        for (pack in installedPacks) {
            // Do not let a non-math pack outscore an active Math pack on deterministic math intents
            // (calculations, equations, word problems without Tamil script).
            if (activePack.isMathPack &&
                !pack.isMathPack &&
                !analysis.hasTamil &&
                analysis.intent in setOf(Intent.CALCULATION, Intent.EQUATION, Intent.WORD_PROBLEM)
            ) {
                out += PackEvidence(pack = pack, score = 0.0, matchedChunks = 0)
                continue
            }

            val repo = repositoryProvider(pack) ?: continue
            val builtWithGlossary = ConceptQueryBuilder.build(question, analysis, repo, config.tamilLookup)
            // Use direct (unexpanded, non-digit) query spans for cross-pack BM25 comparison so
            // incidental numbers or single-word glossary translations don't steal another pack.
            val directTa = builtWithGlossary.tamilSpans.filterNot { it.all(Char::isDigit) }
            val directEn = builtWithGlossary.englishSpans.filterNot { it.all(Char::isDigit) }
            val directQuery = builtWithGlossary.copy(
                expandedTamilTerms = directTa,
                expandedEnglishTerms = directEn,
                matchedGlossaryEntries = emptyList(),
            )
            val kwHits = ConceptKeywordLane.search(directQuery, repo, config)
            val vecHits = if (queryVec != null && repo.vectorStore != null) {
                kotlinx.coroutines.runBlocking {
                    ConceptVectorLane.search(
                        queryText = question,
                        repository = repo,
                        embedder = embedder,
                        config = config,
                        precomputedEmbedding = queryVec,
                    ).candidates
                }
            } else {
                emptyList()
            }

            val topVec = vecHits.firstOrNull()?.score?.coerceIn(0.0, 1.0) ?: 0.0
            val rawQueryTerms = maxOf(1, (directQuery.tamilSpans + directQuery.englishSpans).distinct().size)
            val topKw = kwHits.firstOrNull()
            val overlapFactor = ((topKw?.matchedTerms?.size ?: 0).toDouble() / rawQueryTerms.toDouble()).coerceIn(0.0, 1.0)
            val topKwNorm = (((topKw?.score ?: 0.0) / 10.0).coerceIn(0.0, 1.0)) * overlapFactor
            val dualBonus = if (kwHits.isNotEmpty() && vecHits.isNotEmpty() &&
                kwHits.take(5).any { kw -> vecHits.take(5).any { it.chunk.chunkId == kw.chunk.chunkId } }
            ) {
                0.15
            } else {
                0.0
            }
            val score = if (queryVec != null && repo.vectorStore != null) {
                (0.65 * topVec + 0.35 * topKwNorm + dualBonus).coerceIn(0.0, 1.0)
            } else {
                topKwNorm
            }

            val matchedIds = (kwHits.map { it.chunk.chunkId } + vecHits.map { it.chunk.chunkId }).distinct().size
            out += PackEvidence(pack = pack, score = score, matchedChunks = matchedIds)
        }
        return out
    }
}
