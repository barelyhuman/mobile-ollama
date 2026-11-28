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
import com.barelyhuman.mobileollama.ui.ConnectScreen
import com.barelyhuman.mobileollama.ui.MobileOllamaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MobileOllamaTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val vm: AppViewModel = viewModel()
                    val state by vm.state.collectAsStateWithLifecycle()
                    Surface(Modifier.safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
                        if (state.selectedModel == null) ConnectScreen(state, vm) else ChatScreen(state, vm)
                    }
                }
            }
        }
    }
}
