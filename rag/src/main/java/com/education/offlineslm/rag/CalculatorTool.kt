package com.education.offlineslm.rag

import calc.CalcResult
import calc.Calculator
import calc.ParserCalculator
import com.education.offlineslm.contracts.Tool
import com.education.offlineslm.contracts.ToolResult
import route.Route
import route.Router

/**
 * [Tool] adapter over [Router] and [Calculator] ([ParserCalculator] by default).
 *
 * Allows any orchestrator coding against `:contracts` ([Tool]) to route and
 * evaluate arithmetic, percentages, roots, powers, and unit conversions while
 * keeping the underlying [Calculator] implementation swappable (e.g. EvalEx).
 */
class CalculatorTool(
    private val router: Router = Router(),
    private val calculator: Calculator = ParserCalculator()
) : Tool {

    override val name: String = "calculator"

    override suspend fun execute(input: String): ToolResult {
        val route = router.route(input)
        if (route !is Route.UseCalculator) {
            return ToolResult(
                success = false,
                output = "Not a calculable expression"
            )
        }

        return when (val calc = calculator.evaluate(route.expression)) {
            is CalcResult.Success -> ToolResult(
                success = true,
                output = "${calc.expression} = ${calc.result}",
                trace = calc.trace
            )
            is CalcResult.Failure -> ToolResult(
                success = false,
                output = calc.message
            )
        }
    }

    override suspend fun execute(
        operation: String,
        parameters: Map<String, String>
    ): ToolResult {
        if (calculator !is ParserCalculator) {
            return execute(operation)
        }
        val op = operation.trim().lowercase()
        val calc = when (op) {
            "number_theory" -> {
                val subOp = parameters["operation"] ?: ""
                calculator.numberTheory(subOp, parameters)
            }
            "polynomial_engine" -> {
                val subOp = parameters["operation"] ?: ""
                calculator.polynomialEngine(subOp, parameters)
            }
            "sequence_engine" -> {
                val subOp = parameters["operation"] ?: ""
                calculator.sequenceEngine(subOp, parameters)
            }
            "finance_and_geometry" -> {
                val subOp = parameters["operation"] ?: ""
                calculator.financeAndGeometry(subOp, parameters)
            }
            else -> calculator.executeOperation(op, parameters)
        }
        return when (calc) {
            is CalcResult.Success -> ToolResult(
                success = true,
                output = "${calc.expression} = ${calc.result}",
                trace = calc.trace
            )
            is CalcResult.Failure -> ToolResult(
                success = false,
                output = calc.message
            )
        }
    }
}
