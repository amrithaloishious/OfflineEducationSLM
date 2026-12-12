
package com.offlineeducationslm

import androidx.compose.ui.platform.LocalContext
import com.offlineeducationslm.pack.PackLoader
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class ChatMessage(
    val text: String,
    val isUser: Boolean,
    val citations: List<String> = emptyList()
)

@Composable
fun ChatScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val packLoader = remember { PackLoader(context) }

    val availablePacks = remember {
        packLoader.getAvailablePacks()
    }

    var selectedPack by remember {
        mutableStateOf(availablePacks.firstOrNull() ?: "")
    }

    var packMenuExpanded by remember {
        mutableStateOf(false)
    }

    var question by remember { mutableStateOf("") }

    val messages = remember {
        mutableStateListOf<ChatMessage>()
    }

    val scope = rememberCoroutineScope()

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

            Box {
                OutlinedButton(
                    onClick = { packMenuExpanded = true },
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
                    onDismissRequest = { packMenuExpanded = false }
                ) {
                    availablePacks.forEach { pack ->
                        DropdownMenuItem(
                            text = { Text(pack) },
                            onClick = {
                                selectedPack = pack
                                packMenuExpanded = false
                            }
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {

                items(messages) { message ->

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement =
                            if (message.isUser) Arrangement.End
                            else Arrangement.Start
                    ) {

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color =
                                if (message.isUser)
                                    MaterialTheme.colorScheme.primaryContainer
                                else
                                    MaterialTheme.colorScheme.secondaryContainer
                        ) {

                            Text(
                                text = message.text,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                        if (!message.isUser && message.citations.isNotEmpty()) {
                            Row(
                                modifier = Modifier.padding(top = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                message.citations.forEach { citation ->
                                    AssistChip(
                                        onClick = { },
                                        label = {
                                            Text(citation)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {

                OutlinedTextField(
                    value = question,
                    onValueChange = { question = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text("Ask your question...")
                    },
                    singleLine = true
                )

                Spacer(modifier = Modifier.width(8.dp))

                Button(
                    onClick = {

                        if (question.isNotBlank()) {

                            val userQuestion = question.trim()

                            messages.add(
                                ChatMessage(userQuestion, true)
                            )

                            messages.add(
                                ChatMessage("", false)
                            )

                            val responseIndex = messages.lastIndex

                            question = ""

                            scope.launch {

                                val demoResponse =
                                    "This is a demo response. The offline AI model will be connected later."

                                val words = demoResponse.split(" ")
                                var currentText = ""

                                for (word in words) {

                                    currentText +=
                                        if (currentText.isEmpty()) word
                                        else " $word"

                                    messages[responseIndex] =
                                        ChatMessage(currentText, false)

                                    delay(150)
                                }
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
