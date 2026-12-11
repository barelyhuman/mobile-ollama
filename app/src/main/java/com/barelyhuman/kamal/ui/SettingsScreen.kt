package com.barelyhuman.kamal.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barelyhuman.kamal.agent.AppSettings
import com.barelyhuman.kamal.data.RemoteEnvironment

@Composable
fun SettingsScreen(state: UiState, actions: AppActions) {
    BackHandler(onBack = actions::closeSettings)
    var baseUrl by remember { mutableStateOf(state.settings.baseUrl) }
    var apiKey by remember { mutableStateOf(state.apiKey) }
    var reveal by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(state.settings.defaultModel) }
    var numCtx by remember { mutableStateOf(state.settings.numCtx.toString()) }
    var temperature by remember { mutableStateOf(state.settings.temperature.toString()) }
    var alwaysAllow by remember { mutableStateOf(state.settings.alwaysAllow) }
    var numberError by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<RemoteEnvironment?>(null) }

    /** Reads the form; null (and an inline message) if a number is not a number. */
    fun draft(): AppSettings? {
        val ctx = numCtx.trim().toIntOrNull()
        val temp = temperature.trim().toDoubleOrNull()
        numberError = when {
            ctx == null -> "Context window must be a whole number."
            temp == null -> "Temperature must be a number."
            else -> null
        }
        if (numberError != null) return null
        return AppSettings(baseUrl, model, ctx!!, temp!!, alwaysAllow)
    }

    Column(Modifier.fillMaxSize()) {
        Header("Settings") {
            Text(
                "Back",
                Modifier.clickable(onClick = actions::closeSettings).padding(12.dp),
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                SectionLabel("Server")
                OutlinedTextField(
                    value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Server URL") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, shape = Rounded,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
            item {
                OutlinedTextField(
                    value = apiKey, onValueChange = { apiKey = it }, label = { Text("API key") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = Rounded,
                    placeholder = { Text("From ollama.com/settings/keys") },
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        Text(
                            if (reveal) "Hide" else "Show",
                            Modifier.clickable { reveal = !reveal }.padding(12.dp),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
            item {
                OutlinedButton(
                    onClick = { draft()?.let { actions.testConnection(it, apiKey) } },
                    enabled = !state.loadingModels,
                    shape = Rounded,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Test connection") }
            }
            item {
                Column(Modifier.padding(top = 16.dp)) { SectionLabel("Default model") }
                OutlinedTextField(
                    value = model, onValueChange = { model = it }, label = { Text("Model for new threads") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, shape = Rounded,
                    placeholder = { Text("Leave empty to choose each time") },
                )
            }
            if (state.models.isNotEmpty()) {
                item {
                    Text(
                        "Available: " + state.models.take(12).joinToString(", ") { it.name } + if (state.models.size > 12) ", …" else "",
                        fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(Modifier.padding(top = 4.dp)) {
                        state.models.take(4).forEach { m ->
                            Text(
                                m.name,
                                Modifier.clickable { model = m.name }.padding(end = 16.dp, top = 8.dp, bottom = 8.dp),
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
            }
            item {
                Column(Modifier.padding(top = 16.dp)) { SectionLabel("Generation") }
                OutlinedTextField(
                    value = numCtx, onValueChange = { numCtx = it }, label = { Text("Context window (tokens)") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, shape = Rounded,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            item {
                OutlinedTextField(
                    value = temperature, onValueChange = { temperature = it }, label = { Text("Temperature") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = Rounded,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
            item {
                Column(Modifier.padding(top = 16.dp)) { SectionLabel("Approvals") }
                Row(
                    Modifier.fillMaxWidth().toggleable(alwaysAllow, role = Role.Switch) { alwaysAllow = it; actions.setAlwaysAllow(it) }.padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Always allow")
                        Text(
                            "Run commands and write files without asking. Applies immediately, no need to press Save. Read the risks in docs/REMOTE.md first.",
                            fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = alwaysAllow, onCheckedChange = null)
                }
            }
            item {
                Column(Modifier.padding(top = 16.dp)) { SectionLabel("Remote workspaces") }
                Text(
                    "A machine you own (a server or cloud VM) where the agent can run commands, tests and git. Set it up once over SSH; after that this app uses HTTPS and SSH is not used again.",
                    Modifier.padding(top = 8.dp), fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(state.orphanDroplets, key = { "orphan-$it" }) { id ->
                Surface(
                    shape = Rounded, color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error), modifier = Modifier.fillMaxWidth().testTag("orphan-$id"),
                ) {
                    Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Leftover machine (droplet $id)", fontSize = 15.sp)
                            Text("Setup failed and it could not be deleted, so it may still be billing.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("Delete now", Modifier.clickable { actions.deleteOrphan(id) }.padding(10.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            items(state.orphanBoxd, key = { "orphan-boxd-${it.id}" }) { o ->
                Surface(
                    shape = Rounded, color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error), modifier = Modifier.fillMaxWidth().testTag("orphan-boxd-${o.id}"),
                ) {
                    Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Leftover machine (boxd ${o.id}, ${state.boxd.regions.firstOrNull { it.id == o.region }?.name?.ifBlank { null } ?: o.region})", fontSize = 15.sp)
                            Text("Setup failed and it could not be deleted, so it may still be billing.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        RowAction("Delete now", "orphan-boxd-delete-${o.id}", MaterialTheme.colorScheme.error) { actions.deleteBoxdOrphan(o.id) }
                    }
                }
            }
            items(state.environments, key = { it.id }) { env ->
                Surface(
                    shape = Rounded, color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(env.name, fontSize = 15.sp)
                            Text(
                                if (env.isBoxd) "boxd · ${state.boxd.regions.firstOrNull { it.id == env.region }?.name?.ifBlank { null } ?: env.region ?: "?"}" + (env.workspaceRoot?.let { "  ·  $it" } ?: "")
                                else env.url + (env.monthlyUsd?.let { "  ·  about $%.0f/month at DigitalOcean".format(it) } ?: ""),
                                fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        RowAction("Test", "env-test-${env.id}", MaterialTheme.colorScheme.onSurfaceVariant) { actions.testEnvironment(env.id) }
                        if (env.isDigitalOcean || env.isBoxd) {
                            RowAction("Delete", "env-delete-${env.id}", MaterialTheme.colorScheme.onSurfaceVariant) { confirmDelete = env }
                        } else {
                            RowAction("Remove", "env-remove-${env.id}", MaterialTheme.colorScheme.onSurfaceVariant) { actions.removeEnvironment(env.id) }
                        }
                    }
                }
            }
            state.environmentMessage?.let { msg ->
                item { Text(msg, fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            item {
                Button(
                    onClick = actions::openDigitalOcean, shape = Rounded,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Create a DigitalOcean machine") }
            }
            item {
                Button(
                    onClick = actions::openBoxd, shape = Rounded,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Create a boxd machine") }
            }
            item {
                OutlinedButton(
                    onClick = actions::openRemoteSetup, shape = Rounded,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Use my own server (SSH)") }
            }
            item {
                Column(Modifier.padding(top = 16.dp)) { SectionLabel("Diagnostics") }
                Text(
                    "A log of what the app did, with passwords and tokens removed. Share it when something goes wrong.",
                    Modifier.padding(top = 8.dp), fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.padding(top = 4.dp)) {
                    TextButton(onClick = actions::shareLog) { Text("Share log") }
                    TextButton(onClick = actions::copyLog) { Text("Copy log") }
                    TextButton(onClick = actions::clearLog) { Text("Clear log") }
                }
            }
            (numberError ?: state.settingsMessage)?.let { msg ->
                item { Text(msg, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            item {
                Button(
                    onClick = { draft()?.let { actions.saveSettings(it, apiKey) } },
                    shape = Rounded,
                    modifier = Modifier.fillMaxWidth().height(48.dp).padding(top = 0.dp),
                ) { Text("Save") }
            }
        }
    }

    confirmDelete?.let { env ->
        // A dialog of our own: the standard one lays out a single row of buttons and mangles a stack of three.
        Dialog(onDismissRequest = { confirmDelete = null }) {
            Surface(
                shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Delete this machine?", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "\"${env.name}\" will be deleted at ${if (env.isBoxd) "boxd" else "DigitalOcean"} along with everything on it, and its charges stop. This cannot be undone.",
                        fontSize = 14.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = { actions.deleteMachine(env.id); confirmDelete = null },
                        shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) { Text("Delete machine") }
                    OutlinedButton(
                        onClick = { actions.removeEnvironment(env.id); confirmDelete = null },
                        shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) { Text("Only remove from this app") }
                    TextButton(
                        onClick = { confirmDelete = null },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) { Text("Keep it") }
                }
            }
        }
    }
}

/** A text action in a list row with a 48dp touch target. */
@Composable
private fun RowAction(label: String, tag: String, color: Color, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag(tag).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) { Text(label, fontSize = 13.sp, color = color) }
}
