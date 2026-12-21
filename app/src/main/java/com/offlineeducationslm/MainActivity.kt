package com.offlineeducationslm
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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

    private lateinit var appServices: AppServices

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appServices = AppServices(this)
        enableEdgeToEdge()
        setContent {
            OfflineEducationSLMTheme {
                var currentScreen by remember { mutableStateOf("home") }
                var selectedPack by remember { mutableStateOf("") }

                Scaffold(
                    modifier = Modifier.fillMaxSize()
                ) { innerPadding ->
                    when (currentScreen) {
                        "home" -> {
                            PackHomeScreen(
                                onOpenTamil = {
                                    selectedPack = "tamil_pack"
                                    currentScreen = "chat"
                                },
                                onOpenMaths = {
                                    selectedPack = "math_pack"
                                    currentScreen = "chat"
                                }
                            )
                        }

                        "chat" -> {
                            ChatScreen(
                                appServices = appServices,
                                selectedPackId = selectedPack,
                                onBack = {
                                    currentScreen = "home"
                                },
                                modifier = Modifier.padding(innerPadding)
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::appServices.isInitialized) {
            appServices.release()
        }
    }
}
