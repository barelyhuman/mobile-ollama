package com.barelyhuman.mobileollama.ui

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barelyhuman.mobileollama.bootstrap.digitalocean.DoSize
import com.barelyhuman.mobileollama.bootstrap.digitalocean.suggestedSizes

fun priceText(size: DoSize): String = "$%.2f/month ($%.3f/hour)".format(size.monthlyUsd, size.hourlyUsd)

/**
 * Creates a machine in the person's own DigitalOcean account. The cost is shown on the choice and again in the
 * confirmation, because the machine bills until it is deleted.
 */
@Composable
fun DigitalOceanSetupScreen(state: UiState, actions: AppActions) {
    BackHandler(onBack = actions::closeDigitalOcean)
    val d = state.digitalOcean
    var token by remember { mutableStateOf("") } // not rememberSaveable: it must not land in saved instance state
    var name by remember { mutableStateOf("mobile-ollama") }
    var region by remember(d.regions) { mutableStateOf(d.regions.firstOrNull { it.slug == "nyc3" }?.slug ?: d.regions.firstOrNull()?.slug.orEmpty()) }
    var size by remember(region, d.sizes) { mutableStateOf(suggestedSizes(d.sizes, region).firstOrNull()?.slug.orEmpty()) }
    var confirm by remember { mutableStateOf(false) }
    val chosen = d.sizes.firstOrNull { it.slug == size }

    Column(Modifier.fillMaxSize()) {
        Header("DigitalOcean") {
            Text("Back", Modifier.clickable(onClick = actions::closeDigitalOcean).padding(12.dp), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(
                    "Creates a small Ubuntu server in your DigitalOcean account for the agent to work on. DigitalOcean bills your account for it until you delete it here.",
                    fontSize = 14.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Errors go first, right under the intro: a failure at the bottom of a long list of regions looks like nothing happened.
            if (d.error != null && !d.failed) item { ErrorBanner(d.error!!) }
            if (d.creating || d.finished || d.failed) {
                if (d.failed) d.error?.let { msg -> item { ErrorBanner(msg) } }
                items(d.log.size) { i -> Text(d.log[i], fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (d.creating) {
                    item { CircularProgressIndicator(Modifier.padding(top = 8.dp), strokeWidth = 2.dp) }
                    item { OutlinedButton(onClick = actions::cancelDigitalOceanSetup, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Cancel and delete the machine") } }
                }
                if (d.failed) {
                    item { Button(onClick = actions::dismissDigitalOceanFailure, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Back to options") } }
                    item { OutlinedButton(onClick = actions::shareLog, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Share log") } }
                }
                if (d.finished) {
                    item { Text(d.warning ?: "Done. The machine is ready: choose it when you start a new thread.", fontSize = 14.sp, lineHeight = 21.sp) }
                    item { Button(onClick = actions::closeDigitalOcean, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Done") } }
                }
            } else if (!d.connected) {
                item {
                    Text(
                        "Create an API token in the DigitalOcean control panel (API, Generate New Token) with custom scopes: droplet create, read and delete, plus read for regions, sizes, actions, images, snapshots and VPCs. DigitalOcean needs those reads to create a droplet. Nothing else is needed. The app checks the token before it creates anything.",
                        fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (d.hasSavedToken && d.loading) item { Text("Using your saved token…", fontSize = 14.sp) }
                if (!d.hasSavedToken) {
                    item {
                        OutlinedTextField(
                            value = token, onValueChange = { token = it }, label = { Text("DigitalOcean API token") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true, shape = Rounded,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        )
                    }
                }
                item {
                    Button(
                        onClick = { actions.connectDigitalOcean(token); token = "" },
                        enabled = !d.loading && !d.hasSavedToken, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) { if (d.loading) CircularProgressIndicator(Modifier.height(18.dp), strokeWidth = 2.dp) else Text("Connect") }
                }
                if (d.hasSavedToken && !d.loading) {
                    item { TextButton(onClick = actions::forgetDigitalOceanToken) { Text("Forget the saved token") } }
                }
            } else {
                item { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = Rounded) }
                item { SectionLabel("Region") }
                items(d.regions, key = { it.slug }) { r -> Choice(r.name.ifBlank { r.slug }, null, selected = r.slug == region) { region = r.slug } }
                item { SectionLabel("Size") }
                val options = suggestedSizes(d.sizes, region)
                if (options.isEmpty()) item { Text("No suitable machine sizes are available in this region. Pick another.", fontSize = 14.sp) }
                items(options, key = { it.slug }) { s -> Choice("${s.label}", priceText(s), selected = s.slug == size) { size = s.slug } }
                item {
                    Button(
                        onClick = { confirm = true }, enabled = chosen != null, shape = Rounded,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) { Text(chosen?.let { "Create machine ($%.0f/month)".format(it.monthlyUsd) } ?: "Create machine") }
                }
                item { TextButton(onClick = actions::forgetDigitalOceanToken) { Text("Forget the saved token") } }
            }
        }
    }

    if (confirm && chosen != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Create and start billing?") },
            text = {
                Text(
                    "This creates \"$name\" (${chosen.label}) in ${d.regions.firstOrNull { it.slug == region }?.name ?: region}. " +
                        "DigitalOcean will charge your account ${priceText(chosen)} until you delete it. You can delete it from Settings.",
                    fontSize = 14.sp, lineHeight = 21.sp,
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; actions.createDigitalOceanMachine(name, region, size) }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Choice(title: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = Rounded, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(title + if (selected) "  ✓" else "", fontSize = 15.sp)
            detail?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
fun ErrorBanner(message: String) {
    Surface(
        shape = Rounded, color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface), modifier = Modifier.fillMaxWidth(),
    ) {
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(message, Modifier.padding(14.dp), fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}
