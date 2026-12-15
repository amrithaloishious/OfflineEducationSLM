package com.offlineeducationslm

import com.education.offlineslm.contracts.AnswerCitation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import com.offlineeducationslm.pack.PackLoader
import com.education.offlineslm.contracts.AnswerService
import com.education.offlineslm.contracts.AnswerEvent

import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

data class ChatMessage(
    val text: String,
    val isUser: Boolean = false,
    val citations: List<AnswerCitation> = emptyList()
)

@Composable
fun ChatScreen(
    modifier: Modifier = Modifier,
    answerService: AnswerService? = null
) {

    val context = LocalContext.current

    val packLoader = remember {
        PackLoader(context)
    }

    val availablePacks = remember {
        packLoader.getAvailablePacks()
    }

    var selectedPack by remember {
        mutableStateOf(availablePacks.firstOrNull() ?: "")
    }

    var packMenuExpanded by remember {
        mutableStateOf(false)
    }

    var question by remember {
        mutableStateOf("")
    }

    var isLoading by remember {
        mutableStateOf(false)
    }

    val messages = remember {
        mutableStateListOf<ChatMessage>()
    }

    val scope = rememberCoroutineScope()

    val listState = rememberLazyListState()

    LaunchedEffect(messages.lastOrNull()?.text) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }
    var selectedCitation by remember {
        mutableStateOf<AnswerCitation?>(null)
    }

    Scaffold { paddingValues ->

        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp)
        ) {

            Text(
                text = "Offline Education SLM",
                style = MaterialTheme.typography.headlineSmall
            )

            Text(
                text = "Your offline learning assistant",
                style = MaterialTheme.typography.bodyMedium
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Textbook pack selection

            Box {

                OutlinedButton(
                    onClick = {
                        packMenuExpanded = true
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {

                    Text(
                        text = if (selectedPack.isBlank()) {
                            "Select a textbook pack"
                        } else {
                            "Selected pack: $selectedPack"
                        }
                    )
                }

                DropdownMenu(
                    expanded = packMenuExpanded,
                    onDismissRequest = {
                        packMenuExpanded = false
                    }
                ) {

                    availablePacks.forEach { pack ->

                        DropdownMenuItem(
                            text = {
                                Text(pack)
                            },
                            onClick = {

                                selectedPack = pack
                                packMenuExpanded = false

                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Chat messages

            LazyColumn(
                modifier = Modifier.weight(1f),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {

                items(messages) { message ->

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (message.isUser) {
                            Alignment.End
                        } else {
                            Alignment.Start
                        }
                    ) {

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (message.isUser) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                        ) {

                            Text(
                                text = message.text,
                                modifier = Modifier.padding(12.dp)
                            )
                        }

                        // Source citations

                        if (
                            !message.isUser &&
                            message.citations.isNotEmpty()
                        ) {

                            Spacer(
                                modifier = Modifier.height(6.dp)
                            )

                            message.citations.forEach { citation ->

                                AssistChip(
                                    onClick = {
                                        selectedCitation = citation
                                    },
                                    label = {
                                        Text("${citation.source} - Page ${citation.page}")
                                    }
                                )
                            }
                        }
                    }
                }

                if (isLoading) {

                    item {

                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Question input

            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {

                OutlinedTextField(
                    value = question,

                    onValueChange = {
                        question = it
                    },

                    modifier = Modifier.weight(1f),

                    placeholder = {
                        Text("Ask your question...")
                    },

                    singleLine = true,

                    enabled = !isLoading
                )

                Spacer(
                    modifier = Modifier.width(8.dp)
                )

                Button(

                    enabled = question.isNotBlank() && !isLoading,

                    onClick = {

                        val userQuestion = question.trim()

                        if (selectedPack.isBlank()) {

                            messages.add(
                                ChatMessage(
                                    "Please select a textbook pack first.",
                                    false
                                )
                            )

                            return@Button
                        }

                        messages.add(
                            ChatMessage(
                                userQuestion,
                                true
                            )
                        )

                        val responseIndex = messages.size

                        messages.add(
                            ChatMessage(
                                "Starting retrieval...",
                                false
                            )
                        )

                        question = ""

                        isLoading = true

                        scope.launch {

                            try {

                                if (answerService == null) {

                                    messages[responseIndex] =
                                        ChatMessage(
                                            "AnswerService is not connected yet. The retrieval interface is ready for integration."
                                        )

                                } else {

                                    val generatedText =
                                        StringBuilder()

                                    answerService.answer(
                                        question = userQuestion,
                                        packId = selectedPack
                                    ).collect { event ->

                                        when (event) {

                                            AnswerEvent.Retrieving -> {

                                                messages[responseIndex] =
                                                    ChatMessage(
                                                        "Retrieving relevant textbook passages..."
                                                    )
                                            }

                                            is AnswerEvent.Passages -> {

                                                messages[responseIndex] =
                                                    ChatMessage(
                                                        "Relevant textbook passages retrieved. Generating answer..."
                                                    )
                                            }

                                            is AnswerEvent.Token -> {

                                                generatedText.append(
                                                    event.text
                                                )

                                                messages[responseIndex] =
                                                    ChatMessage(
                                                        generatedText.toString()
                                                    )
                                            }

                                            is AnswerEvent.CalculatorResult -> {

                                                generatedText.append(
                                                    "\n\n${event.expression} = ${event.result}"
                                                )

                                                messages[responseIndex] =
                                                    ChatMessage(
                                                        generatedText.toString()
                                                    )
                                            }

                                            is AnswerEvent.Done -> {

                                                val citations = event.citations

                                                messages[responseIndex] =
                                                    ChatMessage(
                                                        generatedText.toString(),
                                                        false,
                                                        citations
                                                    )
                                            }

                                            is AnswerEvent.Fallback -> {

                                                messages[responseIndex] =
                                                    ChatMessage(
                                                        event.reason
                                                    )
                                            }

                                            is AnswerEvent.Refused -> {

                                                messages[responseIndex] =
                                                    ChatMessage(
                                                        event.reason
                                                    )
                                            }
                                        }
                                    }
                                }

                            } catch (e: Exception) {

                                messages[responseIndex] =
                                    ChatMessage(
                                        "Unable to generate an answer: ${e.message}"
                                    )

                            } finally {

                                isLoading = false
                            }
                        }
                    }

                ) {

                    Text("Send")
                }
            }
        }
} // Scaffold closes here
selectedCitation?.let { citation ->
    AlertDialog(
        onDismissRequest = {
            selectedCitation = null
        },
        title = {
            Text("Source Details")
        },
        text = {
            Text(
                "Source: ${citation.source}\n" +
                        "Page: ${citation.page}\n" +
                        "Chunk ID: ${citation.chunkId}"
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    selectedCitation = null
                }
            ) {
                Text("Close")
            }
        }
    )
}
} // ChatScreen closes here}