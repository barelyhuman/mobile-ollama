package com.barelyhuman.kamal.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.barelyhuman.kamal.agent.thread.DEVICE_WORKSPACE
import com.barelyhuman.kamal.agent.thread.REMOTE_PREFIX
import com.barelyhuman.kamal.agent.thread.ThreadMeta

@Composable
fun ThreadListScreen(state: UiState, actions: AppActions) {
    var confirmDelete by remember { mutableStateOf<ThreadMeta?>(null) }
    var renaming by remember { mutableStateOf<ThreadMeta?>(null) }
    // Only one row is ever revealed (swipe) or held (long-press menu).
    var revealedId by remember { mutableStateOf<String?>(null) }
    var heldId by remember { mutableStateOf<String?>(null) }
    val haptic = LocalHapticFeedback.current
    val colors = MaterialTheme.kamal

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Header("Threads") {
                IconButton(onClick = actions::openSettings, modifier = Modifier.size(44.dp)) {
                    Icon(
                        Icons.Rounded.Settings, contentDescription = "Settings",
                        modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 4.dp, bottom = 104.dp)) {
                state.crash?.let { report ->
                    item(key = "crash") {
                        Banner {
                            Text("The app closed unexpectedly last time.", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "Press and hold the text below to copy it, and send it with what you were doing.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SelectionContainer {
                                Text(
                                    report.take(1_800), style = KamalType.codeBlock,
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.inset)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PillButton("Share log", actions::shareLog)
                                PillButton("Dismiss", actions::dismissCrash)
                            }
                        }
                    }
                }
                if (state.needsKey) {
                    item(key = "needs-key") {
                        Banner {
                            Text("Add your Ollama API key to get started.", style = MaterialTheme.typography.bodyMedium)
                            PillButton("Open settings", actions::openSettings)
                        }
                    }
                }
                state.error?.let { err ->
                    item(key = "error") {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.destructive)
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onBackground)
                        }
                    }
                }
                if (state.threads.isEmpty()) {
                    item(key = "empty") {
                        Box(Modifier.fillMaxWidth().heightIn(min = 240.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "No threads yet. Tap + to start one.",
                                Modifier.widthIn(max = 280.dp).padding(horizontal = 24.dp, vertical = 48.dp),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(state.threads, key = { it.id }) { thread ->
                        if (renaming?.id == thread.id) {
                            RenameField(
                                current = thread.title,
                                onSave = { actions.renameThread(thread.id, it); renaming = null },
                                onCancel = { renaming = null },
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                            )
                        } else {
                            val status = state.threadStatus[thread.id]
                            SwipeRevealRow(
                                revealed = revealedId == thread.id,
                                onRevealedChange = { open ->
                                    if (open) { revealedId = thread.id; heldId = null } else if (revealedId == thread.id) revealedId = null
                                },
                                onRename = { revealedId = null; renaming = thread },
                                onDelete = { revealedId = null; confirmDelete = thread },
                            ) {
                                ThreadRow(
                                    title = thread.title,
                                    stateText = threadStateText(status, thread.updatedAt),
                                    stateDescription = stateDescription(state, thread, status),
                                    attention = status == ThreadStatus.NeedsApproval || status == ThreadStatus.NewReply,
                                    held = heldId == thread.id,
                                    dimmed = heldId != null && heldId != thread.id,
                                    onClick = {
                                        if (heldId != null) heldId = null
                                        else if (revealedId != null) revealedId = null
                                        else actions.openThread(thread.id)
                                    },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        revealedId = null
                                        heldId = thread.id
                                    },
                                    menu = {
                                        ThreadMenu(
                                            expanded = heldId == thread.id,
                                            onDismiss = { if (heldId == thread.id) heldId = null },
                                            onRename = { heldId = null; renaming = thread },
                                            onDelete = { heldId = null; confirmDelete = thread },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // The wash sits over the floating button while a menu is open, so it dims with everything else.
        Box(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 20.dp, bottom = 28.dp)) {
            NewThreadFab(onClick = { heldId = null; revealedId = null; actions.newThread() })
            if (heldId != null) {
                Box(Modifier.size(60.dp).clip(RoundedCornerShape(20.dp)).background(colors.scrimWash))
            }
        }
    }

    confirmDelete?.let { thread ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = colors.raised,
            shape = RoundedCornerShape(28.dp),
            title = { Text("Delete thread?", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    "\"${thread.title}\" will be removed with its messages, notes and files.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { actions.deleteThread(thread.id); confirmDelete = null },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.destructive),
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDelete = null },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                ) { Text("Cancel") }
            },
        )
    }

    if (state.workspacePickerOpen) {
        ChoiceOverlay(title = "Where should it work?", onDismiss = actions::dismissWorkspacePicker) {
            ChoiceRow("This phone", "Files only. No shell.") { actions.chooseWorkspace(DEVICE_WORKSPACE) }
            state.environments.forEach { env ->
                ChoiceRow(env.name, "Files and a shell on your machine.") { actions.chooseWorkspace("$REMOTE_PREFIX${env.id}") }
            }
        }
    }

    if (state.modelPickerOpen) {
        ChoiceOverlay(title = "Choose a model", onDismiss = actions::dismissModelPicker) {
            when {
                state.loadingModels -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                state.models.isEmpty() -> Text(
                    state.error ?: "No models found.", Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(state.models, key = { it.name }) { m -> ChoiceRow(m.name, null) { actions.createThread(m.name) } }
                }
            }
        }
    }
}

private fun isDark(background: androidx.compose.ui.graphics.Color) = background.red + background.green + background.blue < 1.5f

@Composable
private fun ThreadMenu(expanded: Boolean, onDismiss: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    val dark = isDark(MaterialTheme.colorScheme.background)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = DpOffset(24.dp, 0.dp),
        modifier = Modifier.widthIn(min = 200.dp, max = 200.dp),
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.kamal.raised,
        tonalElevation = 0.dp,
        shadowElevation = if (dark) 0.dp else 8.dp,
        border = if (dark) BorderStroke(1.dp, MaterialTheme.kamal.hairline) else null,
    ) {
        Column(Modifier.padding(6.dp)) {
            KamalMenuItem("Rename", onRename)
            KamalMenuItem("Delete", onDelete, destructive = true)
        }
    }
}

@Composable
private fun Banner(content: @Composable () -> Unit) {
    val colors = MaterialTheme.kamal
    val shape = RoundedCornerShape(20.dp)
    val light = !isDark(MaterialTheme.colorScheme.background)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)
            .clip(shape).background(colors.raised)
            .let { if (light) it.border(1.dp, colors.hairline, shape) else it }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

/** Secondary button: fill + ink, pill, 48dp tall. */
@Composable
private fun PillButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.kamal.fill)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground) }
}

/** A rounded sheet from the bottom edge, drawn inside the screen (not a window), over a dark scrim. */
@Composable
private fun ChoiceOverlay(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val colors = MaterialTheme.kamal
    Box(
        Modifier.fillMaxSize().background(colors.scrimDark)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(colors.raised)
                // Swallow taps so only the scrim dismisses.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                .padding(start = 12.dp, end = 12.dp, top = 12.dp).navigationBarsPadding().padding(bottom = 24.dp),
        ) {
            Box(
                Modifier.align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp)).background(colors.fillStrong),
            )
            Text(
                title, Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
                style = MaterialTheme.typography.titleLarge,
            )
            content()
            TextButton(
                onClick = onDismiss, modifier = Modifier.align(Alignment.End),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
            ) { Text("Cancel") }
        }
    }
}

@Composable
private fun ChoiceRow(title: String, note: String?, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        note?.let {
            Text(it, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Spelled out for a screen reader, with where the thread lives (the row itself no longer shows the machine). */
private fun stateDescription(state: UiState, thread: ThreadMeta, status: ThreadStatus?): String {
    val spoken = when (status) {
        ThreadStatus.NeedsApproval -> "Needs your approval"
        ThreadStatus.NewReply -> "New reply"
        ThreadStatus.Running -> "Running"
        ThreadStatus.Failed -> "Last run failed"
        ThreadStatus.Stopped -> "Stopped"
        ThreadStatus.Interrupted -> "Interrupted"
        null -> "Updated ${spokenAge(thread.updatedAt)}"
    }
    val machine = if (thread.workspace == DEVICE_WORKSPACE) null
    else state.environments.firstOrNull { "$REMOTE_PREFIX${it.id}" == thread.workspace }?.name ?: "removed machine"
    return if (machine == null) spoken else "$spoken. On $machine"
}

private fun spokenAge(updatedAt: Long): String {
    val minutes = ((System.currentTimeMillis() - updatedAt) / 60_000).coerceAtLeast(0)
    fun unit(n: Long, name: String) = "$n $name${if (n == 1L) "" else "s"} ago"
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> unit(minutes, "minute")
        minutes < 60 * 24 -> unit(minutes / 60, "hour")
        minutes < 60 * 24 * 14 -> unit(minutes / (60 * 24), "day")
        else -> "a while ago"
    }
}
