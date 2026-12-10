package com.offlineeducationslm

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.education.offlineslm.contracts.AnswerEvent
import com.education.offlineslm.contracts.ScoredChunk
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class ChatMessage(
    val text: String,
    val isUser: Boolean,
    val passages: List<ScoredChunk> = emptyList(),
    val citations: List<String> = emptyList(),
    val calcExpression: String? = null,
    val calcResult: String? = null,
    val fromCache: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    engine: OfflineStudyEngine,
    modifier: Modifier = Modifier
) {
    var question by remember { mutableStateOf("") }
    var liteMode by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(engine.status) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var selectedChunk by remember { mutableStateOf<ScoredChunk?>(null) }

    val messages = remember { mutableStateListOf<ChatMessage>() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(engine) {
        status = engine.initialize()
    }

    Scaffold { paddingValues ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(paddingValues)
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
                        text = status.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Lite", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.width(4.dp))
                    Switch(
                        checked = liteMode,
                        onCheckedChange = { liteMode = it }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(messages) { message ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (message.isUser) Alignment.End else Alignment.Start
                    ) {
                        if (message.calcExpression != null && message.calcResult != null) {
                            ElevatedCard(
                                modifier = Modifier.fillMaxWidth(0.9f),
                                colors = CardDefaults.elevatedCardColors(
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                                )
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = "Calculator",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "${message.calcExpression} = ${message.calcResult}",
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                }
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (message.isUser) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                }
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(text = formatMathUnicode(message.text))
                                    if (message.fromCache) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Cached",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }

                        if (message.passages.isNotEmpty() && !message.isUser) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                message.passages.forEach { scored ->
                                    AssistChip(
                                        onClick = { selectedChunk = scored },
                                        label = {
                                            Text(
                                                text = "${scored.chunk.chunkId} (p.${scored.chunk.page})",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                    )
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
                    placeholder = { Text("Ask your textbook question...") },
                    singleLine = true,
                    enabled = status.ready
                )

                Spacer(modifier = Modifier.width(8.dp))

                if (activeJob != null) {
                    OutlinedButton(
                        onClick = {
                            activeJob?.cancel()
                            activeJob = null
                        }
                    ) {
                        Text("Stop")
                    }
                } else {
                    Button(
                        enabled = status.ready && question.isNotBlank(),
                        onClick = {
                            val userQuestion = question.trim()
                            question = ""
                            messages.add(ChatMessage(userQuestion, isUser = true))
                            messages.add(ChatMessage("...", isUser = false))
                            val responseIndex = messages.lastIndex

                            activeJob = scope.launch {
                                var currentText = ""
                                var currentPassages = emptyList<ScoredChunk>()
                                try {
                                    engine.ask(userQuestion, liteMode = liteMode).collect { event ->
                                        when (event) {
                                            is AnswerEvent.Retrieving -> {
                                                messages[responseIndex] = ChatMessage("Searching textbook...", false)
                                            }
                                            is AnswerEvent.Passages -> {
                                                currentPassages = event.chunks
                                                if (currentText.isEmpty()) {
                                                    messages[responseIndex] = ChatMessage(
                                                        text = if (liteMode || !status.slmLoaded) {
                                                            buildLiteText(currentPassages)
                                                        } else {
                                                            "Thinking..."
                                                        },
                                                        isUser = false,
                                                        passages = currentPassages
                                                    )
                                                }
                                            }
                                            is AnswerEvent.Token -> {
                                                currentText += event.text
                                                messages[responseIndex] = ChatMessage(
                                                    text = currentText,
                                                    isUser = false,
                                                    passages = currentPassages
                                                )
                                            }
                                            is AnswerEvent.CalculatorResult -> {
                                                messages[responseIndex] = ChatMessage(
                                                    text = "${event.expression} = ${event.result}",
                                                    isUser = false,
                                                    calcExpression = event.expression,
                                                    calcResult = event.result
                                                )
                                            }
                                            is AnswerEvent.Done -> {
                                                val finalText = currentText.ifBlank {
                                                    if (currentPassages.isNotEmpty()) buildLiteText(currentPassages)
                                                    else messages[responseIndex].text
                                                }
                                                messages[responseIndex] = messages[responseIndex].copy(
                                                    text = finalText,
                                                    passages = currentPassages,
                                                    citations = event.citations,
                                                    fromCache = event.fromCache
                                                )
                                            }
                                            is AnswerEvent.Fallback -> {
                                                val fallbackText = buildString {
                                                    append(event.reason)
                                                    if (event.passages.isNotEmpty()) {
                                                        append("\n\n")
                                                        append(buildLiteText(event.passages))
                                                    }
                                                }
                                                messages[responseIndex] = ChatMessage(
                                                    text = fallbackText,
                                                    isUser = false,
                                                    passages = event.passages
                                                )
                                            }
                                            is AnswerEvent.Refused -> {
                                                messages[responseIndex] = ChatMessage(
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

    selectedChunk?.let { scored ->
        ModalBottomSheet(onDismissRequest = { selectedChunk = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text(
                    text = scored.chunk.headingPath.ifBlank { scored.chunk.chapter },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Chunk: ${scored.chunk.chunkId} · Page ${scored.chunk.page}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = scored.chunk.text,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

private fun buildLiteText(passages: List<ScoredChunk>): String {
    if (passages.isEmpty()) return "No matching passages found."
    return passages.take(3).joinToString("\n\n") { sc ->
        val title = sc.chunk.headingPath.ifBlank { sc.chunk.chapter }
        "[$title | p.${sc.chunk.page}]\n${sc.chunk.text.take(260)}..."
    }
}

private fun formatMathUnicode(raw: String): String {
    var s = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFC)
    // Repair detached Tamil vowel signs / pulli
    s = s.replace(Regex("([\u0B85-\u0BB9])\u0BCA\\s+\u0BCA"), "$1\u0BCA")
        .replace(Regex("([\u0B85-\u0BB9])\u0BCB\\s+\u0BCB"), "$1\u0BCB")
        .replace(Regex("([\u0B85-\u0BB9])\u0BCC\\s+\u0BCC"), "$1\u0BCC")
        .replace(Regex("\\s+([\u0B82\u0BBE-\u0BCD\u0BD7])"), "$1")
        .replace(Regex("([\u0B82\u0BBE-\u0BCD\u0BD7])\\1+"), "$1")
    // Strip Markdown bold/code markers and LaTeX math delimiters
    s = s.replace("**", "")
        .replace("__", "")
        .replace("`", "")
        .replace("$$", "")
        .replace("\\(", "")
        .replace("\\)", "")
        .replace("\\[", "")
        .replace("\\]", "")
    // Remove inline $ ... $ delimiters (keep inner expression trimmed)
    s = s.replace(Regex("\\$\\s*([^$]+?)\\s*\\$")) { it.groupValues[1] }
    s = s.replace("$", "")

    // Convert common LaTeX commands to clean Unicode
    s = s.replace(Regex("\\\\frac\\{([^}]*)\\}\\{([^}]*)\\}")) { "${it.groupValues[1]}/${it.groupValues[2]}" }
        .replace(Regex("\\\\sqrt\\{([^}]*)\\}")) { "√(${it.groupValues[1]})" }
        .replace("\\neq", "≠")
        .replace("\\ne", "≠")
        .replace("\\leq", "≤")
        .replace("\\le", "≤")
        .replace("\\geq", "≥")
        .replace("\\ge", "≥")
        .replace("\\times", "×")
        .replace("\\cdot", "·")
        .replace("\\div", "÷")
        .replace("\\pm", "±")
        .replace("\\approx", "≈")
        .replace("\\infty", "∞")
        .replace("\\pi", "π")
        .replace("\\theta", "θ")
        .replace("\\alpha", "α")
        .replace("\\beta", "β")
        .replace("\\gamma", "γ")
        .replace("\\Delta", "Δ")
        .replace("\\rightarrow", "→")
        .replace("\\to", "→")
        .replace("\\text{", "")
        .replace("\\mathrm{", "")
    // Convert simple exponents like ^2, ^3, ^{2}, ^n
    val supMap = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        'n' to 'ⁿ', '+' to '⁺', '-' to '⁻'
    )
    s = s.replace(Regex("\\^\\{?([0-9n+-]+)\\}?")) { m ->
        m.groupValues[1].map { supMap[it] ?: it }.joinToString("")
    }
    return s.replace(Regex(" {2,}"), " ").trim()
}
