package com.offlineeducationslm

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.education.offlineslm.pipeline.AnswerCard
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.PackInfo
import com.education.offlineslm.pipeline.PipelineDebugTrace
import com.education.offlineslm.pipeline.PipelineOutcome
import com.education.offlineslm.pipeline.PipelineResult

data class PipelineChatEntry(
    val text: String,
    val isUser: Boolean,
    val result: PipelineResult? = null,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    appServices: AppServices,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val tryAnywayClickedText = stringResource(R.string.debug_try_anyway_clicked)
    val installedPacks = remember(appServices) { appServices.getInstalledPackInfos() }
    val hasInvalidPack = remember(appServices) { appServices.hasInvalidPack }
    val packDiagnostics = remember(appServices) { appServices.packDiagnostics }
    val pipeline = remember(appServices) { appServices.createPipeline() }

    var selectedPack by remember(installedPacks) {
        mutableStateOf(installedPacks.firstOrNull())
    }
    var question by remember { mutableStateOf("") }
    var showDebugPanel by remember { mutableStateOf(false) }
    var latestTrace by remember { mutableStateOf<PipelineDebugTrace?>(null) }
    val messages = remember { mutableStateListOf<PipelineChatEntry>() }

    fun submitQuery(rawQuery: String) {
        val active = selectedPack ?: return
        val asked = rawQuery
        if (asked.isBlank()) return
        messages.add(PipelineChatEntry(text = asked.trim(), isUser = true))
        val result = pipeline.run(
            question = asked,
            activePack = active,
            installedPacks = installedPacks,
        )
        latestTrace = result.debugTrace
        messages.add(
            PipelineChatEntry(
                text = resolveStudentBody(context, result),
                isUser = false,
                result = result,
            )
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.app_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = stringResource(
                        R.string.status_ready,
                        selectedPack?.subject ?: stringResource(R.string.no_packs_available),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = { showDebugPanel = !showDebugPanel }) {
                Text(
                    text = stringResource(
                        if (showDebugPanel) R.string.action_hide_debug else R.string.action_show_debug
                    )
                )
            }
        }

        if (hasInvalidPack) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.invalid_pack_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Student-facing resource chips show readable subjects only (never internal pack IDs).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            installedPacks.forEach { pack ->
                FilterChip(
                    selected = pack.id == selectedPack?.id,
                    onClick = { selectedPack = pack },
                    label = { Text(pack.subject) },
                )
            }
        }

        AnimatedVisibility(visible = showDebugPanel) {
            DebugTracePanel(
                trace = latestTrace,
                packDiagnostics = packDiagnostics,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(messages) { entry ->
                if (entry.isUser) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = entry.text,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                } else {
                    val result = entry.result
                    val card = result?.answerCard
                    AnswerCardView(
                        body = entry.text,
                        card = card,
                        onInspectDebug = {
                            if (result != null) {
                                latestTrace = result.debugTrace
                                showDebugPanel = true
                            }
                        },
                        onTryAnyway = {
                            messages.add(
                                PipelineChatEntry(
                                    text = tryAnywayClickedText,
                                    isUser = false,
                                )
                            )
                        },
                        onSwitchSuggestedPack = { suggestedSubject ->
                            installedPacks.firstOrNull {
                                it.subject.equals(suggestedSubject, ignoreCase = true)
                            }?.let { selectedPack = it }
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text(stringResource(R.string.input_placeholder)) },
                maxLines = 4,
            )

            Spacer(modifier = Modifier.width(8.dp))

            Button(
                enabled = question.isNotBlank(),
                onClick = {
                    val asked = question
                    question = ""
                    submitQuery(asked)
                },
            ) {
                Text(stringResource(R.string.action_send))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnswerCardView(
    body: String,
    card: AnswerCard?,
    onInspectDebug: () -> Unit,
    onTryAnyway: () -> Unit,
    onSwitchSuggestedPack: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(0.95f),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
            ),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (card?.isApproximate == true) {
                    AssistChip(
                        onClick = {},
                        label = {
                            Text(
                                text = stringResource(R.string.badge_approximate),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                SelectionContainer {
                    Text(
                        text = body,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                if (card != null && card.steps.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.steps_heading),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    card.steps.forEachIndexed { idx, step ->
                        Text(
                            text = "${idx + 1}. $step",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                if (card != null && card.citations.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            if (card.fallbackReason == FallbackReason.UNSUPPORTED_MATH) {
                                R.string.similar_examples_heading
                            } else {
                                R.string.citations_heading
                            }
                        ),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        card.citations.forEach { citation ->
                            AssistChip(
                                onClick = {},
                                label = { Text(citation.text) },
                            )
                        }
                    }
                }

                val suggestedSubject = card?.suggestedSubject
                val hasActions = card != null &&
                    (card.tryAnywayAvailable || suggestedSubject != null)
                if (hasActions) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (suggestedSubject != null &&
                            card.fallbackReason == FallbackReason.WRONG_RESOURCE
                        ) {
                            OutlinedButton(
                                onClick = { onSwitchSuggestedPack(suggestedSubject) }
                            ) {
                                Text(suggestedSubject)
                            }
                        }
                        if (card.tryAnywayAvailable) {
                            Button(onClick = onTryAnyway) {
                                Text(stringResource(R.string.action_try_anyway))
                            }
                        }
                    }
                }

                if (card != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(
                        onClick = onInspectDebug,
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text(
                            text = stringResource(R.string.action_show_debug),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DebugTracePanel(
    trace: PipelineDebugTrace?,
    packDiagnostics: List<String>,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 2.dp,
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = stringResource(R.string.debug_panel_title),
                style = MaterialTheme.typography.titleSmall,
            )
            if (packDiagnostics.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.debug_pack_status),
                    style = MaterialTheme.typography.labelSmall,
                )
                packDiagnostics.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                HorizontalDivider()
            }
            Spacer(modifier = Modifier.height(4.dp))
            if (trace == null) {
                Text(
                    text = stringResource(R.string.debug_empty),
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text(
                    text = stringResource(R.string.debug_intent, trace.intent?.name ?: "none"),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(R.string.debug_route, trace.route?.name ?: "none"),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(
                        R.string.debug_fallback,
                        trace.fallbackReason?.name ?: "none",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(R.string.debug_resource_check, trace.resourceCheckResult),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(
                        R.string.debug_subjects,
                        trace.subjectHints.ifEmpty { setOf("none") }.joinToString(", "),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                val t = trace.timings
                Text(
                    text = stringResource(
                        R.string.debug_timings,
                        t.preprocessMs,
                        t.greetingCheckMs,
                        t.inputGuardMs,
                        t.queryAnalysisMs,
                        t.resourceCheckMs,
                        t.routeMs,
                        t.totalMs,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (trace.routeChain.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.debug_route_chain, trace.routeChain.joinToString(" -> ")),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (trace.lookupLane != null || trace.lookupMs != null) {
                    Text(
                        text = stringResource(
                            R.string.debug_lookup,
                            trace.lookupLane ?: "none",
                            trace.lookupMs?.let { "%.2f".format(it) } ?: "0.00",
                            trace.lookupBudgetExceeded?.toString() ?: "n/a",
                            trace.matchedEntryKeys.ifEmpty { listOf("none") }.joinToString(", "),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (trace.mathTaskType != null || trace.mathVerificationMethod != null) {
                    Text(
                        text = stringResource(
                            R.string.debug_math_task,
                            trace.mathTaskType ?: "none",
                            trace.mathStepCount?.toString() ?: "0",
                            trace.mathEngineMs?.let { "%.2f".format(it) } ?: "0.00",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = stringResource(
                            R.string.debug_math_verify,
                            trace.mathVerificationMethod ?: "none",
                            trace.mathVerificationPassed?.toString() ?: "n/a",
                            trace.mathIsApproximate?.toString() ?: "n/a",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(6.dp))
                SelectionContainer {
                    Text(
                        text = trace.toJson(pretty = true),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    )
                }
            }
        }
    }
}

/**
 * Maps pipeline outcomes and internal [FallbackReason] codes to friendly
 * student-facing Android string resources. Internal codes never leak here.
 */
private fun resolveStudentBody(context: Context, result: PipelineResult): String {
    val card = result.answerCard
    return when (result.outcome) {
        PipelineOutcome.EMPTY_INPUT -> context.getString(R.string.reply_empty_input)
        PipelineOutcome.GREETING -> context.getString(R.string.reply_greeting)
        PipelineOutcome.SHORT_INPUT -> context.getString(R.string.reply_short_input)
        PipelineOutcome.MULTI_QUESTION -> context.getString(R.string.reply_multi_question)
        PipelineOutcome.REFUSED_PROMPT_INJECTION -> context.getString(R.string.refusal_prompt_injection)
        PipelineOutcome.REFUSED_UNSAFE -> context.getString(R.string.refusal_unsafe)
        PipelineOutcome.REFUSED_OFF_TOPIC -> context.getString(R.string.refusal_off_topic)
        PipelineOutcome.WRONG_RESOURCE -> {
            val subject = card.suggestedSubject
            if (!subject.isNullOrBlank()) {
                context.getString(R.string.fallback_wrong_resource, subject)
            } else {
                context.getString(R.string.fallback_wrong_resource_generic)
            }
        }
        PipelineOutcome.ROUTED -> when (card.fallbackReason) {
            FallbackReason.WRONG_RESOURCE -> {
                val subject = card.suggestedSubject
                if (!subject.isNullOrBlank()) {
                    context.getString(R.string.fallback_wrong_resource, subject)
                } else {
                    context.getString(R.string.fallback_wrong_resource_generic)
                }
            }
            FallbackReason.NOT_COVERED -> context.getString(R.string.fallback_not_covered)
            FallbackReason.UNSUPPORTED_MATH -> context.getString(R.string.fallback_unsupported_math)
            FallbackReason.UNCERTAIN -> context.getString(R.string.fallback_uncertain)
            FallbackReason.ANSWER_REJECTED -> context.getString(R.string.fallback_answer_rejected)
            FallbackReason.ERROR -> context.getString(R.string.fallback_error)
            null -> card.body
        }
    }
}
