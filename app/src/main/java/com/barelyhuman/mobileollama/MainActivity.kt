package com.barelyhuman.mobileollama

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.barelyhuman.mobileollama.ui.AppViewModel
import com.barelyhuman.mobileollama.ui.ChatScreen
import com.barelyhuman.mobileollama.ui.DigitalOceanSetupScreen
import com.barelyhuman.mobileollama.ui.MobileOllamaTheme
import com.barelyhuman.mobileollama.ui.RemoteSetupScreen
import com.barelyhuman.mobileollama.ui.Screen
import com.barelyhuman.mobileollama.ui.SettingsScreen
import com.barelyhuman.mobileollama.ui.ThreadListScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MobileOllamaTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val vm: AppViewModel = viewModel(factory = AppViewModel.factory(applicationContext))
                    val state by vm.state.collectAsStateWithLifecycle()
                    Surface(Modifier.safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
                        when (state.screen) {
                            Screen.Threads -> ThreadListScreen(state, vm)
                            Screen.Settings -> SettingsScreen(state, vm)
                            Screen.Chat -> ChatScreen(state, vm)
                            Screen.RemoteSetup -> RemoteSetupScreen(state, vm)
                            Screen.DigitalOceanSetup -> DigitalOceanSetupScreen(state, vm)
                        }
                    }
                }
            }
        }
    }
}
