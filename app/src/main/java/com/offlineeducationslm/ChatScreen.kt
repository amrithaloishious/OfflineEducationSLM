package com.offlineeducationslm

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
import androidx.compose.material3.Switch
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
import contracts.AnswerEvent
import contracts.AnswerService
import contracts.ScoredChunk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatMessage(
    val text: String,
    val isUser: Boolean,
    val passages: List<ScoredChunk> = emptyList(),
    val citations: List<String> = emptyList(),
    val isCalculator: Boolean = false
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    appServices: AppServices,
    modifier: Modifier = Modifier
) {
    var question by remember { mutableStateOf("") }
    var liteMode by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Initializing offline services...") }
    var answerService by remember { mutableStateOf<AnswerService?>(null) }
    var availablePacks by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedPack by remember { mutableStateOf("textbook_pack") }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var selectedPassage by remember { mutableStateOf<ScoredChunk?>(null) }

    val messages = remember { mutableStateListOf<ChatMessage>() }
    val scope = rememberCoroutineScope()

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
                    if (!appServices.hasSlmModelFile) append(" • Lite mode (no GGUF)")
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Lite", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.width(6.dp))
                Switch(checked = liteMode, onCheckedChange = { liteMode = it })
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
            items(messages) { message ->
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
                            Text(text = message.text)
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
                        val asked = question.trim()
                        val service = answerService ?: return@Button
                        question = ""
                        messages.add(ChatMessage(text = asked, isUser = true))

                        val botIndex = messages.size
                        messages.add(ChatMessage(text = "Searching textbook...", isUser = false))
                        var latestPassages: List<ScoredChunk> = emptyList()
                        val tokenBuffer = StringBuilder()

                        activeJob = scope.launch {
                            try {
                                service.answer(asked, selectedPack, liteMode)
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
                                                messages[botIndex] = messages[botIndex].copy(
                                                    text = formatAnswerForDisplay(tokenBuffer.toString()),
                                                    passages = latestPassages
                                                )
                                            }
                                            is AnswerEvent.CalculatorResult -> {
                                                messages[botIndex] = ChatMessage(
                                                    text = "${event.expression} = ${event.result}",
                                                    isUser = false,
                                                    isCalculator = true
                                                )
                                            }
                                            is AnswerEvent.Done -> {
                                                messages[botIndex] = messages[botIndex].copy(
                                                    text = formatAnswerForDisplay(tokenBuffer.toString()).ifBlank { "Done." },
                                                    passages = latestPassages,
                                                    citations = event.citations
                                                )
                                            }
                                            is AnswerEvent.Fallback -> {
                                                val fallbackText = if (event.passages.isNotEmpty()) {
                                                    "Lite mode (${event.reason}):\n\n" +
                                                        event.passages.joinToString("\n\n") {
                                                            "• [${it.headingPath.ifBlank { it.chunkId }}]\n${it.text}"
                                                        }
                                                } else {
                                                    "Not found in your textbook (${event.reason})."
                                                }
                                                messages[botIndex] = ChatMessage(
                                                    text = fallbackText,
                                                    isUser = false,
                                                    passages = event.passages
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
                            } finally {
                                activeJob = null
                            }
                        }
                    }
                ) {
                    Text("Send")
                }
            }
        }
    }
}

private fun formatAnswerForDisplay(raw: String): String {
    return raw
        .replace("\\ldots", "...")
        .replace("\\times", "×")
        .replace("\\div", "÷")
        .replace(Regex("""\$\s*([^$]+?)\s*\$"""), "$1")
        .replace("$$", "")
        .replace("$", "")
}
