package com.barelyhuman.mobileollama.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ConnectScreen(state: UiState, vm: AppViewModel) {
    var reveal by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Header(state.backend.name, state.backend.baseUrl)
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionLabel("API key")
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = state.apiKey,
                    onValueChange = vm::setApiKey,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = Rounded,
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
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = vm::connect,
                    enabled = !state.loadingModels,
                    shape = Rounded,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    if (state.loadingModels) {
                        CircularProgressIndicator(Modifier.height(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Connect")
                    }
                }
                state.error?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(it, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (state.models.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(20.dp))
                    SectionLabel("Models")
                }
                items(state.models, key = { it.name }) { model ->
                    Surface(
                        onClick = { vm.openChat(model.name) },
                        shape = Rounded,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(model.name, Modifier.padding(horizontal = 20.dp, vertical = 16.dp), fontSize = 16.sp)
                    }
                }
            }
        }
    }
}
