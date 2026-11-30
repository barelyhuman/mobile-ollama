package com.barelyhuman.mobileollama

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.barelyhuman.mobileollama.ui.AppActions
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
                    // Sharing and copying need an Activity; everything else is the ViewModel's.
                    val actions = remember(vm) {
                        object : AppActions by vm {
                            override fun shareLog() = this@MainActivity.shareLog(vm)
                            override fun copyLog() = this@MainActivity.copyLog(vm)
                        }
                    }
                    Surface(Modifier.safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
                        when (state.screen) {
                            Screen.Threads -> ThreadListScreen(state, actions)
                            Screen.Settings -> SettingsScreen(state, actions)
                            Screen.Chat -> ChatScreen(state, actions)
                            Screen.RemoteSetup -> RemoteSetupScreen(state, actions)
                            Screen.DigitalOceanSetup -> DigitalOceanSetupScreen(state, actions)
                        }
                    }
                }
            }
        }
    }

    private fun shareLog(vm: AppViewModel) {
        val file = vm.exportLogFile(MobileOllamaApp.deviceInfo())
        if (file == null) { Toast.makeText(this, "There is no log yet.", Toast.LENGTH_SHORT).show(); return }
        val uri = FileProvider.getUriForFile(this, "$packageName.logs", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Mobile Ollama log")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share log"))
    }

    private fun copyLog(vm: AppViewModel) {
        val text = vm.logText(MobileOllamaApp.deviceInfo())
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // The most recent part is what matters, and very large clips can be refused by the system.
        clipboard.setPrimaryClip(ClipData.newPlainText("Mobile Ollama log", text.takeLast(30_000)))
        Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show()
    }
}
