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
import androidx.compose.material.icons.rounded.Download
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
import com.barelyhuman.kamal.assistant.thread.ThreadMeta
import com.barelyhuman.kamal.models.ModelStore
import com.barelyhuman.kamal.models.recommendedFor
import com.barelyhuman.kamal.models.speedNote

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
                IconButton(onClick = actions::openModels, modifier = Modifier.size(44.dp)) {
                    Icon(
                        Icons.Rounded.Download, contentDescription = "Models",
                        modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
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
                if (state.installed.none { it.kind.isChatModel }) {
                    item(key = "start") { StartWithBanner(state, actions) }
                }
                if (state.legacyMachines.isNotEmpty()) {
                    item(key = "legacy") {
                        Banner {
                            Text("Earlier versions of Kamal set up cloud machines that may still be running and billing you:", style = MaterialTheme.typography.labelLarge)
                            state.legacyMachines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                            Text(
                                "This version cannot delete them. Remove them in the DigitalOcean or boxd dashboard.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            PillButton("Dismiss", actions::dismissLegacyNotice)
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
                                if (state.installed.isEmpty()) "Download a model to get started. Tap the download icon above." else "No threads yet. Tap + to start one.",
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
                                    stateDescription = stateDescription(thread, status),
                                    attention = status == ThreadStatus.NewReply,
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
                    "\"${thread.title}\" will be removed with its messages and notes.",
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

/** No chat model yet: suggests the best one for this phone, with a one-tap download. */
@Composable
private fun StartWithBanner(state: UiState, actions: AppActions) {
    val pick = remember(state.totalRamBytes) { recommendedFor(state.totalRamBytes).first() }
    val download = state.models.downloads[ModelStore.localName(pick.repoId, pick.path)]
    Banner {
        Text("Start with ${pick.label} · ${humanSize(pick.sizeBytes)}", style = MaterialTheme.typography.labelLarge)
        speedNote(pick.sizeBytes)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (download != null && download.error == null) {
            Text("Downloading · ${(download.progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.LinearProgressIndicator(progress = { download.progress }, modifier = Modifier.fillMaxWidth())
        } else {
            download?.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PillButton("Download") {
                    if (download != null) actions.dismissDownloadError(download.fileName)
                    actions.downloadRecommended(pick)
                }
                TextButton(onClick = actions::openModels, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground)) {
                    Text("More models")
                }
            }
        }
    }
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

/** Spelled out for a screen reader, with where the thread lives (the row itself no longer shows the machine). */
private fun stateDescription(thread: ThreadMeta, status: ThreadStatus?): String = when (status) {
    ThreadStatus.NewReply -> "New reply"
    ThreadStatus.Running -> "Running"
    ThreadStatus.Failed -> "Last reply failed"
    ThreadStatus.Stopped -> "Stopped"
    ThreadStatus.Interrupted -> "Interrupted"
    null -> "Updated ${spokenAge(thread.updatedAt)}"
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
