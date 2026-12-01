package com.barelyhuman.kamal.ui

import androidx.activity.compose.BackHandler
import com.barelyhuman.kamal.agent.ChatItem
import com.barelyhuman.kamal.agent.ChatRow
import com.barelyhuman.kamal.agent.groupItems
import com.barelyhuman.kamal.agent.ToolStatus
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ChatScreen(state: UiState, actions: AppActions) {
    val chat = state.chat ?: return
    BackHandler(onBack = actions::closeChat)
    var input by rememberSaveable { mutableStateOf("") }
    var showNotes by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val lastLength = (chat.items.lastOrNull() as? ChatItem.Assistant)?.text?.length
    LaunchedEffect(chat.items.size, lastLength, state.pendingApproval) {
        if (chat.items.isNotEmpty()) listState.scrollToItem(chat.items.lastIndex)
    }

    Column(Modifier.fillMaxSize()) {
        Header(chat.title, "${chat.model} · ${chat.workspaceLabel}" + if (state.settings.alwaysAllow) " · always allow" else "", onTitleClick = { renaming = true }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (chat.notes.isBlank()) "Notes" else "Notes ●",
                    Modifier.clickable { showNotes = true }.padding(10.dp),
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Back",
                    Modifier.clickable(onClick = actions::closeChat).padding(10.dp),
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (renaming) {
            RenameField(
                current = chat.title,
                onSave = { actions.renameThread(chat.threadId, it); renaming = false },
                onCancel = { renaming = false },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (chat.items.isEmpty()) {
                item {
                    Text(
                        "Ask the agent to work on files in this thread's workspace: create, read, search or edit. It will ask before changing anything, and it can keep notes that stay with this thread.",
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(groupItems(chat.items), key = { it.id }) { row ->
                when (row) {
                    is ChatRow.ToolGroup -> ToolGroupRow(row)
                    is ChatRow.Message -> when (val item = row.item) {
                        is ChatItem.User -> Bubble("You", item.text, alignEnd = true)
                        is ChatItem.Assistant -> Bubble("Agent", item.text, alignEnd = false)
                        is ChatItem.ToolCall -> ToolCard(item)
                    }
                }
            }
            state.error?.let { err ->
                item { Text(err, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.onBackground)
        state.pendingApproval?.let { ApprovalBar(it, onAllow = { actions.respond(true) }, onDeny = { actions.respond(false) }) }
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                shape = Rounded,
                placeholder = { Text("Message") },
                maxLines = 5,
            )
            if (state.running) {
                OutlinedButton(onClick = actions::stop, shape = Rounded, modifier = Modifier.height(52.dp)) { Text("Stop") }
            } else {
                Button(
                    onClick = { actions.send(input); input = "" },
                    enabled = input.isNotBlank(),
                    shape = Rounded,
                    modifier = Modifier.height(52.dp),
                ) { Text("Send") }
            }
        }
    }

    if (showNotes) {
        AlertDialog(
            onDismissRequest = { showNotes = false },
            title = { Text("Thread notes") },
            text = {
                Text(
                    chat.notes.ifBlank { "Nothing saved yet. The agent saves short facts here when you ask it to remember something." },
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
            },
            confirmButton = { TextButton(onClick = { showNotes = false }) { Text("Close") } },
            dismissButton = if (chat.notes.isBlank()) null else ({ TextButton(onClick = { actions.clearNotes() }) { Text("Clear") } }),
        )
    }
}

@Composable
private fun Bubble(label: String, text: String, alignEnd: Boolean) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start) {
        SectionLabel(label)
        Surface(
            shape = Rounded,
            color = if (alignEnd) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.padding(top = 6.dp),
        ) {
            SelectionContainer { Text(text, Modifier.padding(14.dp), fontSize = 16.sp, lineHeight = 24.sp) }
        }
    }
}

/** A run of tool calls as one quiet line; tap to open the individual calls. Open while one is waiting on you. */
@Composable
private fun ToolGroupRow(group: ChatRow.ToolGroup) {
    var open by rememberSaveable(group.id) { mutableStateOf(false) }
    val last = group.calls.last()
    val n = group.calls.size
    val label = buildString {
        append(if (open) "▾ " else "▸ ")
        append(if (n == 1) last.name else "$n tool calls")
        if (!open && group.running > 0) append(" · running ${last.name}…")
        if (group.failed > 0) append(" · ${group.failed} failed")
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
            color = if (group.failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp),
        )
        if (open) group.calls.forEach { ToolCard(it) }
    }
}

@Composable
private fun ToolCard(item: ChatItem.ToolCall) {
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    val glyph = when (item.status) {
        ToolStatus.Running -> "…"
        ToolStatus.Done -> "✓"
        ToolStatus.Error -> "✕"
    }
    Surface(
        onClick = { expanded = !expanded },
        shape = Rounded,
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(glyph, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                Text(item.name, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
            }
            if (item.summary.isNotEmpty()) {
                Text(
                    item.summary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val output = item.output
            if (expanded && output != null) {
                Spacer(Modifier.height(8.dp))
                SelectionContainer { Text(output, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}

@Composable
private fun ApprovalBar(pending: PendingApproval, onAllow: () -> Unit, onDeny: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel("Allow ${pending.toolName}?")
        Surface(
            shape = Rounded,
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(pending.preview, Modifier.padding(12.dp), fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace, maxLines = 12)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onDeny, shape = Rounded, modifier = Modifier.weight(1f).height(48.dp)) { Text("Deny") }
            Button(onClick = onAllow, shape = Rounded, modifier = Modifier.weight(1f).height(48.dp)) { Text("Allow") }
        }
    }
}
