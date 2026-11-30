package com.barelyhuman.mobileollama.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barelyhuman.mobileollama.agent.MODEL_NAME_RULE
import com.barelyhuman.mobileollama.agent.ModelInfo
import com.barelyhuman.mobileollama.agent.isValidModelName

/**
 * Choose a model: the server's models, an optional "no choice" row, and "Custom…" for a name typed by hand.
 *
 * Used in a chat (to switch that thread's model) and in Settings (the default model). It is a list in the main
 * window on purpose, not a dialog, popup or drop-down menu: text fields inside those windows hang the UI tests
 * at ordinary phone widths (see RenameField), and "Custom…" needs a text field.
 *
 * Models that list their capabilities without "tools" are shown but cannot be picked, because the agent needs tool
 * calling. A model with no capability list is unknown, not unsupported, so it stays pickable.
 */
@Composable
fun ModelPicker(
    current: String,
    models: List<ModelInfo>,
    loading: Boolean,
    error: String?,
    onPick: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** When set, a row that picks "" (for example "Ask me each time"). */
    noneLabel: String? = null,
    onClose: (() -> Unit)? = null,
) {
    var customOpen by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(if (current.isNotBlank() && models.none { it.name == current }) current else "") }
    val trimmed = custom.trim()
    val valid = isValidModelName(trimmed)

    Surface(
        shape = Rounded, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            if (!enabled) Note("Wait for the current reply to finish before switching models.")
            when {
                loading -> Note("Loading models…")
                error != null -> { Note(error); TextButton(onClick = onRetry, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Retry") } }
                models.isEmpty() -> { Note("No models listed."); TextButton(onClick = onRetry, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Retry") } }
            }
            noneLabel?.let { Option(it, null, selected = current.isBlank(), enabled = enabled) { onPick("") } }
            // A custom name that is not in the list still shows up, so what is in use is never hidden.
            if (current.isNotBlank() && models.none { it.name == current }) {
                Option(current, "custom", selected = true, enabled = enabled) { onPick(current) }
            }
            models.forEach { m ->
                val detail = when {
                    !m.supportsTools -> "no tool support"
                    m.size != null && m.size!! >= 1_000_000_000 -> "%.0f GB".format(m.size!! / 1e9)
                    else -> null
                }
                Option(m.name, detail, selected = m.name == current, enabled = enabled && m.supportsTools) { onPick(m.name) }
            }
            if (!customOpen) {
                Option("Custom…", null, selected = false, enabled = enabled) { customOpen = true }
            } else {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    OutlinedTextField(
                        value = custom, onValueChange = { custom = it }, singleLine = true, shape = Rounded,
                        placeholder = { Text("e.g. llama3.3:70b") },
                        modifier = Modifier.fillMaxWidth().testTag("custom-model-field"),
                    )
                    if (trimmed.isNotEmpty() && !valid) {
                        Text(MODEL_NAME_RULE, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { customOpen = false }) { Text("Cancel") }
                        TextButton(onClick = { onPick(trimmed); customOpen = false }, enabled = enabled && valid) { Text("Use") }
                    }
                }
            }
            onClose?.let { TextButton(onClick = it, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Close") } }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Option(title: String, detail: String?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            detail?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (selected) Text("✓", fontSize = 15.sp)
    }
}
