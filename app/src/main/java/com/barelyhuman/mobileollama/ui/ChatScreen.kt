package com.barelyhuman.mobileollama.ui

import androidx.activity.compose.BackHandler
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
fun ChatScreen(state: UiState, vm: AppViewModel) {
    BackHandler(onBack = vm::closeChat)
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    val lastLength = (state.items.lastOrNull() as? ChatItem.Assistant)?.text?.length
    LaunchedEffect(state.items.size, lastLength, state.pendingApproval) {
        if (state.items.isNotEmpty()) listState.scrollToItem(state.items.lastIndex)
    }

    Column(Modifier.fillMaxSize()) {
        Header(state.selectedModel.orEmpty(), state.backend.name) {
            Text(
                "Back",
                Modifier.clickable(onClick = vm::closeChat).padding(8.dp),
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (state.items.isEmpty()) {
                item {
                    Text(
                        "Ask the agent to work on files in its workspace: create, read, search or edit. It will ask before changing anything.",
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(state.items, key = { it.id }) { item ->
                when (item) {
                    is ChatItem.User -> Bubble("You", item.text, alignEnd = true)
                    is ChatItem.Assistant -> Bubble("Agent", item.text, alignEnd = false)
                    is ChatItem.ToolCall -> ToolCard(item)
                }
            }
            state.error?.let { err ->
                item { Text(err, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        state.pendingApproval?.let { ApprovalBar(it, onAllow = { vm.respond(true) }, onDeny = { vm.respond(false) }) }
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
                OutlinedButton(onClick = vm::stop, shape = Rounded, modifier = Modifier.height(52.dp)) { Text("Stop") }
            } else {
                Button(
                    onClick = { vm.send(input); input = "" },
                    enabled = input.isNotBlank(),
                    shape = Rounded,
                    modifier = Modifier.height(52.dp),
                ) { Text("Send") }
            }
        }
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
            Text(text, Modifier.padding(14.dp), fontSize = 16.sp, lineHeight = 24.sp)
        }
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
            if (expanded && item.output != null) {
                Spacer(Modifier.height(8.dp))
                Text(item.output, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace)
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
