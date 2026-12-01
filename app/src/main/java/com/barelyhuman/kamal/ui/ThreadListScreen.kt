package com.barelyhuman.kamal.ui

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
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barelyhuman.kamal.agent.thread.DEVICE_WORKSPACE
import com.barelyhuman.kamal.agent.thread.REMOTE_PREFIX
import com.barelyhuman.kamal.agent.thread.ThreadMeta
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val timeFormat = DateTimeFormatter.ofPattern("MMM d, HH:mm").withZone(ZoneId.systemDefault())

@Composable
fun ThreadListScreen(state: UiState, actions: AppActions) {
    var confirmDelete by remember { mutableStateOf<ThreadMeta?>(null) }
    var renaming by remember { mutableStateOf<ThreadMeta?>(null) }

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
            state.crash?.let { report ->
                item {
                    Surface(
                        shape = Rounded, color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface), modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("The app closed unexpectedly last time.", fontSize = 15.sp)
                            Text("Press and hold the text below to copy it, and send it with what you were doing.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            androidx.compose.foundation.text.selection.SelectionContainer {
                                Text(report.take(1_800), fontSize = 11.sp, lineHeight = 15.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = actions::shareLog, shape = Rounded) { Text("Share log") }
                                OutlinedButton(onClick = actions::dismissCrash, shape = Rounded) { Text("Dismiss") }
                            }
                        }
                    }
                }
            }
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
                    if (renaming?.id == thread.id) {
                        Surface(
                            shape = Rounded, color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface), modifier = Modifier.fillMaxWidth(),
                        ) {
                            RenameField(
                                current = thread.title,
                                onSave = { actions.renameThread(thread.id, it); renaming = null },
                                onCancel = { renaming = null },
                                modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                            )
                        }
                    } else Surface(
                        onClick = { actions.openThread(thread.id) },
                        shape = Rounded,
                        color = MaterialTheme.colorScheme.surface,
                        // A thread waiting for the person stands out without relying on colour.
                        // Same 1dp hairline as every other card, only darker, so the row never changes height.
                        border = BorderStroke(
                            1.dp,
                            if (state.threadStatus[thread.id].needsAttention()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(start = 20.dp, top = 14.dp, bottom = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(thread.title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                state.threadStatus[thread.id]?.let { StatusTag(it) }
                                Text(
                                    listOfNotNull(thread.model, workspaceName(state, thread), timeFormat.format(Instant.ofEpochMilli(thread.updatedAt))).joinToString(" · "),
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                "Rename",
                                Modifier.clickable { renaming = thread }.padding(12.dp),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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

    if (state.workspacePickerOpen) {
        AlertDialog(
            onDismissRequest = actions::dismissWorkspacePicker,
            title = { Text("Where should it work?") },
            text = {
                Column {
                    Text(
                        "This phone",
                        Modifier.fillMaxWidth().clickable { actions.chooseWorkspace(DEVICE_WORKSPACE) }.padding(vertical = 12.dp),
                        fontSize = 16.sp,
                    )
                    Text("Files only. No shell.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    state.environments.forEach { env ->
                        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline)
                        Text(
                            env.name,
                            Modifier.fillMaxWidth().clickable { actions.chooseWorkspace("$REMOTE_PREFIX${env.id}") }.padding(vertical = 12.dp),
                            fontSize = 16.sp,
                        )
                        Text("Files and a shell on your machine.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = actions::dismissWorkspacePicker) { Text("Cancel") } },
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

/** Shown next to a thread that lives on a machine; empty for threads on the phone. */
private fun workspaceName(state: UiState, thread: ThreadMeta): String? =
    if (thread.workspace == DEVICE_WORKSPACE) null
    else state.environments.firstOrNull { "$REMOTE_PREFIX${it.id}" == thread.workspace }?.name ?: "removed machine"

private fun ThreadStatus?.needsAttention() = this == ThreadStatus.NeedsApproval || this == ThreadStatus.NewReply

/** Text, not just a colour or a dot, so the state is clear to everyone and to a screen reader. */
@Composable
private fun StatusTag(status: ThreadStatus) {
    val label = when (status) {
        ThreadStatus.NeedsApproval -> "Needs your approval"
        ThreadStatus.Running -> "Running…"
        ThreadStatus.NewReply -> "New reply"
        ThreadStatus.Failed -> "Last run failed"
        ThreadStatus.Stopped -> "Stopped"
        ThreadStatus.Interrupted -> "Interrupted"
    }
    Text(
        "● $label",
        Modifier.padding(top = 2.dp).semantics { contentDescription = "Status: $label" },
        fontSize = 13.sp,
        fontWeight = if (status.needsAttention()) FontWeight.SemiBold else FontWeight.Normal,
        // Grey unless it needs the person, so the title stays the loudest thing in the row.
        color = if (status.needsAttention()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}
