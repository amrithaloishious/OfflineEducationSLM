package com.education.offlineslm.pipeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QueryAnalyzerTest {

    private val analyzer = QueryAnalyzer(PipelineConfig.DEFAULT)

    // ---- Script span detection ----

    @Test
    fun `script spans detect tamil only text`() {
        val analysis = analyzer.analyze("அன்னை மொழி")
        assertTrue(analysis.hasTamil)
        assertFalse(analysis.hasEnglish)
        assertFalse(analysis.hasDigits)
        assertFalse(analysis.hasMathSymbols)
        assertTrue(analysis.scriptSpans.any { it.type == ScriptType.TAMIL && it.text == "அன்னை" })
    }

    @Test
    fun `script spans detect english only text`() {
        val analysis = analyzer.analyze("Prime numbers")
        assertFalse(analysis.hasTamil)
        assertTrue(analysis.hasEnglish)
        assertFalse(analysis.hasDigits)
        assertFalse(analysis.hasMathSymbols)
    }

    @Test
    fun `script spans detect mixed tamil english and math`() {
        val analysis = analyzer.analyze("Class 10 தமிழ்: 2x + 3 = 7")
        assertTrue(analysis.hasTamil)
        assertTrue(analysis.hasEnglish)
        assertTrue(analysis.hasDigits)
        assertTrue(analysis.hasMathSymbols)
        assertTrue(analysis.scriptSpans.any { it.type == ScriptType.TAMIL })
        assertTrue(analysis.scriptSpans.any { it.type == ScriptType.ENGLISH })
        assertTrue(analysis.scriptSpans.any { it.type == ScriptType.DIGIT && it.text == "10" })
        assertTrue(analysis.scriptSpans.any { it.type == ScriptType.MATH_SYMBOL && it.text == "+" })
    }

    @Test
    fun `tamil digits count as DIGIT and not TAMIL script`() {
        val analysis = analyzer.analyze("௧௨ + ௩")
        assertFalse(analysis.hasTamil, "Tamil digits must not set hasTamil=true")
        assertTrue(analysis.hasDigits)
        assertTrue(analysis.hasMathSymbols)
        assertTrue(analysis.scriptSpans.any { it.type == ScriptType.DIGIT && it.text == "௧௨" })
        assertTrue(analysis.scriptSpans.any { it.type == ScriptType.DIGIT && it.text == "௩" })
    }

    // ---- Intent classification (6+ cases per intent, Tamil and English) ----

    @Test
    fun `classifies CALCULATION intent`() {
        val cases = listOf(
            "What is 15% of 240?",
            "Calculate 12 * (7 + 5)",
            "What is 2 to the power 10?",
            "Find the HCF of 12 and 18",
            "Area of circle with radius 7",
            "௧௨ + ௩",
            "150 கூட்டல் 25",
        )
        for (q in cases) {
            assertEquals(Intent.CALCULATION, analyzer.analyze(q).intent, "question: $q")
        }
    }

    @Test
    fun `classifies EQUATION intent`() {
        val cases = listOf(
            "Solve 2x + 3 = 7",
            "solve for x: 3x + 8 = 22",
            "x + 2y = 12, 4x + 3y = 8",
            "Factorise x^2 - 5x + 6",
            "Find the zeroes of 2x² - 7x + 3",
            "சமன்பாடு 2x + 5 = 15 தீர்க்க",
            "பல்லுறுப்புக்கோவை x² - 9 பூச்சியங்கள் காண்க",
        )
        for (q in cases) {
            assertEquals(Intent.EQUATION, analyzer.analyze(q).intent, "question: $q")
        }
    }

    @Test
    fun `classifies WORD_PROBLEM intent`() {
        val cases = listOf(
            "3 pens cost 15 rupees. How much do 7 pens cost?",
            "A virus doubles every hour. Starting from 1, how many are there after 5 hours?",
            "A train travels 120 km in 2 hours. Find its speed.",
            "Raju bought 5 books for 250 rupees. What is the price of each book?",
            "A father is 30 years older than his son. After 5 years his age is twice his son's age. Find their ages.",
            "ஒரு பேனாவின் விலை 15 ரூபாய் என்றால் 7 பேனாக்களின் விலை எவ்வளவு?",
            "ஒரு வகுப்பில் 40 மாணவர்கள் உள்ளனர். 15 பேர் சென்றால் மீதம் எத்தனை பேர்?",
        )
        for (q in cases) {
            assertEquals(Intent.WORD_PROBLEM, analyzer.analyze(q).intent, "question: $q")
        }
    }

    @Test
    fun `classifies DEFINITION intent only for Tamil-script terms`() {
        val tamilDefinitionCases = listOf(
            "What is the meaning of கழனி?",
            "Define பரிதி",
            "Give the synonym of வேம்பு",
            "‘கழனி’, ‘பரிதி’ ஆகிய சொற்களின் பொருள் என்ன?",
            "மயலுறுத்து பொருள் யாது?",
            "வேம்பு என்ற சொல்லின் பொருள் தருக",
            "நனந்தலை உலகம் — இணைச்சொற்கள் கூறுக",
        )
        for (q in tamilDefinitionCases) {
            assertEquals(Intent.DEFINITION, analyzer.analyze(q).intent, "question: $q")
        }

        // English "Define..." / "What does ... state?" must become CONCEPT (not TAMIL_LOOKUP).
        val englishConceptCases = listOf(
            "Define the Least Common Multiple (LCM) of two numbers.",
            "Define prime number",
            "What does the Fundamental Theorem of Arithmetic state?",
            "What is the meaning of photosynthesis?",
            "Give the synonym of happy",
        )
        for (q in englishConceptCases) {
            assertEquals(Intent.CONCEPT, analyzer.analyze(q).intent, "english should be CONCEPT: $q")
        }
    }

    @Test
    fun `en-dash in page range is not classified as math symbol`() {
        val ta = analyzer.analyze("‘காசிக்காண்டம்’ நூலை இயற்றியவர் யார்? (பக்கம் 51–52)")
        assertFalse(ta.hasMathSymbols, "page-range en-dash after பக்கம் must not be MATH_SYMBOL")

        val en = analyzer.analyze("Explain chapter 2 (page 10–12)")
        assertFalse(en.hasMathSymbols, "page-range en-dash after page must not be MATH_SYMBOL")

        val p = analyzer.analyze("Summarize lesson 1 (p. 3–6)")
        assertFalse(p.hasMathSymbols, "page-range en-dash after p. must not be MATH_SYMBOL")

        // Real subtraction with en-dash outside page range still counts as MATH_SYMBOL.
        val realMath = analyzer.analyze("12 – 5")
        assertTrue(realMath.hasMathSymbols, "numeric subtraction en-dash must stay MATH_SYMBOL")
    }

    @Test
    fun `classifies LESSON_FACT intent`() {
        val cases = listOf(
            "Who is the author of 'Annai Mozhiye'?",
            "Which lesson discusses Tamil word wealth?",
            "What page does Chapter 2 start on?",
            "பாவலரேறு பெருஞ்சித்திரனாரின் இயற்பெயர் என்ன?",
            "‘காற்றே வா’ என்ற கவிதையை இயற்றியவர் யார்?",
            "‘தமிழ்ச்சொல் வளம்’ பாடத்தின் ஆசிரியர் யார்?",
            "புயலிலே ஒரு தோணி நூலாசிரியர் யார்?",
        )
        for (q in cases) {
            assertEquals(Intent.LESSON_FACT, analyzer.analyze(q).intent, "question: $q")
        }
    }

    @Test
    fun `classifies CONCEPT intent`() {
        val cases = listOf(
            "What is a square root?",
            "Explain Euclid's division lemma",
            "Prove that √5 is irrational",
            "Explain why 5 × 7 × 11 + 11 is a composite number",
            "What is the difference between a factor and a multiple?",
            "முல்லைப்பாட்டில் உள்ள கார்காலச் செய்தியை விளக்குக",
            "பூமியில் உயிரினங்கள் வாழ்வதற்குக் காற்று ஏன் அவசியம்?",
        )
        for (q in cases) {
            assertEquals(Intent.CONCEPT, analyzer.analyze(q).intent, "question: $q")
        }
    }

    @Test
    fun `subject hints detect math and tamil cues`() {
        val mathAnalysis = analyzer.analyze("Find the HCF of 12 and 18")
        assertTrue("math" in mathAnalysis.subjectHints)

        val tamilAnalysis = analyzer.analyze("தமிழ்ச்சொல் வளம் பாடத்தின் ஆசிரியர் யார்?")
        assertTrue("tamil" in tamilAnalysis.subjectHints)
    }

    @Test
    fun `phase 2b boundary routing separates domain calculations from concepts`() {
        val mathCases = listOf(
            "What is the HCF of 12 and 18?",
            "Find the 10th term of the AP 2, 5, 8",
            "பகாக் காரணிப்படுத்துக 84",
            "12 மற்றும் 18 இன் மீப்பெரு பொதுக் காரணி",
            "simple interest on 1000 at 5% for 2 years",
            "area of a circle of radius 7",
            "5 km to m",
        )
        for (q in mathCases) {
            assertEquals(Intent.CALCULATION, analyzer.analyze(q).intent, "expected CALCULATION for: $q")
        }

        val conceptCases = listOf(
            "What is HCF?",
            "What is LCM?",
            "Why is √2 irrational?",
            "Prove that √5 is irrational",
            "Explain why 5 × 7 × 11 + 11 is a composite number",
        )
        for (q in conceptCases) {
            assertEquals(Intent.CONCEPT, analyzer.analyze(q).intent, "expected CONCEPT for: $q")
        }
    }
}
