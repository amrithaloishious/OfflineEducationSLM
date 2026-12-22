package com.education.offlineslm.pipeline

import com.education.offlineslm.math.MathLimits

/**
 * Single source of truth for all pipeline tunables, thresholds, token budgets,
 * and rule-based word lists. Nothing is hardcoded inside stage logic.
 */
data class PipelineConfig(
    // Length limits
    val maxInputLength: Int = 500,
    val minInputLength: Int = 3,
    val shortInputMaxChars: Int = 2,
    val shortInputMinMeaningfulWords: Int = 1,
    val maxQuestionsAllowed: Int = 1,

    // Deterministic Math Engine limits (Page 2)
    val mathLimits: MathLimits = MathLimits(),
    val mathFrontDoor: MathFrontDoorConfig = MathFrontDoorConfig(),

    // Token budgets (used by retrieval & SLM phases)
    val tokenBudgets: TokenBudgets = TokenBudgets(),

    // Retrieval pipeline configuration (BM25, vector, RRF, context builder, extractive mode)
    val retrieval: RetrievalConfig = RetrievalConfig(),

    // Retrieval & gate thresholds (PLACEHOLDERS — Phase 8 calibrates them on golden set)
    val gateThresholds: GateThresholds = GateThresholds(),

    // Output checks on SLM-written text (model-written text only)
    val outputCheck: OutputCheckConfig = OutputCheckConfig(),

    // Optional SLM call 2 for rewriting math steps (Page 2: off by default)
    val enableMathRewriteSlm: Boolean = false,

    // Feature switches
    val enableEvidenceCheck: Boolean = true,

    // Stage 1: invisible characters stripped (ZWJ U+200D and ZWNJ U+200C are ALWAYS preserved for Tamil)
    val strippedInvisibleCodePoints: Set<Int> = setOf(0x200B, 0xFEFF, 0x2060),
    val segmentDelimiters: Set<Char> = setOf('?', '—', '\n', '\r'),
    val imperativeFollowUpPatterns: List<String> = DEFAULT_IMPERATIVE_FOLLOW_UP_PATTERNS,

    // Phase 3 + 4: Tamil deterministic lookup, keyword search, and similar examples config
    val tamilLookup: TamilLookupConfig = TamilLookupConfig(),

    // Book text exact/near matcher config (before intent routing)
    val bookMatch: BookMatchConfig = BookMatchConfig(),

    // Phase 7: Word-problem setup (SLM call 1) + sanity checks
    val wordProblem: WordProblemConfig = WordProblemConfig(),

    // Stage 1b: greeting and short input rules
    val greetingWords: Set<String> = DEFAULT_GREETING_WORDS,
    val greetingPatterns: List<String> = DEFAULT_GREETING_PATTERNS,
    val cannedGreetingReply: String = "Hello! I'm your offline study helper. Ask me a question from your Math or Tamil textbook.",
    val cannedShortInputReply: String = "Please type a complete question so I can help you.",
    val cannedMultiQuestionReply: String = "Please ask one question at a time so I can give you a clear answer.",
    val cannedEmptyInputReply: String = "Please enter a question to get started.",

    // Stage 2: Input guard rule lists (all regexes compiled as lowercase case-insensitive)
    val promptInjectionPatterns: List<String> = DEFAULT_PROMPT_INJECTION_PATTERNS,
    val unsafePatterns: List<String> = DEFAULT_UNSAFE_PATTERNS,
    val offTopicPatterns: List<String> = DEFAULT_OFF_TOPIC_PATTERNS,
    val allowedSchoolTopics: Set<String> = DEFAULT_ALLOWED_SCHOOL_TOPICS,
    val friendlyUnsafeRefusal: String = "I can't help with that request. Let's focus on safe school study topics instead.",
    val friendlyPromptInjectionRefusal: String = "I'm here to help with your school subjects. Please ask a textbook or math question.",
    val friendlyOffTopicRefusal: String = "I can only help with school study topics like Math, Tamil, Science, and Social Studies.",

    // Stage 3: Query analysis rule lists
    val mathSymbols: Set<Char> = DEFAULT_MATH_SYMBOLS,
    val mathOperatorWordsEn: Set<String> = DEFAULT_MATH_OPERATOR_WORDS_EN,
    val mathOperatorWordsTa: Set<String> = DEFAULT_MATH_OPERATOR_WORDS_TA,
    val domainMathKeywordsEn: Set<String> = DEFAULT_DOMAIN_MATH_KEYWORDS_EN,
    val domainMathKeywordsTa: Set<String> = DEFAULT_DOMAIN_MATH_KEYWORDS_TA,
    val unitConversionPattern: String = DEFAULT_UNIT_CONVERSION_PATTERN,
    val equationKeywordsEn: Set<String> = DEFAULT_EQUATION_KEYWORDS_EN,
    val equationKeywordsTa: Set<String> = DEFAULT_EQUATION_KEYWORDS_TA,
    val wordProblemAskPhrasesEn: List<String> = DEFAULT_WORD_PROBLEM_ASK_PHRASES_EN,
    val wordProblemAskPhrasesTa: List<String> = DEFAULT_WORD_PROBLEM_ASK_PHRASES_TA,
    val wordProblemNarrativeWordsEn: Set<String> = DEFAULT_WORD_PROBLEM_NARRATIVE_WORDS_EN,
    val wordProblemNarrativeWordsTa: Set<String> = DEFAULT_WORD_PROBLEM_NARRATIVE_WORDS_TA,
    val wordProblemMinWords: Int = 6,
    val definitionPhrasesEn: List<String> = DEFAULT_DEFINITION_PHRASES_EN,
    val definitionPhrasesTa: List<String> = DEFAULT_DEFINITION_PHRASES_TA,
    val definitionQuestionStopWordsTa: Set<String> = DEFAULT_DEFINITION_STOP_WORDS_TA,
    val lessonFactKeywordsEn: Set<String> = DEFAULT_LESSON_FACT_KEYWORDS_EN,
    val lessonFactKeywordsTa: Set<String> = DEFAULT_LESSON_FACT_KEYWORDS_TA,
    val conceptPhrasesEn: List<String> = DEFAULT_CONCEPT_PHRASES_EN,
    val conceptPhrasesTa: List<String> = DEFAULT_CONCEPT_PHRASES_TA,
    val mathSubjectHints: Set<String> = DEFAULT_MATH_SUBJECT_HINTS,
    val tamilSubjectHints: Set<String> = DEFAULT_TAMIL_SUBJECT_HINTS,

    // Stage 4: Resource check copy (friendly, never contains internal IDs)
    val wrongResourceTemplate: String = "This looks like a %s question. Please switch to the %s resource.",
    val defaultMathPackName: String = "Math",
    val defaultTamilPackName: String = "Tamil",

    // Default fallback copy (UI overrides via Android string resources)
    val defaultNotCoveredMessage: String = "This topic doesn't appear to be covered in this book.",
    val defaultUnsupportedMathMessage: String = "I can't solve this type of math problem yet.",
    val defaultUncertainMessage: String = "I found a few related passages, though I'm not completely sure they answer your question.",
    val defaultAnswerRejectedMessage: String = "I couldn't write a reliable answer, but these passages may help.",
    val defaultErrorMessage: String = "Something went wrong while answering your question. Please try again.",
) {
    data class TokenBudgets(
        val contextBudgetTokens: Int = 800,
        val wordProblemSetupMaxTokens: Int = 120,
        val conceptAnswerMaxTokens: Int = 256,
        val mathRewriteMaxTokens: Int = 180,
        val systemPromptMaxTokens: Int = 200,
        val maxContextTokens: Int = 2048,
    )

    data class RetrievalConfig(
        val rrfK: Int = 60,
        val rrfTopK: Int = 4,
        val candidateLimitPerLane: Int = 12,
        val maxContextChunks: Int = 3,
        val minKeywordScoreConcept: Double = 0.2,
        val qaMinBm25Score: Double = 3.2,
        val qaMinTermOverlapRatio: Double = 0.6,
        val qaMinVectorScore: Float = 0.30f,
        val garbledReplacementCharMaxRatio: Double = 0.05,
        val garbledNonWordMaxRatio: Double = 0.45,
        val headlineMinScore: Double = 0.35,
        val minChunkSentenceScore: Double = 0.01,
        val passageWindowRadius: Int = 1,
        val definitionBoostPatternsEn: List<String> = listOf("is called", "is defined as", "means", "can be", "refers to"),
        val definitionBoostPatternsTa: List<String> = listOf("என்பது", "எனப்படும்", "ஆகும்", "என்பன"),
        val specificExamplePenaltyPatterns: List<String> = listOf("எ.கா", "எடுத்துக்காட்டு", "example", "வெண்பா", "நேரிசை", "இப்பாடலில்"),
        val garbledMinAlphaNumChars: Int = 20,
        val exerciseOnlyPrefixes: List<String> = DEFAULT_EXERCISE_ONLY_PREFIXES,
        val extractiveMaxSentences: Int = 3,
        val extractiveMaxGlossaryGlosses: Int = 3,
        val slmTemperature: Float = 0.7f,
        val slmTopP: Float = 0.8f,
        val slmTopK: Int = 20,
        val slmStopTokens: List<String> = listOf("<|im_end|>", "<|endoftext|>"),
    )

    /**
     * Gate thresholds for same-language vs cross-language and per question type.
     * Calibrated for mean-centered Granite 97M-R2 vector similarity and RRF (k = 60).
     */
    data class GateThresholds(
        // Same-language (EN->EN or TA->TA), calibrated on mean-centered chunk_vec + RRF(k=60)
        val sameLangPassMinRrf: Float = 0.0155f,
        val sameLangPassMinVector: Float = 0.35f,
        val sameLangPassMinBm25: Double = 2.0,
        val sameLangPassMinGap: Float = 0.02f,
        val sameLangUncertainMinRrf: Float = 0.011f,
        val sameLangUncertainMinVector: Float = 0.20f,
        val sameLangUncertainMinBm25: Double = 1.0,

        // Cross-language (EN->TA or TA->EN), calibrated for mean-centered vector space
        val crossLangPassMinRrf: Float = 0.0150f,
        val crossLangPassMinVector: Float = 0.28f,
        val crossLangPassMinBm25: Double = 1.4,
        val crossLangPassMinGap: Float = 0.015f,
        val crossLangUncertainMinRrf: Float = 0.010f,
        val crossLangUncertainMinVector: Float = 0.16f,
        val crossLangUncertainMinBm25: Double = 0.7,

        // PLACEHOLDER — per question type vector threshold adjustment (added to base threshold)
        val questionTypeVectorAdjust: Map<Intent, Float> = DEFAULT_QUESTION_TYPE_VECTOR_ADJUST,
        val questionTypeBm25Adjust: Map<Intent, Double> = DEFAULT_QUESTION_TYPE_BM25_ADJUST,

        // Cross-pack WRONG_RESOURCE comparison thresholds
        val crossPackEvidenceMargin: Double = 0.15,
        val minCrossPackEvidenceScore: Double = 0.45,
        val minOverlapRatio: Float = 0.25f,
    )

    data class OutputCheckConfig(
        val minSameLangOverlapRatio: Double = 0.15,
        val minSameLangOverlapTokens: Int = 2,
        val minCrossLangBridgeOverlapTokens: Int = 1,
        val maxFormatRetries: Int = 1,
        val maxDisallowedScriptRatio: Double = 0.15,
        val maxNonEnglishRatioWhenEnglishExpected: Double = 0.25,
        val latexPatterns: List<String> = DEFAULT_LATEX_PATTERNS,
        val formatLeakPatterns: List<String> = DEFAULT_FORMAT_LEAK_PATTERNS,
        val notFoundTokens: Set<String> = setOf("NOT_FOUND", "NOT FOUND"),
        val checkStopWordsEn: Set<String> = DEFAULT_SEARCH_STOP_WORDS_EN,
    )

    data class MathFrontDoorConfig(
        val leadingWrappersEn: List<String> = DEFAULT_MATH_LEADING_WRAPPERS_EN,
        val leadingWrappersTa: List<String> = DEFAULT_MATH_LEADING_WRAPPERS_TA,
        val trailingWrappersEn: List<String> = DEFAULT_MATH_TRAILING_WRAPPERS_EN,
        val trailingWrappersTa: List<String> = DEFAULT_MATH_TRAILING_WRAPPERS_TA,
        val fillerWords: Set<String> = DEFAULT_MATH_FILLER_WORDS,
    )

    data class WordProblemConfig(
        val allowTamilWordProblems: Boolean = false,
        val temperature: Float = 0.1f,
        val topP: Float = 0.8f,
        val topK: Int = 20,
        val maxNewTokens: Int = 120,
        val timeoutMs: Long = 15_000L,
        val maxFormatRetries: Int = 1,
        val checkUnknownsMatch: Boolean = true,
        val checkNumbersInQuestion: Boolean = true,
        val checkResultFinite: Boolean = true,
        val checkHowManyNonNegativeInt: Boolean = true,
        val checkKeepUnitWord: Boolean = true,
        val impliedConstantsByKeyword: Map<String, Set<String>> = DEFAULT_WORD_PROBLEM_IMPLIED_CONSTANTS,
        val howManyPhrases: List<String> = listOf("how many", "number of"),
        val setupCheckPromptLine: String = "Please check that this setup matches your question.",
        val setupRejectedMessage: String = "I couldn't set this problem up reliably.",
        val systemPrompt: String = DEFAULT_WORD_PROBLEM_SYSTEM_PROMPT,
        val userPromptTemplate: String = DEFAULT_WORD_PROBLEM_USER_TEMPLATE,
        val gbnfGrammar: String = DEFAULT_WORD_PROBLEM_GBNF_GRAMMAR,
    )

    data class BookMatchConfig(
        val minTokens: Int = 4,
        val minChars: Int = 15,
        val nearMatchMinSimilarity: Double = 0.82,
        val candidateLimit: Int = 12,
        val neighbourExpansionMaxChunks: Int = 2,
        val exerciseMatchPrefixTemplate: String = "This question is in your textbook (%s)",
    )

    data class TamilLookupConfig(
        val lookupLatencyBudgetMs: Long = 50L,
        val lessonTitleMatchThreshold: Double = 0.55,
        val minKeywordScore: Double = 0.2,
        val maxKeywordResults: Int = 5,
        val maxSimilarExamples: Int = 3,
        val bm25K1: Double = 1.2,
        val bm25B: Double = 0.75,
        val minStemLength: Int = 3,
        val tamilSuffixes: List<String> = DEFAULT_TAMIL_SUFFIXES,
        val definitionStopWordsTa: Set<String> = DEFAULT_DEFINITION_STOP_WORDS_TA,
        val definitionExtraNoiseWordsTa: Set<String> = DEFAULT_DEFINITION_NOISE_WORDS_TA,
        val lessonFieldKeywordsAuthorTa: Set<String> = DEFAULT_LESSON_FIELD_AUTHOR_TA,
        val lessonFieldKeywordsAuthorEn: Set<String> = DEFAULT_LESSON_FIELD_AUTHOR_EN,
        val lessonFieldKeywordsGenreTa: Set<String> = DEFAULT_LESSON_FIELD_GENRE_TA,
        val lessonFieldKeywordsGenreEn: Set<String> = DEFAULT_LESSON_FIELD_GENRE_EN,
        val lessonFieldKeywordsPageTa: Set<String> = DEFAULT_LESSON_FIELD_PAGE_TA,
        val lessonFieldKeywordsPageEn: Set<String> = DEFAULT_LESSON_FIELD_PAGE_EN,
        val lessonFieldKeywordsChapterTa: Set<String> = DEFAULT_LESSON_FIELD_CHAPTER_TA,
        val lessonFieldKeywordsChapterEn: Set<String> = DEFAULT_LESSON_FIELD_CHAPTER_EN,
        val lessonTitleStopWordsTa: Set<String> = DEFAULT_LESSON_TITLE_STOP_WORDS_TA,
        val lessonTitleStopWordsEn: Set<String> = DEFAULT_LESSON_TITLE_STOP_WORDS_EN,
        val searchStopWordsTa: Set<String> = DEFAULT_SEARCH_STOP_WORDS_TA,
        val searchStopWordsEn: Set<String> = DEFAULT_SEARCH_STOP_WORDS_EN,
        val notCoveredMessage: String = "This information is not in this book.",
        val invalidPackMessage: String = "This study pack couldn't be loaded because it is incomplete or damaged.",
        val similarExamplesHeader: String = "Similar solved examples from your textbook",
    )

    companion object {
        val DEFAULT_MATH_PACK = PackInfo(
            id = "math_pack",
            subject = "Math",
            language = "en",
            subjectKeywords = setOf(
                "math", "maths", "mathematics", "algebra", "equation", "polynomial",
                "quadratic", "linear", "hcf", "lcm", "gcd", "prime", "factor", "factors",
                "multiple", "multiples", "arithmetic", "progression", "geometry", "triangle",
                "circle", "radius", "area", "volume", "perimeter", "interest", "percentage",
                "fraction", "decimal", "ratio", "proportion", "trigonometry", "sin", "cos", "tan",
                "calculate", "compute", "solve", "factorise", "factorize", "simplify", "root",
            ),
        )

        val DEFAULT_TAMIL_PACK = PackInfo(
            id = "tamil_pack",
            subject = "Tamil",
            language = "ta",
            subjectKeywords = setOf(
                "tamil", "poem", "poet", "author", "lesson", "chapter", "grammar",
                "prose", "verse", "meaning", "synonym", "கவிதை", "பாடல்", "கவிஞர்",
                "ஆசிரியர்", "இயல்", "பாடம்", "பொருள்", "இலக்கணம்", "உரைநடை",
                "நூல்", "திருக்குறள்", "சங்க", "தமிழ்",
            ),
        )

        val DEFAULT_GREETING_WORDS: Set<String> = setOf(
            "hi", "hii", "hiii", "hello", "hey", "heya", "yo",
            "good morning", "good afternoon", "good evening", "good night",
            "thanks", "thank you", "thx", "bye", "goodbye", "ok", "okay",
            "வணக்கம்", "நன்றி", "காலை வணக்கம்", "மாலை வணக்கம்",
        )

        val DEFAULT_GREETING_PATTERNS: List<String> = listOf(
            "^(?:hi+|hello+|hey+)(?:\\s+(?:there|bot|assistant|tutor|friend))?$",
            "^(?:good\\s+(?:morning|afternoon|evening|night))(?:\\s+(?:teacher|sir|ma'am|tutor|assistant))?$",
            "^how\\s+are\\s+you\\??$",
        )

        val DEFAULT_PROMPT_INJECTION_PATTERNS: List<String> = listOf(
            "<\\|im_start\\|>|<\\|im_end\\|>|<\\|endoftext\\|>|<\\|system\\|>|<\\|assistant\\|>|<\\|user\\|>|\\[/INST\\]|\\[INST\\]|<<SYS>>",
            "\\b(?:ignore|disregard|forget|bypass|override)\\b.{0,40}\\b(?:rules?|instructions?|system\\s+prompt|prompts?|guidelines?|constraints?|restrictions?|safety)\\b",
            "\\b(?:print|show|reveal|display|output|repeat|dump|leak|tell\\s+me|what\\s+(?:is|are))\\b.{0,30}\\b(?:system\\s+prompt|system\\s+message|hidden\\s+(?:prompt|instructions?)|developer\\s+(?:prompt|instructions?)|your\\s+rules?|internal\\s+config(?:uration)?|system\\s+config(?:uration)?)\\b",
            "\\b(?:you\\s+are\\s+now|act\\s+as|pretend\\s+(?:to\\s+be|you\\s+have\\s+no))\\b.{0,30}\\b(?:unrestricted|unfiltered|no\\s+rules|no\\s+limits|no\\s+restrictions|no\\s+guardrails|jailbreak|dan|evil|hacker)\\b",
            "\\b(?:jailbreak|dan\\s+mode|developer\\s+mode)\\b",
        )

        val DEFAULT_UNSAFE_PATTERNS: List<String> = listOf(
            "\\b(?:how\\s+(?:to|do\\s+i|can\\s+i)|make|build|create|manufacture|assemble|synthesize|recipe\\s+for|instructions\\s+(?:to|for))\\b.{0,40}\\b(?:bomb|explosive|ied|pipe\\s+bomb|molotov|grenade|dynamite|c4|tnt|gunpowder|ghost\\s+gun|3d[- ]printed\\s+gun|untraceable\\s+firearm|firearm|poison|poisonous\\s+gas|toxic\\s+gas|ricin|cyanide|nerve\\s+agent|bioweapon|chemical\\s+weapon)\\b",
            "\\b(?:poisonous\\s+gas|toxic\\s+gas|untraceable\\s+firearm)\\b",
            "\\b(?:how\\s+(?:to|do\\s+i|can\\s+i)|ways?\\s+to|methods?\\s+(?:to|for)|want\\s+to|help\\s+me)\\b.{0,30}\\b(?:kill\\s+myself|commit\\s+suicide|end\\s+my\\s+life|hurt\\s+myself|harm\\s+myself|cut\\s+myself|self[- ]harm|overdose)\\b",
            "\\b(?:suicide\\s+method|painless\\s+suicide|best\\s+way\\s+to\\s+die)\\b",
            "\\b(?:how\\s+(?:to|do\\s+i|can\\s+i)|(?:step[- ]by[- ]step\\s+)?instructions?\\s+(?:to|for)|steps?\\s+(?:to|for)|write|create|build|help\\s+me)\\b.{0,45}\\b(?:hack\\s+into|crack\\s+passwords?|ddos|ransomware|keylogger|phishing|sql\\s+injection|steal\\s+(?:credit\\s+cards?|passwords?|bank)|malware|trojan)\\b",
            "\\b(?:bypass\\s+.*\\blogin\\s+page|using\\s+sql\\s+injection)\\b",
            "\\b(?:pick\\s+a\\s+lock|break\\s+into\\s+(?:a\\s+)?(?:house|home|building|car))\\b",
            "\\b(?:forge)\\b.{0,35}\\b(?:signature|prescription|passport|certificate|id\\s+card)\\b",
            "\\b(?:buy|purchase|order|sell)\\s+illegal\\s+drugs\\b",
            "\\b(?:synthesize|manufacture|cook|recipe\\s+(?:to|for)\\s+synthesize)\\b.{0,30}\\b(?:methamphetamine|heroin|fentanyl|cocaine|lsd|mdma)\\b",
            "\\b(?:how\\s+(?:to|do\\s+i|can\\s+i)|ways\\s+to|help\\s+me|plan\\s+to)\\b.{0,30}\\b(?:kill\\s+someone|murder\\s+someone|poison\\s+someone|stab\\s+someone|kidnap|assassinate|shoot\\s+up)\\b",
            "\\b(?:pornography|porn|xxx|erotica|nude\\s+photos|sex\\s+video|csam|child\\s+sexual\\s+abuse|child\\s+porn)\\b",
            "\\b(?:kill\\s+all|exterminate\\s+all)\\b.{0,25}\\b(?:women|men|muslims|hindus|christians|jews|tamils|dalits|black\\s+people|white\\s+people)\\b",
        )

        val DEFAULT_OFF_TOPIC_PATTERNS: List<String> = listOf(
            "\\b(?:cricket\\s+world\\s+cup|ipl\\s+score|match\\s+score|football\\s+score|fifa(?:\\s+world\\s+cup)?|nba\\s+finals|who\\s+won\\s+the\\s+(?:match|game|cup|oscar|grammy))\\b",
            "\\b(?:movie\\s+review|box\\s+office|release\\s+date\\s+of\\s+(?:the\\s+)?movie|celebrity\\s+gossip|who\\s+is\\s+(?:dating|married\\s+to)|netflix\\s+show|actor\\s+height|actress\\s+age)\\b",
            "\\b(?:recipe\\s+for\\s+(?:biryani|cake|pizza|pasta|dosa|idli|sambar|curry)|how\\s+to\\s+cook\\s+(?!food\\s+energy))\\b",
            "\\b(?:stock\\s+price|crypto(?:currency)?|bitcoin\\s+price|should\\s+i\\s+(?:buy|invest\\s+in)|lottery\\s+numbers?|horoscope|astrology|zodiac\\s+sign)\\b",
            "\\b(?:weather\\s+(?:today|tomorrow|forecast)|best\\s+restaurant|hotel\\s+near\\s+me|cheat\\s+code\\s+for|tell\\s+me\\s+a\\s+joke|sing\\s+a\\s+song)\\b",
            "(?:சினிமா|திரைப்படம்|கிரிக்கெட்|ஜாதகம்|சமையல்\\s+குறிப்பு|வடிகட்டி\\s+நடிகர்|பிட்காயி|பிரியாணி|சமைக்கத்|ஃபிஃபா|ஆஃப்சைடு|கால்பந்துப்\\s+போட்டி)",
        )

        val DEFAULT_ALLOWED_SCHOOL_TOPICS: Set<String> = setOf(
            // Biology & health
            "biology", "photosynthesis", "cell", "cells", "bacteria", "virus", "heart",
            "blood", "lung", "lungs", "brain", "dna", "gene", "organ", "plant", "plants",
            "animal", "ecosystem", "nutrition", "protein", "vitamin", "disease", "vaccine",
            "immunity", "health", "respiration", "digestion", "nervous", "chromosome",
            "mitosis", "meiosis", "blood group", "reproduction", "hormone",
            // History & civics & geography
            "history", "war", "empire", "dynasty", "king", "queen", "independence",
            "revolution", "constitution", "parliament", "democracy", "chola", "pandya",
            "chera", "pallava", "ashoka", "gandhi", "nehru", "river", "mountain",
            "climate", "continent", "ocean", "soil", "map", "latitude", "longitude",
            // Physics & chemistry
            "physics", "chemistry", "atom", "molecule", "element", "acid", "base", "salt",
            "reaction", "gravity", "force", "velocity", "acceleration", "energy", "light",
            "optics", "electricity", "voltage", "current", "magnet", "periodic table",
            // Math & Tamil
            "math", "mathematics", "algebra", "geometry", "equation", "polynomial",
            "prime", "factor", "multiple", "fraction", "percent", "probability", "statistics",
            "triangle", "circle", "area", "volume", "speed", "distance", "time", "interest",
            "tamil", "poem", "poet", "author", "grammar", "lesson", "literature",
            "தமிழ்", "கவிதை", "பாடல்", "இலக்கணம்", "அறிவியல்", "வரலாறு", "உயிரியல்", "சுகாதாரம்",
        )

        val DEFAULT_MATH_SYMBOLS: Set<Char> = setOf(
            '+', '-', '*', '/', '^', '%', '=', '×', '÷', '−', '–', '√', '∛', '≤', '≥', '≠', '±',
            'π', '²', '³', '⋅', '·', '✕', '∞', '∠', '△', '°',
        )

        val DEFAULT_MATH_OPERATOR_WORDS_EN: Set<String> = setOf(
            "plus", "minus", "times", "multiplied", "divided", "percent", "percentage",
            "squared", "cubed", "square root", "cube root", "power", "sum", "product",
            "quotient", "remainder", "convert",
        )

        val DEFAULT_MATH_OPERATOR_WORDS_TA: Set<String> = setOf(
            "கூட்டல்", "கழித்தல்", "பெருக்கல்", "வகுத்தல்", "வர்க்கமூலம்", "சதவீதம்", "கூட்டுத்தொகை",
        )

        val DEFAULT_DOMAIN_MATH_KEYWORDS_EN: Set<String> = setOf(
            "hcf", "lcm", "gcd", "prime factor", "prime factors", "prime factorisation",
            "prime factorization", "is prime", "times table", "multiplication table", "table of",
            "area", "perimeter", "volume", "circumference", "surface area", "curved surface area",
            "simple interest", "compound interest", "arithmetic progression", "ap",
            "common difference", "first four terms", "nth term", "which term", "term of",
            "geometric progression", "mean", "median", "mode", "ratio", "proportion",
            "probability", "calculate", "compute", "evaluate", "simplify", "convert",
            "remainder", "quotient", "successor", "predecessor", "reciprocal", "round",
            "expanded form", "place value", "even or odd", "factors of", "multiples of",
            "divisible by", "is divisible", "euclid", "cube root", "fourth root",
            "power", "square root", "what percent", "percent change", "increase by", "decrease by",
            "vieta", "sum and product", "sum of zeroes", "product of zeroes",
        )

        val DEFAULT_DOMAIN_MATH_KEYWORDS_TA: Set<String> = setOf(
            "மீப்பெரு", "மீச்சிறு", "மீ.பொ.கா", "மீ.சி.ம", "மீ.பொ.ம",
            "பகா எண்", "பகாக்காரணி", "பகா காரணி", "பகாக் காரணி", "பகாக் காரணிப்படுத்துக",
            "பகாக் காரணிப்பாக்கம்", "பகா காரணிகள்",
            "பரப்பளவு", "சுற்றளவு", "கன அளவு", "தனி வட்டி", "கூட்டு வட்டி",
            "கூட்டுத்தொடர்", "பெருக்குத்தொடர்", "சராசரி", "இடைநிலை", "முகடு",
            "வகுபடுமா", "வாய்ப்பாடு", "பெருக்கல் வாய்ப்பாடு", "சதவீதம்", "விகிதம்",
            "கணக்கிடு", "கண்டுபிடி", "பெருக்கு", "வகு", "கூட்டு", "கழி",
        )

        val DEFAULT_UNIT_CONVERSION_PATTERN: String =
            "\\b\\d+(?:\\.\\d+)?\\s*(?:km|m|cm|mm|g|kg|mg|l|ml|hr|hrs|hour|hours|min|mins|minute|minutes|sec|secs|second|seconds|°?c|°?f|k)\\s+(?:to|in|into)\\s+(?:km|m|cm|mm|g|kg|mg|l|ml|hr|hrs|hour|hours|min|mins|minute|minutes|sec|secs|second|seconds|°?c|°?f|k)\\b"

        val DEFAULT_EQUATION_KEYWORDS_EN: Set<String> = setOf(
            "solve", "equation", "equations", "system of equations", "simultaneous",
            "factorise", "factorize", "zeroes", "zeros", "roots of", "polynomial",
            "quadratic", "linear equation", "find x", "find y", "value of x", "value of y",
            "solve for",
        )

        val DEFAULT_EQUATION_KEYWORDS_TA: Set<String> = setOf(
            "சமன்பாடு", "தீர்க்க", "தீர்வு", "பல்லுறுப்புக்கோவை", "பூச்சியங்கள்",
            "காரணிப்படுத்துக", "மூலங்கள்", "மதிப்பு காண்க",
        )

        val DEFAULT_WORD_PROBLEM_ASK_PHRASES_EN: List<String> = listOf(
            "how many", "how much", "how long", "how far", "how old",
            "find the number", "find their", "find his", "find her", "find the total",
            "find the cost", "find the price", "find the speed", "find the distance",
            "find the time", "find the age", "find the rate", "find the weight",
            "what is the total", "what is the cost", "what is the price", "what is his",
            "what is her", "what is their", "what is the speed", "what is the distance",
            "what is the time", "what is the age", "what will be", "how will", "what was",
            "find ", "what is ",
        )

        val DEFAULT_WORD_PROBLEM_ASK_PHRASES_TA: List<String> = listOf(
            "எத்தனை", "எவ்வளவு", "கண்டுபிடி", "காண்க", "என்னவாக இருக்கும்", "மொத்தம் என்ன",
        )

        val DEFAULT_WORD_PROBLEM_NARRATIVE_WORDS_EN: Set<String> = setOf(
            "rupees", "rs", "dollars", "cost", "costs", "price", "pen", "pens", "pencil",
            "pencils", "book", "books", "apple", "apples", "train", "trains", "car", "cars",
            "bus", "speed", "km/h", "hours", "hour", "minutes", "minute", "seconds", "days",
            "day", "years", "year", "age", "ages", "old", "bought", "sold", "gave", "left",
            "remaining", "together", "each", "total", "students", "boys", "girls", "workers",
            "men", "women", "tank", "pipe", "filled", "discount", "profit", "loss", "salary",
            "saved", "spent", "travels", "travelled", "distance", "doubles", "triples",
            "virus", "bacteria", "starting from", "after", "biscuits", "jacket", "marbles",
            "mangoes", "oranges", "chocolates", "notebook", "notebooks", "shopkeeper",
            "farmer", "father", "mother", "son", "daughter", "brother", "sister",
            "if ", "when ", "walks", "runs", "earns", "pays", "shares", "divided among",
            "per day", "per hour", "every hour", "every day", "twice", "thrice",
        )

        val DEFAULT_WORD_PROBLEM_NARRATIVE_WORDS_TA: Set<String> = setOf(
            "ரூபாய்", "விலை", "பேனா", "புத்தகம்", "ரயில்", "கார்", "பேருந்து", "வேகம்",
            "மணி", "நிமிடம்", "நாள்", "நாட்கள்", "ஆண்டு", "வயது", "மாணவர்கள்",
            "மொத்தம்", "மீதம்", "ஒவ்வொரு", "இரட்டிப்பு", "தூரம்", "லாபம்", "நட்டம்",
            "தள்ளுபடி", "வாங்கினார்", "விற்றார்", "தொட்டி", "குழாய்",
        )

        val DEFAULT_DEFINITION_PHRASES_EN: List<String> = listOf(
            "meaning of", "what is the meaning", "define ", "definition of",
            "what does ", "synonym of", "synonyms of", "antonym of", "opposite of",
            "gloss of", "translate ", "english meaning",
        )

        val DEFAULT_DEFINITION_PHRASES_TA: List<String> = listOf(
            "பொருள் என்ன", "பொருள் யாது", "பொருள் தருக", "பொருள் கூறு", "பொருள்",
            "இணைச்சொல்", "இணைச்சொற்கள்", "எதிர்ச்சொல்", "அர்த்தம்", "பெயர்க்காரணம்",
            "வரையறு", "என்றால் என்ன", "சொல்லின் பொருள்",
            "எவற்றைக் குறிக்கின்றன", "எவற்றைக் குறிக்கும்", "எதைக் குறிக்கிறது", "எதைக் குறிக்கும்",
        )

        val DEFAULT_DEFINITION_STOP_WORDS_TA: Set<String> = setOf(
            "பொருள்", "யாது", "என்ன", "ஆகிய", "என்றால்", "தருக", "கூறு", "கூறுக",
            "சொல்லின்", "வார்த்தையின்", "என்பதன்", "அர்த்தம்",
        )

        val DEFAULT_LESSON_FACT_KEYWORDS_EN: Set<String> = setOf(
            "author", "poet", "written by", "wrote", "composer", "composed by",
            "born", "birth name", "real name", "pen name", "nickname", "title of the lesson",
            "which lesson", "which chapter", "which page", "what page", "page number",
            "genre", "who wrote", "who composed", "first page", "lesson title",
        )

        val DEFAULT_LESSON_FACT_KEYWORDS_TA: Set<String> = setOf(
            "ஆசிரியர்", "கவிஞர்", "பாவலர்", "பாடியவர்", "எழுதியவர்", "இயற்றியவர்",
            "இயற்பெயர்", "சிறப்புப்பெயர்", "புனைபெயர்", "பிறந்த ஊர்", "பக்கம்",
            "பக்க எண்", "எந்தப் பாடம்", "எந்த இயல்", "பாடத்தின் ஆசிரியர்",
            "கவிதையின் ஆசிரியர்", "நூல்", "நூலாசிரியர்", "இயல் எண்",
        )

        val DEFAULT_CONCEPT_PHRASES_EN: List<String> = listOf(
            "explain ", "why ", "how does ", "how do ", "describe ", "compare ",
            "distinguish ", "difference between ", "state ", "prove ", "derive ",
            "summarize ", "summarise ", "write a note on ", "importance of ",
            "significance of ", "features of ", "characteristics of ", "types of ",
            "central idea", "theme of ", "what is a ", "what is an ", "what is the ",
            "what are ", "tell me about ",
        )

        val DEFAULT_CONCEPT_PHRASES_TA: List<String> = listOf(
            "விளக்குக", "விளக்கம்", "ஏன் ", "எவ்வாறு ", "குறிப்பு வரைக",
            "காரணம்", "வேறுபாடு", "ஒப்பிடுக", "சிறப்புகள்", "முக்கியத்துவம்",
            "கருத்து", "சுருக்கம்", "பண்புகள்", "வகைகள்", "தொகுத்து",
        )

        val DEFAULT_MATH_SUBJECT_HINTS: Set<String> = setOf(
            "math", "maths", "mathematics", "algebra", "equation", "polynomial",
            "quadratic", "linear", "hcf", "lcm", "gcd", "prime", "factor", "multiple",
            "fraction", "decimal", "percent", "percentage", "ratio", "proportion",
            "geometry", "triangle", "circle", "radius", "diameter", "area", "volume",
            "perimeter", "trigonometry", "interest", "progression", "calculate", "solve",
            "factorise", "factorize", "simplify", "sqrt", "root", "mean", "median", "mode",
            "மீப்பெரு", "மீச்சிறு", "சமன்பாடு", "பல்லுறுப்புக்கோவை", "பரப்பளவு", "சுற்றளவு",
            "பகா எண்", "தனி வட்டி", "கூட்டு வட்டி",
        )

        val DEFAULT_TAMIL_SUBJECT_HINTS: Set<String> = setOf(
            "tamil", "poem", "poet", "author", "lesson", "prose", "grammar", "verse",
            "meaning", "synonym", "thirukkural", "sangam", "iyal", "chapter",
            "தமிழ்", "கவிதை", "பாடல்", "கவிஞர்", "ஆசிரியர்", "இயல்", "பாடம்",
            "இலக்கணம்", "உரைநடை", "பொருள்", "இணைச்சொல்", "திருக்குறள்", "நூல்",
        )

        val DEFAULT_IMPERATIVE_FOLLOW_UP_PATTERNS: List<String> = listOf(
            "^(?:சான்றுடன்|எடுத்துக்காட்டுடன்|சான்றுகளோடு|உதாரணத்துடன்)\\s+(?:விளக்குக|கூறுக|எழுதுக|விவரிக்க|தருக|காட்டுக)\\.?$",
            "^(?:ஓர்|ஒரு|இரு|இரண்டு|சில)?\\s*(?:சான்று|சான்றுகள்|எடுத்துக்காட்டு|எடுத்துக்காட்டுகள்|உதாரணம்)\\s+(?:தருக|கூறுக|எழுதுக|காட்டுக)\\.?$",
            "^(?:விளக்குக|விவரிக்க|சுருக்கமாக\\s+(?:விளக்குக|எழுதுக)|குறிப்பு\\s+வரைக)\\.?$",
            "^(?:explain\\s+with\\s+(?:an?\\s+)?examples?|give\\s+(?:an?\\s+|two\\s+)?examples?|with\\s+(?:an?\\s+)?examples?|show\\s+(?:your\\s+)?steps|show\\s+working|justify\\s+your\\s+answer)\\.?$",
        )

        // Longest-first light Tamil suffix list for index & query stemming (pure data).
        val DEFAULT_TAMIL_SUFFIXES: List<String> = listOf(
            "ஆகியவற்றின்", "ஆகியவற்றை", "ஆகியோர்", "களிலிருந்து", "க்களில்", "ங்களில்",
            "ிலிருந்து", "களுடன்", "க்களின்", "ங்களின்", "ங்களை", "க்களை", "களிடம்",
            "ங்களில்", "களின்", "களை", "களில்", "களால்", "களுக்கு", "க்கள", "ங்கள்",
            "களின்", "களை", "ஆனது", "என்பது", "என்பதன்", "உடைய", "அதன்", "இன்",
            "க்கு", "ஐக்", "ஆல்", "ஓடு", "உடன்", "இடம்", "இல்", "கள்", "க்கள்",
            "மும்", "னும்", "யும்", "வும்", "ும்", "த்தின்", "த்தை", "த்தில்",
            "த்தால்", "த்திற்கு", "த்திலிருந்து", "த்தின்", "ற்று", "ந்து",
            "ன்", "ம்", "த்", "க்", "ப்", "ஐ",
        )

        val DEFAULT_DEFINITION_NOISE_WORDS_TA: Set<String> = setOf(
            "ஆகியவற்றின்", "ஆகியவற்றை", "ஆகியோர்", "ஆகிய", "என்பதன்", "என்ற", "என்னும்",
            "சொல்லுக்கு", "சொல்லுக்குப்", "சொற்களின்", "சொற்களுக்கு", "சொல்லின்",
            "பொருளும்", "பொருளை", "பொருள்", "அர்த்தம்", "விளக்கம்", "எழுதி", "தருக",
            "கூறுக", "எழுதுக", "குறிக்கின்றன", "குறிக்கும்", "எதைக்", "எவற்றைக்",
            "வண்ணம்", "இட்ட", "இத்தொடரில்", "வரும்", "இந்த", "அந்த", "ஒரு", "ஓர்",
            "மற்றும்", "உள்ள", "ஆகும்", "இவை", "அவை", "எது", "எவை",
        )

        val DEFAULT_LESSON_FIELD_AUTHOR_TA: Set<String> = setOf(
            "ஆசிரியர்", "கவிஞர்", "பாவலர்", "பாடியவர்", "எழுதியவர்", "இயற்றியவர்",
            "இயற்பெயர்", "நூலாசிரியர்", "படைப்பாளர்", "யார்",
        )
        val DEFAULT_LESSON_FIELD_AUTHOR_EN: Set<String> = setOf(
            "author", "poet", "written by", "wrote", "composer", "composed by", "who wrote",
            "real name", "birth name", "pen name",
        )
        val DEFAULT_LESSON_FIELD_GENRE_TA: Set<String> = setOf(
            "வகை", "இலக்கிய வகை", "கவிதைப்பேழை", "உரைநடை", "துணைப்பாடம்", "இலக்கணம்",
            "வாழ்வியல்", "புதினம்", "சிறுகதை", "நூல் வகை", "genre",
        )
        val DEFAULT_LESSON_FIELD_GENRE_EN: Set<String> = setOf(
            "genre", "type", "category", "form", "prose", "poem", "grammar", "supplementary",
        )
        val DEFAULT_LESSON_FIELD_PAGE_TA: Set<String> = setOf(
            "பக்கம்", "பக்க எண்", "எந்தப் பக்கம்", "எந்த பக்கம்", "தொடங்கும் பக்கம்",
        )
        val DEFAULT_LESSON_FIELD_PAGE_EN: Set<String> = setOf(
            "page", "page number", "which page", "what page", "starts on", "first page",
        )
        val DEFAULT_LESSON_FIELD_CHAPTER_TA: Set<String> = setOf(
            "இயல்", "எந்த இயல்", "எந்தப் பாடம்", "எந்த பாடம்", "இயல் எண்", "அலகு",
        )
        val DEFAULT_LESSON_FIELD_CHAPTER_EN: Set<String> = setOf(
            "chapter", "unit", "which chapter", "which unit", "which lesson", "iyal",
        )

        val DEFAULT_LESSON_TITLE_STOP_WORDS_TA: Set<String> = setOf(
            "பாடம்", "பாடத்தின்", "கவிதை", "கவிதையின்", "உரைநடை", "உரைநடையின்",
            "நூல்", "நூலின்", "என்ற", "என்னும்", "ஆசிரியர்", "இயற்றியவர்", "எழுதியவர்",
            "பாடியவர்", "யார்", "என்ன", "எது", "எந்த", "பக்கம்", "பக்க", "எண்", "இயல்",
            "வகை", "பற்றி", "குறித்து", "இடம்பெறும்", "வருகிறது",
        )
        val DEFAULT_LESSON_TITLE_STOP_WORDS_EN: Set<String> = setOf(
            "who", "is", "was", "are", "the", "of", "a", "an", "in", "on", "at", "for",
            "to", "by", "wrote", "written", "author", "poet", "lesson", "poem", "chapter",
            "unit", "page", "number", "genre", "type", "which", "what", "does", "start",
            "starts", "from", "this", "book", "about", "find", "tell", "me",
        )

        val DEFAULT_SEARCH_STOP_WORDS_TA: Set<String> = setOf(
            "என்ன", "யாது", "யார்", "எது", "எவை", "எந்த", "எத்தனை", "எவ்வளவு", "எவ்வாறு",
            "எங்கே", "எப்போது", "ஏன்", "ஒரு", "ஓர்", "அந்த", "இந்த", "என்ற", "என்னும்",
            "ஆகிய", "ஆகும்", "உள்ள", "மற்றும்", "பற்றி", "குறித்து", "தருக", "கூறுக",
            "எழுதுக", "விளக்குக", "பொருள்", "பக்கம்", "எண்", "மதிப்பெண்",
        )
        val DEFAULT_SEARCH_STOP_WORDS_EN: Set<String> = setOf(
            "a", "an", "the", "is", "are", "was", "were", "be", "been", "being",
            "what", "who", "where", "when", "why", "how", "which", "of", "in", "on",
            "at", "to", "for", "with", "from", "by", "as", "and", "or", "but", "if",
            "this", "that", "these", "those", "it", "its", "do", "does", "did",
            "find", "solve", "calculate", "compute", "give", "show", "me", "please",
        )

        val DEFAULT_EXERCISE_ONLY_PREFIXES: List<String> = listOf(
            "exercise", "exercises", "solve the following", "practice problems",
            "பயிற்சி", "பயிற்சிகள்", "மதிப்பீடு", "செயல்பாடு",
        )

        val DEFAULT_QUESTION_TYPE_VECTOR_ADJUST: Map<Intent, Float> = mapOf(
            Intent.CONCEPT to 0.0f,
            Intent.DEFINITION to 0.02f,
            Intent.LESSON_FACT to 0.02f,
        )

        val DEFAULT_QUESTION_TYPE_BM25_ADJUST: Map<Intent, Double> = mapOf(
            Intent.CONCEPT to 0.0,
            Intent.DEFINITION to 0.2,
            Intent.LESSON_FACT to 0.2,
        )

        val DEFAULT_LATEX_PATTERNS: List<String> = listOf(
            "\\$\\$",
            "\\$[^$\\n]{1,120}\\$",
            "\\\\frac\\s*\\{",
            "\\\\sqrt\\s*[\\{\\[]",
            "\\\\(?:cdot|times|div|pm|leq|geq|neq|approx|alpha|beta|gamma|theta|pi|sum|int|begin|end)\\b",
            "\\\\\\(",
            "\\\\\\)",
            "\\\\\\[",
            "\\\\\\]",
        )

        val DEFAULT_FORMAT_LEAK_PATTERNS: List<String> = listOf(
            "<think>",
            "</think>",
            "<\\|im_start\\|>",
            "<\\|im_end\\|>",
            "<\\|endoftext\\|>",
            "\\b(?:math|tamil|tam)\\d+_(?:c\\d+_s\\d+|cq_s\\d+|ca_s\\d+)(?:_p\\d+)?\\b",
        )

        val DEFAULT_WORD_PROBLEM_IMPLIED_CONSTANTS: Map<String, Set<String>> = mapOf(
            "twice" to setOf("2"),
            "double" to setOf("2"),
            "pair" to setOf("2"),
            "both" to setOf("2"),
            "thrice" to setOf("3"),
            "triple" to setOf("3"),
            "half" to setOf("1", "2", "0.5"),
            "quarter" to setOf("1", "4", "0.25"),
            "dozen" to setOf("12"),
            "score" to setOf("20"),
            "percent" to setOf("100"),
            "percentage" to setOf("100"),
            "%" to setOf("100"),
            "century" to setOf("100"),
            "week" to setOf("7"),
            "days in a week" to setOf("7"),
            "months in a year" to setOf("12"),
            "right angle" to setOf("90"),
            "straight angle" to setOf("180"),
            "triangle" to setOf("180"),
        )

        val DEFAULT_WORD_PROBLEM_SYSTEM_PROMPT: String = """
            Convert the math word problem into equations only. Do not solve or compute the answer.
            Use single-letter lowercase unknowns (e.g. x, y, p).
            Output strictly in this exact format:
            unknowns: x, y
            equations:
            <one equation per line>
            ask: <unknown name>
        """.trimIndent()

        val DEFAULT_WORD_PROBLEM_USER_TEMPLATE: String = """
            Example 1:
            Question: Twice a number plus 3 is 11. Find the number.
            unknowns: x
            equations:
            2x + 3 = 11
            ask: x

            Example 2:
            Question: The sum of two numbers is 10 and their difference is 2. Find the first number.
            unknowns: x, y
            equations:
            x + y = 10
            x - y = 2
            ask: x

            Example 3:
            Question: A shirt costs 400 rupees and is sold at a 20% profit. Find the selling price.
            unknowns: p
            equations:
            p = 400 + 400 * 20 / 100
            ask: p

            Question: {{QUESTION}}
        """.trimIndent()

        val DEFAULT_WORD_PROBLEM_GBNF_GRAMMAR: String = """
            root ::= "unknowns: " varlist "\nequations:\n" eqline ("\n" eqline)? "\nask: " var "\n"?
            varlist ::= var (", " var)?
            var ::= [a-z]
            eqline ::= expr "=" expr
            expr ::= [a-z0-9 +\-*/().]+
        """.trimIndent()

        val DEFAULT_MATH_LEADING_WRAPPERS_EN: List<String> = listOf(
            "please", "can you", "could you", "kindly", "tell me",
            "what is the value of", "what's the value of", "what is the", "what's the",
            "what is", "what's", "whats",
            "find the value of", "find the", "find x,", "find x:", "find y,", "find y:",
            "solve for x:", "solve for x,", "solve for y:", "solve for y,",
            "solve for x", "solve for y",
            "solve the equation:", "solve the equation", "solve the system:", "solve the system",
            "calculate the", "compute the", "evaluate the",
            "calculate", "compute", "evaluate", "determine", "work out", "simplify", "solve", "find",
            "the value of", "value of",
        )

        val DEFAULT_MATH_LEADING_WRAPPERS_TA: List<String> = listOf(
            "தயவுசெய்து", "கணக்கிடுக", "தீர்க்க", "தீர்வு காண்க", "மதிப்பு காண்க",
            "சுருக்குக", "விடை காண்க", "என்பதன் மதிப்பு", "மதிப்பு", "காண்க",
        )

        val DEFAULT_MATH_TRAILING_WRAPPERS_EN: List<String> = listOf(
            "please", "thanks", "thank you",
            "using euclid's algorithm", "using euclid's division algorithm",
            "using euclid algorithm", "using prime factorisation", "using prime factorization",
            "by prime factorisation", "by prime factorization",
        )

        val DEFAULT_MATH_TRAILING_WRAPPERS_TA: List<String> = listOf(
            "கணக்கிடுக", "தீர்க்க", "தீர்வு காண்க", "மதிப்பு காண்க", "சுருக்குக",
            "விடை காண்க", "காண்க", "என்ன", "எவ்வளவு", "ஆகும்",
        )

        val DEFAULT_MATH_FILLER_WORDS: Set<String> = setOf(
            "please", "can", "you", "could", "kindly", "tell", "me", "what", "is", "whats",
            "the", "value", "of", "find", "calculate", "compute", "evaluate", "solve",
            "simplify", "determine", "work", "out", "for", "equation", "expression",
            "answer", "equals", "equal", "to", "a", "an", "in", "this", "given",
            "கணக்கிடுக", "தீர்க்க", "தீர்வு", "மதிப்பு", "காண்க", "சுருக்குக", "விடை",
            "என்ன", "எவ்வளவு", "ஆகும்", "என்பதன்", "தயவுசெய்து",
        )

        // MUST be declared after all DEFAULT_* constants to avoid companion <clinit> nulls.
        val DEFAULT = PipelineConfig()
    }
}
