package com.barelyhuman.kamal.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.barelyhuman.kamal.assistant.AppSettings

/** Settings: how the model runs, the persona, the Hugging Face token, and the log. Numbers are parsed with plain digits only. */
@Composable
fun SettingsScreen(state: UiState, actions: AppActions) {
    BackHandler(onBack = actions::closeSettings)
    val s = state.settings
    var ctx by rememberSaveable { mutableStateOf(s.numCtx.toString()) }
    var temp by rememberSaveable { mutableStateOf(s.temperature.toString()) }
    var threads by rememberSaveable { mutableStateOf(s.threads.toString()) }
    var persona by rememberSaveable { mutableStateOf(s.systemPrompt) }
    var useGpu by rememberSaveable { mutableStateOf(s.useGpu) }
    var think by rememberSaveable { mutableStateOf(s.thinkByDefault) }
    var token by rememberSaveable { mutableStateOf(state.hfToken) }

    val ctxValue = ctx.toIntOrNull()
    val tempValue = temp.replace(',', '.').toDoubleOrNull()
    val threadsValue = threads.toIntOrNull()
    val valid = ctxValue != null && tempValue != null && threadsValue != null

    Column(Modifier.fillMaxSize()) {
        Header("Settings")
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionLabel("Model")
            Field("Context size (tokens)", ctx, { ctx = it }, number = true, supporting = "Larger remembers more but needs more memory: each token of context takes memory for every reply, and 4096 suits most phones (8192 is the most).", error = ctxValue == null)
            Field("Temperature", temp, { temp = it }, number = true, supporting = "Lower is more focused, higher more varied.", error = tempValue == null)
            Field("CPU threads", threads, { threads = it }, number = true, supporting = threadsHint(state, threadsValue), error = threadsValue == null)
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Use the GPU", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Can speed up long prompts on phones with a Snapdragon (Adreno) GPU. It shares the phone's memory, so on big models writing is often slower with it on; the app turns it off by itself when it measures that. Models with Mamba layers (such as Granite 4.0 H) always stay on the CPU.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!useGpu && s.gpuTurnedOff) {
                        Text(
                            s.gpuTurnedOffNote.ifBlank { "The app was stopped while using the GPU, so it turned this off. Turn it on to try again." },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(checked = useGpu, onCheckedChange = { useGpu = it })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Think by default", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Lets models that can reason think before they answer. Slower, often better. Each thread can change it with the Think button.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = think, onCheckedChange = { think = it }, modifier = Modifier.testTag("think-default"))
            }
            SectionLabel("Personality")
            OutlinedTextField(
                value = persona, onValueChange = { persona = it }, label = { Text("System prompt") },
                supportingText = { Text("Leave empty for the built-in one.") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
            )
            SectionLabel("Hugging Face")
            OutlinedTextField(
                value = token, onValueChange = { token = it }, label = { Text("Access token (optional)") },
                supportingText = { Text("Only needed for gated models. Stored encrypted and sent only to huggingface.co.") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            SectionLabel("Diagnostics")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = actions::shareLog) { Text("Share log") }
                TextButton(onClick = actions::copyLog) { Text("Copy log") }
                TextButton(onClick = actions::clearLog) { Text("Clear log") }
            }
            state.settingsMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onBackground)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = actions::closeSettings) { Text("Cancel") }
            TextButton(
                enabled = valid,
                onClick = {
                    actions.saveSettings(
                        s.copy(numCtx = ctxValue!!, temperature = tempValue!!, threads = threadsValue!!, useGpu = useGpu, systemPrompt = persona.trim(), thinkByDefault = think),
                        token,
                    )
                },
            ) { Text("Save") }
        }
    }
}

/**
 * What the threads number means on this phone: the resolved automatic count, and a word when every fast core is in
 * use (generation then competes with the screen, which is what makes the app feel slow while it writes).
 */
private fun threadsHint(state: UiState, threads: Int?): String {
    val cpu = state.cpu
    return when {
        threads == null -> ""
        threads == 0 && cpu.autoThreads > 0 -> "Automatic (${cpu.autoThreads} on this phone): one fewer than the ${cpu.fastCores} fast cores, so the screen stays smooth."
        threads == 0 -> "Automatic: one fewer than the fast cores, so the screen stays smooth."
        cpu.usesEveryFastCore(threads) -> "That is every fast core, so scrolling can stutter while the model writes. 0 leaves one free."
        else -> "More is not always faster."
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, number: Boolean, supporting: String, error: Boolean) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        supportingText = { Text(if (error) "Enter a number." else supporting) },
        isError = error, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text),
        modifier = Modifier.fillMaxWidth(),
    )
}
