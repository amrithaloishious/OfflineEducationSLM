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

    private lateinit var appServices: AppServices

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appServices = AppServices(this)
        enableEdgeToEdge()
        setContent {
            OfflineEducationSLMTheme {
                Scaffold(
                    modifier = Modifier.fillMaxSize()
                ) { innerPadding ->
                    ChatScreen(
                        appServices = appServices,
                        modifier = Modifier.padding(innerPadding)
                    )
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
