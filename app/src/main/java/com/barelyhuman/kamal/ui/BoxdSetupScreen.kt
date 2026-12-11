package com.barelyhuman.kamal.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barelyhuman.kamal.bootstrap.boxd.BoxdRegion

private val nameRule = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")

/** A machine name boxd accepts as a hostname: lowercase letters, digits and dashes, not starting or ending with a dash. */
fun validBoxdName(name: String): Boolean = nameRule.matches(name)

/** "Frankfurt (fra)", or just the id when the region has no name. */
fun boxdRegionLabel(r: BoxdRegion): String = if (r.name.isBlank() || r.name == r.id) r.id else "${r.name} (${r.id})"

/**
 * Creates a machine in the person's own boxd account. boxd bills per second while the machine exists; the app cannot
 * read boxd's rates, so the confirmation says that instead of showing a price.
 */
@Composable
fun BoxdSetupScreen(state: UiState, actions: AppActions) {
    BackHandler(onBack = actions::closeBoxd)
    val b = state.boxd
    var key by remember { mutableStateOf("") } // not rememberSaveable: it must not land in saved instance state
    var name by remember { mutableStateOf("kamal") }
    val regionIds = b.regions.map { it.id }
    val defaultRegion = (b.regions.firstOrNull { it.home && it.enabled } ?: b.regions.firstOrNull { it.enabled })?.id.orEmpty()
    var region by remember(regionIds) { mutableStateOf(defaultRegion) }
    val homeDisabled = b.regions.firstOrNull { it.home }?.enabled == false
    var vcpu by remember(b.sizes.map { it.vcpu }) { mutableStateOf((b.sizes.firstOrNull { it.vcpu == 2 } ?: b.sizes.firstOrNull())?.vcpu ?: 0) }
    var confirm by remember { mutableStateOf(false) }
    val chosenSize = b.sizes.firstOrNull { it.vcpu == vcpu }
    val chosenRegion = b.regions.firstOrNull { it.id == region && it.enabled }
    val cleanName = name.trim()
    val nameOk = validBoxdName(cleanName)

    Column(Modifier.fillMaxSize()) {
        Header("boxd") {
            Text("Back", Modifier.clickable(onClick = actions::closeBoxd).padding(12.dp), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(
                    "Creates a small Linux machine in your boxd account for the agent to work on. The app runs commands on it through boxd; nothing is installed on it.",
                    fontSize = 14.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (b.error != null && !b.failed) item { ErrorBanner(b.error!!) }
            if (b.creating || b.finished || b.failed) {
                if (b.failed) b.error?.let { msg -> item { ErrorBanner(msg) } }
                items(b.log.size) { i -> Text(b.log[i], fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (b.creating) {
                    item { CircularProgressIndicator(Modifier.padding(top = 8.dp), strokeWidth = 2.dp) }
                    item { OutlinedButton(onClick = actions::cancelBoxdSetup, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Cancel and delete the machine") } }
                }
                if (b.failed) {
                    item { Button(onClick = actions::dismissBoxdFailure, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Back") } }
                    item { OutlinedButton(onClick = actions::shareLog, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Share log") } }
                }
                if (b.finished) {
                    item { Text(b.warning ?: "Done. The machine is ready: choose it when you start a new thread.", fontSize = 14.sp, lineHeight = 21.sp) }
                    item { Button(onClick = actions::closeBoxd, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Done") } }
                }
            } else if (!b.connected) {
                item {
                    Text(
                        "Create an API key in the boxd console (API keys) as a member key, and paste it here once. It is stored encrypted on this phone. The app checks the key before it creates anything.",
                        fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (b.hasSavedKey && b.loading) item { Text("Using your saved key…", fontSize = 14.sp) }
                if (!b.hasSavedKey) {
                    item {
                        OutlinedTextField(
                            value = key, onValueChange = { key = it }, label = { Text("boxd API key") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true, shape = Rounded,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        )
                    }
                }
                item {
                    Button(
                        onClick = { actions.connectBoxd(key); key = "" },
                        enabled = !b.loading && !b.hasSavedKey && key.isNotBlank(), shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) { if (b.loading) CircularProgressIndicator(Modifier.height(18.dp), strokeWidth = 2.dp) else Text("Connect") }
                }
                if (b.hasSavedKey && !b.loading) {
                    item { TextButton(onClick = actions::forgetBoxdKey) { Text("Forget the saved key") } }
                }
            } else {
                item {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it }, label = { Text("Name") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, shape = Rounded, isError = !nameOk,
                        supportingText = { Text(if (nameOk) "Lowercase letters, digits, dashes." else "Letters a-z, digits and dashes only.") },
                    )
                }
                item { SectionLabel("Region") }
                if (homeDisabled) item { Text("Your home region is not enabled for your organization, so another region is preselected.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(b.regions, key = { it.id }) { r ->
                    Choice(
                        boxdRegionLabel(r), if (r.enabled) (if (r.home) "Home region" else null) else "Ask an org admin to enable it",
                        selected = r.id == region && r.enabled, enabled = r.enabled, tag = "region-${r.id}",
                    ) { region = r.id }
                }
                item { SectionLabel("Size") }
                items(b.sizes, key = { it.vcpu }) { s ->
                    Choice(s.label, null, selected = s.vcpu == vcpu, enabled = true, tag = "size-${s.vcpu}") { vcpu = s.vcpu }
                }
                item {
                    Button(
                        onClick = { confirm = true }, enabled = !b.creating && nameOk && chosenSize != null && chosenRegion != null, shape = Rounded,
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("boxd-create"),
                    ) { Text("Create machine") }
                }
                item { TextButton(onClick = actions::forgetBoxdKey) { Text("Forget the saved key") } }
            }
        }
    }

    if (confirm && chosenSize != null && chosenRegion != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Create and start billing?") },
            text = {
                Text(
                    "This creates \"$cleanName\" (${chosenSize.label}) in ${boxdRegionLabel(chosenRegion)}. " +
                        "boxd bills the machine per second while it exists. This app does not show a price because it cannot read boxd's rates; check your boxd account. " +
                        "If setup fails the app removes the machine again. You can delete it from Settings.",
                    fontSize = 14.sp, lineHeight = 21.sp,
                )
            },
            confirmButton = { TextButton(enabled = !b.creating, onClick = { confirm = false; actions.createBoxdMachine(cleanName, chosenRegion.id, chosenSize.vcpu) }, modifier = Modifier.testTag("boxd-confirm")) { Text("Create") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Choice(title: String, detail: String?, selected: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = Rounded, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth().testTag(tag)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { if (!enabled) stateDescription = detail ?: "Not available" },
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                title + if (selected) "  ✓" else "", fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else muted.copy(alpha = 0.6f),
            )
            detail?.let { Text(it, fontSize = 13.sp, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}
