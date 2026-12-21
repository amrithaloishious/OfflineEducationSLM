import route.Route
import route.Router
import route.RoutingPolicy
import kotlin.test.Test
import kotlin.test.assertEquals

class RouterTest {
    private val router = Router()

    private fun calc(q: String, expected: String) =
        assertEquals(Route.UseCalculator(expected), router.route(q), "question: $q")

    private fun directSlm(q: String) =
        assertEquals(Route.DirectSlm, router.route(q), "question: $q")

    private fun retrieval(q: String) =
        assertEquals(Route.Retrieval, router.route(q), "question: $q")

    @Test fun `expressions go to the calculator`() {
        calc("What is 15% of 240?", "15% of 240")
        calc("Calculate 12 * (7 + 5)", "12 * (7 + 5)")
        calc("what's 2 to the power 10?", "2 ^ 10")
        calc("What is 3 x 4?", "3 * 4")
        calc("5+3=?", "5+3")
        calc("What is 3.5 × 4?", "3.5 * 4")
        calc("12 - 5", "12 - 5")
        calc("10 - -5", "10 - -5")
        calc("௧௨ + ௩", "12 + 3")
    }

    @Test fun `worded maths goes to the calculator`() {
        calc("What is the square root of 144?", "sqrt 144")
        calc("5 plus 3", "5 + 3")
        calc("Compute 100 divided by 4", "100 / 4")
        calc("What is 9 squared?", "9^2")
        calc("15 percent of 240", "15 % of 240")
        calc("Please calculate 6 times 7", "6 * 7")
    }

    @Test fun `concept questions go to retrieval`() {
        retrieval("What is a square root?")
        retrieval("What is the square root")
        retrieval("Explain Euclid's division lemma")
        retrieval("Explain prime numbers")
        retrieval("What is photosynthesis?")
    }

    @Test fun `domain math operations route to calculator`() {
        assertEquals(Route.UseCalculator("what is the hcf of 12 and 18?", strictMath = true), router.route("What is the HCF of 12 and 18?"))
        assertEquals(Route.UseCalculator("what is 7 times table?", strictMath = true), router.route("What is 7 times table?"))
        assertEquals(Route.UseCalculator("lcm of 6 and 8", strictMath = true), router.route("LCM of 6 and 8"))
        assertEquals(Route.UseCalculator("prime factors of 60", strictMath = true), router.route("Prime factors of 60"))
        assertEquals(Route.UseCalculator("is 17 prime?", strictMath = true), router.route("Is 17 prime?"))
        assertEquals(Route.UseCalculator("area of circle with radius 7", strictMath = true), router.route("Area of circle with radius 7"))
        assertEquals(Route.UseCalculator("simple interest on 1000 at 5% for 2 years", strictMath = true), router.route("Simple interest on 1000 at 5% for 2 years"))
        assertEquals(Route.UseCalculator("10th term of ap 2, 5, 8", strictMath = true), router.route("10th term of AP 2, 5, 8"))
    }

    @Test fun `word problems go to retrieval and algebra goes to calculator`() {
        retrieval("3 pens cost 15 rupees. How much do 7 pens cost?")
        assertEquals(Route.UseCalculator("2x + 3 = 7", strictMath = true), router.route("Solve 2x + 3 = 7"))
        assertEquals(Route.UseCalculator("3x + 8 = 22", strictMath = true), router.route("solve for x: 3x + 8 = 22"))
        assertEquals(Route.UseCalculator("x+2y=12, 4x+3y=8", strictMath = true), router.route("x+2y=12, 4x+3y=8"))
        assertEquals(Route.UseCalculator("factorise x^2 - 5x + 6", strictMath = true), router.route("factorise x^2 - 5x + 6"))
        retrieval("A virus doubles every hour. Starting from 1, how many are there after 5 hours?")
    }

    @Test fun `greetings route to Greeting`() {
        assertEquals(Route.Greeting, router.route("hi"))
        assertEquals(Route.Greeting, router.route("Hello!"))
        assertEquals(Route.Greeting, router.route("வணக்கம்"))
    }

    @Test fun `no operator or no digit goes to retrieval`() {
        retrieval("What is 5?")
        retrieval("")
        retrieval("   ")
        retrieval("(7)")
    }

    @Test fun `tamil text goes to retrieval`() {
        retrieval("12 மற்றும் 18 இன் மீப்பெரு பொது காரணி என்ன?")
    }

    @Test fun `unit conversions go to calculator and non-units stay in retrieval`() {
        calc("Convert 5 km to m", "5 km to m")
        calc("What is 250 cm in m?", "250 cm in m")
        calc("100°C to °F", "100°c to °f")
        calc("3 hours to minutes", "3 hours to minutes")
        retrieval("What is 5 in binary?")
        retrieval("Convert this sentence to Tamil")
    }

    @Test fun `arithmetic wrapper phrases and numeric binary phrases route to calculator`() {
        calc(
            "What is the multiple of (100*30*20*33*40*70*105)+3500",
            "(100*30*20*33*40*70*105)+3500",
        )
        calc(
            "What is the multiple of (100 x 30 x 20 x 33 x 40 x 70 x 105) + 3500?",
            "(100 * 30 * 20 * 33 * 40 * 70 * 105) + 3500",
        )
        calc(
            "Waht is is the multiple of '(100*30*20*33*40*70*105)+3500'",
            "(100*30*20*33*40*70*105)+3500",
        )
        calc("What is the product of 12 and 15?", "12 * 15")
        calc("What is the sum of 25 and 75?", "25 + 75")
        calc("What is the difference between 50 and 18?", "50 - 18")
    }

    @Test fun `simple mathematical operational questions route to DirectSlm`() {
        directSlm("What is a multiple of 5?")
        directSlm("What is the multiple of 5?")
        directSlm("What are multiples of 6?")
        directSlm("What are the first 5 multiples of 6?")
        directSlm("List multiples of 8")
        directSlm("What are common multiples of 4 and 6?")
        directSlm("What are the factors of 12?")
        directSlm("What is a factor of 15?")
        directSlm("Is 14 even or odd?")
        directSlm("What are the even numbers between 1 and 10?")
        directSlm("What is the successor of 99?")
        directSlm("What is half of 50?")
        directSlm("Round 47 to the nearest ten")
        directSlm("What is the place value of 5 in 352?")
        directSlm("Write 345 in expanded form")
        directSlm("Which is greater, 3/4 or 2/3?")
    }

    @Test fun `conceptual mathematical questions route to retrieval`() {
        retrieval("What is a multiple?")
        retrieval("What are multiples?")
        retrieval("Define multiples and factors")
        retrieval("Explain what a multiple of 5 is")
        retrieval("What is the difference between a factor and a multiple?")
        retrieval("What is a prime number?")
        retrieval("What is the formula for the area of a circle?")
        retrieval("Prove that √5 is irrational")
        retrieval("Explain why 5 × 7 × 11 + 11 is a composite number")
        retrieval("What is a reciprocal of a non-zero number x?")
    }

    @Test fun `routing policy can disable DirectSlm fallback to retrieval`() {
        val retrievalOnlyForSimpleOps = Router(RoutingPolicy(enableDirectSlmForSimpleOps = false))
        assertEquals(Route.Retrieval, retrievalOnlyForSimpleOps.route("What is a multiple of 5?"))
        assertEquals(Route.Retrieval, retrievalOnlyForSimpleOps.route("What are multiples of 6?"))
    }
}
