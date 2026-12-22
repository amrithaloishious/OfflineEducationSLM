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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import com.education.offlineslm.pipeline.AnswerCard
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.PipelineDebugTrace
import com.education.offlineslm.pipeline.PipelineOutcome
import com.education.offlineslm.pipeline.PipelineResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PipelineChatEntry(
    val text: String,
    val isUser: Boolean,
    val result: PipelineResult? = null,
    val sourceQuestion: String? = null,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    appServices: AppServices,
    selectedPackId: String? = null,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cancelledText = stringResource(R.string.status_cancelled)
    val installedPacks = remember(appServices) { appServices.getInstalledPackInfos() }
    val hasInvalidPack = remember(appServices) { appServices.hasInvalidPack }
    val packDiagnostics = remember(appServices) { appServices.packDiagnostics }
    val pipeline = remember(appServices) { appServices.createPipeline() }

    LaunchedEffect(appServices) {
        appServices.warmUpEmbedder()
    }

    var selectedPack by remember(installedPacks, selectedPackId) {
        val matched = if (!selectedPackId.isNullOrBlank()) {
            installedPacks.firstOrNull {
                it.id == selectedPackId || it.id.startsWith(selectedPackId)
            }
        } else {
            null
        }
        mutableStateOf(matched ?: installedPacks.firstOrNull())
    }
    var question by remember { mutableStateOf("") }
    var showDebugPanel by remember { mutableStateOf(false) }
    var latestTrace by remember { mutableStateOf<PipelineDebugTrace?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var isLoadingModel by remember { mutableStateOf(false) }
    val isGenerating = activeJob != null
    val messages = remember { mutableStateListOf<PipelineChatEntry>() }

    fun submitQuery(
        rawQuery: String,
        forceGenerateOnUncertain: Boolean = false,
    ) {
        val active = selectedPack ?: return
        val asked = rawQuery.trim()
        if (asked.isEmpty() || activeJob != null) return
        if (!forceGenerateOnUncertain) {
            messages.add(PipelineChatEntry(text = asked, isUser = true))
        }
        lateinit var launched: Job
        launched = scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    pipeline.runSuspend(
                        question = asked,
                        activePack = active,
                        installedPacks = installedPacks,
                        forceGenerateOnUncertain = forceGenerateOnUncertain,
                        onLoadingChanged = { loading ->
                            scope.launch(Dispatchers.Main.immediate) {
                                isLoadingModel = loading
                            }
                        },
                    )
                }
                latestTrace = result.debugTrace
                messages.add(
                    PipelineChatEntry(
                        text = resolveStudentBody(context, result),
                        isUser = false,
                        result = result,
                        sourceQuestion = asked,
                    )
                )
            } catch (_: CancellationException) {
                messages.add(PipelineChatEntry(text = cancelledText, isUser = false))
            } finally {
                isLoadingModel = false
                if (activeJob === launched) {
                    activeJob = null
                }
            }
        }
        activeJob = launched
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
                if (onBack != null) {
                    TextButton(onClick = onBack) {
                        Text("← Back to Subjects")
                    }
                }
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
                appServices = appServices,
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
                        actionsEnabled = !isGenerating,
                        onInspectDebug = {
                            if (result != null) {
                                latestTrace = result.debugTrace
                                showDebugPanel = true
                            }
                        },
                        onTryAnyway = {
                            val retryQuestion = entry.sourceQuestion
                            if (!retryQuestion.isNullOrBlank()) {
                                submitQuery(retryQuestion, forceGenerateOnUncertain = true)
                            }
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

        if (isGenerating) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Text(
                        text = stringResource(
                            if (isLoadingModel) R.string.status_loading_model
                            else R.string.status_preparing_answer
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedButton(
                    onClick = { activeJob?.cancel() },
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                modifier = Modifier.weight(1f),
                enabled = !isGenerating,
                placeholder = { Text(stringResource(R.string.input_placeholder)) },
                maxLines = 4,
            )

            Spacer(modifier = Modifier.width(8.dp))

            Button(
                enabled = !isGenerating && question.isNotBlank(),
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
    actionsEnabled: Boolean,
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
                var showFullBody by remember(card) { mutableStateOf(false) }
                val displayBody = if (showFullBody && !card?.fullBody.isNullOrBlank()) {
                    card!!.fullBody!!
                } else {
                    body
                }
                if (displayBody.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            text = displayBody,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (card != null && card.canShowMore && !card.fullBody.isNullOrBlank() && card.fullBody != body) {
                    TextButton(onClick = { showFullBody = !showFullBody }) {
                        Text(stringResource(if (showFullBody) R.string.action_show_less else R.string.action_show_more))
                    }
                }

                if (card != null && card.passages.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.from_the_book_heading),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    card.passages.forEachIndexed { idx, passage ->
                        var expanded by remember(passage) { mutableStateOf(false) }
                        val textToShow = if (expanded) passage.fullText else passage.snippet
                        val annotated = buildAnnotatedString {
                            val best = passage.bestSentence
                            val hitIdx = if (best.isNotBlank()) textToShow.indexOf(best) else -1
                            if (hitIdx >= 0) {
                                append(textToShow.substring(0, hitIdx))
                                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                    append(best)
                                }
                                append(textToShow.substring(hitIdx + best.length))
                            } else {
                                append(textToShow)
                            }
                        }
                        SelectionContainer {
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        passage.citation?.let { cit ->
                            Text(
                                text = cit.text,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (passage.fullText.length > passage.snippet.length) {
                            TextButton(onClick = { expanded = !expanded }) {
                                Text(stringResource(if (expanded) R.string.action_show_less else R.string.action_show_more))
                            }
                        }
                        if (idx < card.passages.lastIndex) {
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                    }
                } else if (card != null && card.steps.isNotEmpty()) {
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
                            Button(
                                enabled = actionsEnabled,
                                onClick = onTryAnyway,
                            ) {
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
    appServices: AppServices,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isDebug = remember { GoldenSetDeviceRunner.isDebugBuild(context) }
    var includeSlm by remember { mutableStateOf(false) }
    var goldenRunning by remember { mutableStateOf(false) }
    var goldenProgress by remember { mutableStateOf<GoldenRunProgress?>(null) }
    var goldenSummary by remember { mutableStateOf<GoldenRunSummary?>(null) }
    var goldenError by remember { mutableStateOf<String?>(null) }
    var goldenJob by remember { mutableStateOf<Job?>(null) }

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
            if (isDebug) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(
                        checked = includeSlm,
                        onCheckedChange = { if (!goldenRunning) includeSlm = it },
                        enabled = !goldenRunning,
                    )
                    Text(
                        text = stringResource(R.string.debug_golden_include_slm),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    if (goldenRunning) {
                        OutlinedButton(onClick = { goldenJob?.cancel() }) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    } else {
                        Button(
                            onClick = {
                                goldenError = null
                                goldenSummary = null
                                goldenRunning = true
                                goldenJob = scope.launch {
                                    try {
                                        val res = GoldenSetDeviceRunner.run(
                                            context = context,
                                            appServices = appServices,
                                            includeSlm = includeSlm,
                                            onProgress = { p -> goldenProgress = p },
                                        )
                                        goldenSummary = res
                                    } catch (_: CancellationException) {
                                        goldenError = "Cancelled"
                                    } catch (t: Throwable) {
                                        goldenError = t.message ?: t::class.simpleName
                                    } finally {
                                        goldenRunning = false
                                    }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.debug_run_golden_set))
                        }
                    }
                }
                goldenProgress?.let { p ->
                    if (goldenRunning) {
                        Text(
                            text = "Running golden set: ${p.completed}/${p.total} (${p.currentId})",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                goldenSummary?.let { s ->
                    Text(
                        text = "Golden CSVs written (${s.totalQuestions} Qs, gate=${s.gateRows}, wp=${s.wordProblemRows}, warmup=${"%.1f".format(s.embedderWarmupMs)} ms, slmLoad=${s.slmLoadMs?.let { "%.1f".format(it) + " ms" } ?: "n/a"}): ${s.outputDirPath}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                goldenError?.let { err ->
                    Text(
                        text = "Golden run: $err",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                HorizontalDivider()
            }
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
                val wp = trace.wordProblemTrace
                if (wp != null) {
                    Text(
                        text = stringResource(
                            R.string.debug_word_problem,
                            wp.verdict,
                            wp.internalSubcode ?: "none",
                            wp.parseResult,
                            wp.slmMs?.let { "%.1f".format(it) } ?: "n/a",
                            wp.promptTokens?.toString() ?: "n/a",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                val concept = trace.conceptTrace
                if (concept != null) {
                    Text(
                        text = stringResource(
                            R.string.debug_concept_gate,
                            concept.gateVerdict,
                            concept.gateReason,
                            concept.answerMode,
                            concept.chosenContextChunkIds.ifEmpty { listOf("none") }.joinToString(", "),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    concept.gateInputs?.let { g ->
                        Text(
                            text = stringResource(
                                R.string.debug_concept_scores,
                                "%.4f".format(g.topRrfScore),
                                "%.4f".format(g.rrfGap),
                                g.bestVectorScore?.let { "%.3f".format(it) } ?: "n/a",
                                g.topBm25Score?.let { "%.2f".format(it) } ?: "n/a",
                                g.inBothLanesCount.toString(),
                                g.isCrossLanguage.toString(),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.debug_concept_slm,
                            concept.promptTokens?.toString() ?: "n/a",
                            concept.timings.slmFirstTokenMs?.let { "%.1f".format(it) } ?: "n/a",
                            concept.timings.slmTotalMs?.let { "%.1f".format(it) } ?: "n/a",
                            "%.1f".format(concept.timings.embedMs),
                            "%.1f".format(concept.timings.bm25Ms),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (concept.outputCheckResults.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                R.string.debug_concept_checks,
                                concept.outputCheckResults.joinToString("; "),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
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
            FallbackReason.UNSUPPORTED_MATH -> {
                if (result.debugTrace.wordProblemTrace != null) {
                    context.getString(R.string.fallback_word_problem_setup)
                } else {
                    context.getString(R.string.fallback_unsupported_math)
                }
            }
            FallbackReason.UNCERTAIN -> context.getString(R.string.fallback_uncertain)
            FallbackReason.ANSWER_REJECTED -> context.getString(R.string.fallback_answer_rejected)
            FallbackReason.ERROR -> context.getString(R.string.fallback_error)
            null -> card.body
        }
    }
}
