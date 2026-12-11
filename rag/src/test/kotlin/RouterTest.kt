import route.Route
import route.Router
import kotlin.test.Test
import kotlin.test.assertEquals

class RouterTest {
    private val router = Router()

    private fun calc(q: String, expected: String) =
        assertEquals(Route.UseCalculator(expected), router.route(q), "question: $q")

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
        retrieval("What is the HCF of 12 and 18?")
        retrieval("Explain prime numbers")
        retrieval("What is photosynthesis?")
        retrieval("What is 7 times table?")
    }

    @Test fun `word problems and algebra go to retrieval`() {
        retrieval("3 pens cost 15 rupees. How much do 7 pens cost?")
        retrieval("Solve 2x + 3 = 7")
        retrieval("A virus doubles every hour. Starting from 1, how many are there after 5 hours?")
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
}
