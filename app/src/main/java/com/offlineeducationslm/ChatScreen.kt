package com.offlineeducationslm
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.unit.dp
import answer.ConversationContext
import contracts.AnswerEvent
import contracts.AnswerService
import contracts.ScoredChunk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.text.selection.SelectionContainer
data class ChatMessage(
    val text: String,
    val isUser: Boolean,
    val passages: List<ScoredChunk> = emptyList(),
    val citations: List<String> = emptyList(),
    val isCalculator: Boolean = false,
    val originalQuestion: String? = null,
    val isFallback: Boolean = false,
    val fullAnswerSoFar: String = text,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    appServices: AppServices,
    modifier: Modifier = Modifier
) {
    var question by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Initializing offline services...") }
    var answerService by remember { mutableStateOf<AnswerService?>(null) }
    var availablePacks by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedPack by remember { mutableStateOf("textbook_pack") }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var selectedPassage by remember { mutableStateOf<ScoredChunk?>(null) }

    val messages = remember { mutableStateListOf<ChatMessage>() }
        val scope = rememberCoroutineScope()

        fun submitQuery(rawQuery: String) {
            val asked = rawQuery.trim()
            if (asked.isEmpty()) return
            val service = answerService ?: return

            messages.add(ChatMessage(text = asked, isUser = true))

            val prevMsg = messages.lastOrNull {
                !it.isUser && !it.isCalculator && it.passages.isNotEmpty() && it.originalQuestion != null
            }
            val lastTurn = prevMsg?.let {
                ConversationContext.Turn(
                    question = it.originalQuestion!!,
                    answer = if (it.isFallback) "" else it.fullAnswerSoFar,
                    passages = it.passages,
                )
            }

            val resolution = ConversationContext.resolve(asked, lastTurn)
            if (resolution is ConversationContext.Resolution.MissingPreviousTurn) {
                messages.add(
                    ChatMessage(
                        text = "There is no previous answer to continue. Please ask a question from your textbook.",
                        isUser = false
                    )
                )
                return
            }

            val isContinue = resolution is ConversationContext.Resolution.Continue
            val effectiveQuestion = when (resolution) {
                is ConversationContext.Resolution.Continue -> resolution.turn.question
                is ConversationContext.Resolution.RewrittenQuery -> resolution.query
                is ConversationContext.Resolution.DirectQuery -> resolution.query
                ConversationContext.Resolution.MissingPreviousTurn -> asked
            }
            val priorPartial = if (resolution is ConversationContext.Resolution.Continue) {
                resolution.turn.answer
            } else {
                ""
            }
            val eventFlow = when (resolution) {
                is ConversationContext.Resolution.Continue -> service.continueAnswer(
                    resolution.turn.question,
                    resolution.turn.answer,
                    resolution.turn.passages,
                    selectedPack,
                )
                is ConversationContext.Resolution.RewrittenQuery -> service.answer(resolution.query, selectedPack)
                is ConversationContext.Resolution.DirectQuery -> service.answer(resolution.query, selectedPack)
                ConversationContext.Resolution.MissingPreviousTurn -> return
            }

            val botIndex = messages.size
            messages.add(
                ChatMessage(
                    text = if (isContinue) "Continuing answer..." else "Searching textbook...",
                    isUser = false,
                    originalQuestion = effectiveQuestion
                )
            )
            var latestPassages: List<ScoredChunk> = if (isContinue) lastTurn!!.passages else emptyList()
            val tokenBuffer = StringBuilder()

            activeJob = scope.launch {
                try {
                    eventFlow
                        .flowOn(Dispatchers.IO)
                        .collect { event ->
                            when (event) {
                                AnswerEvent.Retrieving -> {
                                    messages[botIndex] = messages[botIndex].copy(
                                        text = "Searching textbook..."
                                    )
                                }
                                is AnswerEvent.Passages -> {
                                    latestPassages = event.chunks
                                    messages[botIndex] = messages[botIndex].copy(
                                        passages = latestPassages
                                    )
                                }
                                is AnswerEvent.Token -> {
                                    tokenBuffer.append(event.text)
                                    val chunkText = tokenBuffer.toString()
                                    val combined = if (priorPartial.isBlank()) chunkText else "$priorPartial $chunkText"
                                    messages[botIndex] = messages[botIndex].copy(
                                        text = chunkText,
                                        passages = latestPassages,
                                        fullAnswerSoFar = combined
                                    )
                                }
                                is AnswerEvent.CalculatorResult -> {
                                    val calcDisplay = if (event.working.isNotEmpty()) {
                                        buildString {
                                            appendLine("${event.expression} → ${event.result}")
                                            appendLine()
                                            appendLine("Steps:")
                                            event.working.forEachIndexed { idx, step ->
                                                appendLine("${idx + 1}. $step")
                                            }
                                        }.trimEnd()
                                    } else {
                                        "${event.expression} = ${event.result}"
                                    }
                                    messages[botIndex] = ChatMessage(
                                        text = calcDisplay,
                                        isUser = false,
                                        isCalculator = true
                                    )
                                }
                                is AnswerEvent.Done -> {
                                    val chunkText = tokenBuffer.toString().ifBlank { "Done." }
                                    val combined = if (priorPartial.isBlank()) chunkText else "$priorPartial $chunkText"
                                    messages[botIndex] = messages[botIndex].copy(
                                        text = chunkText,
                                        passages = latestPassages,
                                        citations = event.citations,
                                        originalQuestion = effectiveQuestion,
                                        isFallback = false,
                                        fullAnswerSoFar = combined
                                    )
                                }
                                is AnswerEvent.Fallback -> {
                                    val fallbackText = if (event.passages.isNotEmpty()) {
                                        "Retrieved passages (${event.reason}):\n\n" +
                                            event.passages.joinToString("\n\n") {
                                                "• [${it.headingPath.ifBlank { it.chunkId }}]\n${it.text}"
                                            }
                                    } else {
                                        "Not found in your textbook (${event.reason})."
                                    }
                                    messages[botIndex] = ChatMessage(
                                        text = fallbackText,
                                        isUser = false,
                                        passages = event.passages,
                                        originalQuestion = effectiveQuestion,
                                        isFallback = true,
                                        fullAnswerSoFar = priorPartial
                                    )
                                }
                                is AnswerEvent.Refused -> {
                                    messages[botIndex] = ChatMessage(
                                        text = event.reason,
                                        isUser = false
                                    )
                                }
                            }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    messages[botIndex] = messages[botIndex].copy(
                        text = "Error: ${t.message ?: t::class.simpleName}"
                    )
                } finally {
                    activeJob = null
                }
            }
        }

    LaunchedEffect(appServices) {
        withContext(Dispatchers.IO) {
            val packs = appServices.packLoader.getAvailablePacks()
            val service = appServices.createAnswerService()
            withContext(Dispatchers.Main) {
                availablePacks = packs.ifEmpty { listOf("textbook_pack") }
                selectedPack = availablePacks.first()
                answerService = service
                statusText = buildString {
                    append("Pack: $selectedPack")
                    if (!appServices.hasOnnxEmbedderFiles) append(" • FTS5-only (no model.onnx)")
                    if (!appServices.hasSlmModelFile) append(" • No GGUF model")
                }
            }
        }
    }

    selectedPassage?.let { chunk ->
        AlertDialog(
            onDismissRequest = { selectedPassage = null },
            title = { Text(chunk.headingPath.ifBlank { chunk.chunkId }) },
            text = {
                Column {
                    if (chunk.page != null) {
                        Text(
                            text = "Page ${chunk.page} • ${chunk.chunkId}",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    Text(chunk.text)
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedPassage = null }) {
                    Text("Close")
                }
            }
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
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Offline Education SLM",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        if (availablePacks.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                availablePacks.forEach { packId ->
                    FilterChip(
                        selected = packId == selectedPack,
                        onClick = { selectedPack = packId },
                        label = { Text(packId) }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(messages.size) { index ->
                val message = messages[index]
                val canContinue = index == messages.lastIndex &&
                    !message.isUser &&
                    !message.isCalculator &&
                    message.passages.isNotEmpty() &&
                    message.originalQuestion != null &&
                    activeJob == null
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (message.isUser) Arrangement.End else Arrangement.Start
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = when {
                            message.isUser -> MaterialTheme.colorScheme.primaryContainer
                            message.isCalculator -> MaterialTheme.colorScheme.tertiaryContainer
                            else -> MaterialTheme.colorScheme.secondaryContainer
                        }
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            SelectionContainer {
                                Text(text = message.text)
                            }
                            if (message.passages.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    message.passages.forEach { chunk ->
                                        AssistChip(
                                            onClick = { selectedPassage = chunk },
                                            label = {
                                                Text(
                                                    chunk.page?.let { "p.$it • ${chunk.chunkId}" }
                                                        ?: chunk.chunkId
                                                )
                                            }
                                        )
                                    }
                                    if (canContinue) {
                                        AssistChip(
                                            onClick = { submitQuery("Continue") },
                                            label = { Text("Continue") }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Ask your question...") },
                singleLine = true
            )

            Spacer(modifier = Modifier.width(8.dp))

            if (activeJob != null) {
                OutlinedButton(
                    onClick = {
                        activeJob?.cancel()
                        activeJob = null
                    }
                ) {
                    Text("Cancel")
                }
            } else {
                Button(
                    enabled = answerService != null && question.isNotBlank(),
                    onClick = {
                        val asked = question
                        question = ""
                        submitQuery(asked)
                    }
                ) {
                    Text("Send")
                }
            }
        }
    }
}
