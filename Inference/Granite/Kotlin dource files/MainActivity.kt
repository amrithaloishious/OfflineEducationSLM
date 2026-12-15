
package com.example.oflineeducationapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {

            var result by remember {
                mutableStateOf("Ready to test Granite and Tokenizer")
            }

            var loading by remember {
                mutableStateOf(false)
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {

                Text(result)

                Spacer(modifier = Modifier.height(24.dp))

                // 1. Granite model test
                Button(
                    enabled = !loading,
                    onClick = {
                        loading = true
                        result = "Running Granite model..."

                        lifecycleScope.launch {
                            result = withContext(Dispatchers.IO) {
                                try {
                                    GraniteOnnxTest(this@MainActivity)
                                        .testModelInference()
                                } catch (e: Exception) {
                                    "Granite Error: ${e.message}"
                                }
                            }

                            loading = false
                        }
                    }
                ) {
                    Text("Test Granite Model")
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 2. Granite tokenizer test
                Button(
                    enabled = !loading,
                    onClick = {
                        loading = true
                        result = "Loading Granite tokenizer..."

                        lifecycleScope.launch {
                            result = withContext(Dispatchers.IO) {
                                try {
                                    GraniteTokenizerTest(this@MainActivity)
                                        .testTokenizer()
                                } catch (e: Exception) {
                                    "Tokenizer Error: ${e.message}"
                                }
                            }

                            loading = false
                        }
                    }
                ) {
                    Text("Test Granite Tokenizer")
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 3. Generate 20 Granite embeddings
                Button(
                    enabled = !loading,
                    onClick = {
                        loading = true
                        result = "Generating 20 Granite embeddings..."

                        lifecycleScope.launch {
                            result = withContext(Dispatchers.IO) {
                                try {
                                    GraniteBatchTest(this@MainActivity)
                                        .generateBatchEmbeddings()
                                } catch (e: Exception) {
                                    "Batch Test Error: ${e.message}"
                                }
                            }

                            loading = false
                        }
                    }
                ) {
                    Text("Generate 20 Granite Embeddings")
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 4. Unseen query retrieval test
                Button(
                    enabled = !loading,
                    onClick = {
                        loading = true
                        result = "Running unseen query retrieval..."

                        lifecycleScope.launch {
                            result = withContext(Dispatchers.IO) {
                                try {
                                    GraniteBatchTest(this@MainActivity)
                                        .testUnseenQueryRetrieval()
                                } catch (e: Exception) {
                                    "Retrieval Error: ${e.message}"
                                }
                            }

                            loading = false
                        }
                    }
                ) {
                    Text("Test Unseen Query Retrieval")
                }

                if (loading) {
                    Spacer(modifier = Modifier.height(24.dp))
                    CircularProgressIndicator()
                }
            }
        }
    }
}
