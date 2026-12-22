package route

import com.education.offlineslm.pipeline.Intent
import com.education.offlineslm.pipeline.Route as PipelineRoute

/**
 * v3 Architecture Stage 5: deterministic Intent -> Route mapping.
 */
class Router {
    fun routeIntent(intent: Intent): PipelineRoute = when (intent) {
        Intent.CALCULATION, Intent.EQUATION -> PipelineRoute.MATH_ENGINE
        Intent.WORD_PROBLEM -> PipelineRoute.WORD_PROBLEM
        Intent.DEFINITION, Intent.LESSON_FACT -> PipelineRoute.TAMIL_LOOKUP
        Intent.CONCEPT -> PipelineRoute.CONCEPT_RETRIEVAL
    }
}
