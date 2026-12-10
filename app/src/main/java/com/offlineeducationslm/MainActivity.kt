package com.offlineeducationslm

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import com.offlineeducationslm.ui.theme.OfflineEducationSLMTheme

class MainActivity : ComponentActivity() {

    private lateinit var studyEngine: OfflineStudyEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        studyEngine = OfflineStudyEngine(applicationContext)
        enableEdgeToEdge()
        setContent {
            OfflineEducationSLMTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    ChatScreen(
                        engine = studyEngine,
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::studyEngine.isInitialized) {
            studyEngine.close()
        }
    }
}
