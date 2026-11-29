package com.barelyhuman.mobileollama.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barelyhuman.mobileollama.agent.thread.ThreadMeta
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val timeFormat = DateTimeFormatter.ofPattern("MMM d, HH:mm").withZone(ZoneId.systemDefault())

@Composable
fun ThreadListScreen(state: UiState, actions: AppActions) {
    var confirmDelete by remember { mutableStateOf<ThreadMeta?>(null) }

    Column(Modifier.fillMaxSize()) {
        Header("Threads", state.settings.baseUrl.substringAfter("://")) {
            IconButton(onClick = actions::openSettings) {
                Icon(Icons.Default.Settings, contentDescription = "Settings")
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.needsKey) {
                item {
                    Surface(
                        shape = Rounded,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Add your Ollama API key to get started.", fontSize = 15.sp, lineHeight = 22.sp)
                            OutlinedButton(onClick = actions::openSettings, shape = Rounded) { Text("Open settings") }
                        }
                    }
                }
            }
            item {
                Button(
                    onClick = actions::newThread,
                    shape = Rounded,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("New thread") }
            }
            state.error?.let { err ->
                item { Text(err, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (state.threads.isEmpty()) {
                item {
                    Text(
                        "No threads yet. Each thread keeps its own conversation, notes and files.",
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                item { Spacer(Modifier.height(4.dp)); SectionLabel("Recent") }
                items(state.threads, key = { it.id }) { thread ->
                    Surface(
                        onClick = { actions.openThread(thread.id) },
                        shape = Rounded,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(start = 20.dp, top = 14.dp, bottom = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(thread.title, fontSize = 16.sp, maxLines = 1)
                                Text(
                                    "${thread.model} · ${timeFormat.format(Instant.ofEpochMilli(thread.updatedAt))}",
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                "Delete",
                                Modifier.clickable { confirmDelete = thread }.padding(12.dp),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    confirmDelete?.let { thread ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete thread?") },
            text = { Text("\"${thread.title}\" will be removed with its messages, notes and files.") },
            confirmButton = { TextButton(onClick = { actions.deleteThread(thread.id); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }

    if (state.modelPickerOpen) {
        AlertDialog(
            onDismissRequest = actions::dismissModelPicker,
            title = { Text("Choose a model") },
            text = {
                when {
                    state.loadingModels -> CircularProgressIndicator(strokeWidth = 2.dp)
                    state.models.isEmpty() -> Text(state.error ?: "No models found.")
                    else -> LazyColumn(Modifier.height(320.dp)) {
                        items(state.models, key = { it.name }) { m ->
                            Text(m.name, Modifier.fillMaxWidth().clickable { actions.createThread(m.name) }.padding(vertical = 12.dp), fontSize = 16.sp)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = actions::dismissModelPicker) { Text("Cancel") } },
        )
    }
}
