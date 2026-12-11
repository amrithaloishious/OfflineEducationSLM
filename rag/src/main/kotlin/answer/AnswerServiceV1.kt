package answer

import calc.CalcErrorKind
import calc.CalcResult
import calc.Calculator
import calc.ParserCalculator
import contracts.AnswerEvent
import contracts.AnswerService
import contracts.Generator
import contracts.Retriever
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import preprocess.Preprocessor
import route.Route
import route.Router

/**
 * Day 2 version: pre-process, route, calculator. The retrieval path is still AnswerServiceV0.
 * Input guard, Lite-mode error handling and the output guard come later.
 */
class AnswerServiceV1(
    retriever: Retriever,
    generator: Generator,
    private val preprocessor: Preprocessor = Preprocessor(),
    private val router: Router = Router(),
    private val calculator: Calculator = ParserCalculator(),
    k: Int = 4,
    contextTokenBudget: Int = 600,
) : AnswerService {

    private val retrievalService = AnswerServiceV0(retriever, generator, k, contextTokenBudget)

    override fun answer(question: String, packId: String): Flow<AnswerEvent> = flow {
        val pre = preprocessor.process(question)
        if (pre.text.isBlank()) {
            emit(AnswerEvent.Refused("empty_question"))
            return@flow
        }

        val route = router.route(pre.text)
        if (route is Route.UseCalculator) {
            when (val r = calculator.evaluate(route.expression)) {
                is CalcResult.Success -> {
                    emit(AnswerEvent.CalculatorResult(r.expression, r.result))
                    return@flow
                }
                is CalcResult.Failure -> if (r.kind == CalcErrorKind.MATH) {
                    emit(AnswerEvent.CalculatorResult(route.expression, r.message))
                    return@flow
                }
                // SYNTAX failure: it was not really maths, so fall through to retrieval
            }
        }
        emitAll(retrievalService.answer(pre.text, packId))
    }
}
