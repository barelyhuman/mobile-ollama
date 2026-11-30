package com.barelyhuman.mobileollama.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import com.barelyhuman.mobileollama.bootstrap.SshAuth

/**
 * Sets up a machine over SSH, once. The password or key typed here is held in memory only (deliberately not
 * rememberSaveable, which would write it into saved instance state) and is dropped when setup ends.
 */
@Composable
fun RemoteSetupScreen(state: UiState, actions: AppActions) {
    BackHandler(onBack = actions::closeRemoteSetup)
    val setup = state.setup
    var name by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var sshPort by remember { mutableStateOf("22") }
    var user by remember { mutableStateOf("root") }
    var usePassword by remember { mutableStateOf(true) }
    var password by remember { mutableStateOf("") }
    var privateKey by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var httpsPort by remember { mutableStateOf("8443") }
    var formError by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize()) {
        Header("Set up a machine") {
            Text("Back", Modifier.clickable(onClick = actions::closeRemoteSetup).padding(12.dp), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(
                    "Works with Debian or Ubuntu servers with systemd, logging in as root or a user with passwordless sudo. " +
                        "This app logs in once to install the runner, then disconnects. Your password or key is not saved.",
                    fontSize = 14.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!setup.running && !setup.finished) {
                item { Field("Name", name, { name = it }, "My server") }
                item { Field("Host or IP address", host, { host = it }, "203.0.113.7", KeyboardType.Uri) }
                item { Field("SSH port", sshPort, { sshPort = it }, keyboard = KeyboardType.Number) }
                item { Field("Username", user, { user = it }) }
                item {
                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Password", Modifier.clickable { usePassword = true }.padding(vertical = 8.dp), fontSize = 14.sp, color = if (usePassword) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Private key", Modifier.clickable { usePassword = false }.padding(vertical = 8.dp), fontSize = 14.sp, color = if (!usePassword) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (usePassword) {
                    item { Field("SSH password", password, { password = it }, secret = true) }
                } else {
                    item {
                        OutlinedTextField(
                            value = privateKey, onValueChange = { privateKey = it }, label = { Text("Private key (paste the whole file)") },
                            modifier = Modifier.fillMaxWidth().height(140.dp), shape = Rounded,
                            textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                    item { Field("Key passphrase (if it has one)", passphrase, { passphrase = it }, secret = true) }
                }
                item { Field("HTTPS port for the runner", httpsPort, { httpsPort = it }, keyboard = KeyboardType.Number) }
                (formError ?: setup.error)?.let { msg ->
                    item { Text(msg, fontSize = 14.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                item {
                    Button(
                        onClick = {
                            val ssh = sshPort.trim().toIntOrNull()
                            val https = httpsPort.trim().toIntOrNull()
                            formError = when {
                                host.isBlank() -> "Enter the machine's host name or IP address."
                                user.isBlank() -> "Enter a username."
                                ssh == null || ssh !in 1..65535 -> "SSH port must be a number from 1 to 65535."
                                https == null || https !in 1024..65535 -> "The runner's HTTPS port must be between 1024 and 65535."
                                usePassword && password.isEmpty() -> "Enter the SSH password."
                                !usePassword && privateKey.isBlank() -> "Paste the private key."
                                else -> null
                            }
                            if (formError == null) {
                                actions.startRemoteSetup(
                                    SetupForm(
                                        name = name.trim(), host = host.trim(), sshPort = ssh!!, user = user.trim(),
                                        auth = if (usePassword) SshAuth.Password(password) else SshAuth.Key(privateKey, passphrase.ifEmpty { null }),
                                        httpsPort = https!!,
                                    ),
                                )
                                password = ""; privateKey = ""; passphrase = "" // gone from the form as soon as setup starts
                            }
                        },
                        shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) { Text("Connect and set up") }
                }
            } else {
                items(setup.log.size) { i ->
                    Text(setup.log[i], fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (setup.running) item { CircularProgressIndicator(Modifier.padding(top = 8.dp), strokeWidth = 2.dp) }
                if (setup.finished) {
                    item {
                        Text(
                            if (setup.warning == null) "Done. The machine is ready: choose it when you start a new thread." else setup.warning,
                            fontSize = 14.sp, lineHeight = 21.sp,
                        )
                    }
                    item { Button(onClick = actions::closeRemoteSetup, shape = Rounded, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Done") } }
                }
            }
        }
    }

    setup.hostKeyPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { actions.answerHostKey(false) },
            title = { Text("Is this the right server?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${prompt.host} identified itself with this ${prompt.algorithm} key. Compare it with the fingerprint in your provider's console or `ssh-keygen -lf` on the server before continuing.", fontSize = 14.sp, lineHeight = 20.sp)
                    Text(prompt.fingerprint, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = { TextButton(onClick = { actions.answerHostKey(true) }) { Text("Trust and continue") } },
            dismissButton = { TextButton(onClick = { actions.answerHostKey(false) }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth(), singleLine = true, shape = Rounded,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    )
}
