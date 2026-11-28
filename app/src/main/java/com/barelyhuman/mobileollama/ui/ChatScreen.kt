package com.barelyhuman.mobileollama.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barelyhuman.mobileollama.data.ChatMessage

@Composable
fun ChatScreen(state: UiState, vm: AppViewModel) {
    BackHandler(onBack = vm::closeChat)
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val streaming = state.streamingReply != null
    val shown = state.messages + listOfNotNull(state.streamingReply?.let { ChatMessage("assistant", it.ifEmpty { "…" }) })

    LaunchedEffect(shown.size, state.streamingReply?.length) {
        if (shown.isNotEmpty()) listState.scrollToItem(shown.lastIndex)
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
            contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(shown) { Message(it) }
            state.error?.let { err ->
                item { Text(err, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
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
            if (streaming) {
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
private fun Message(msg: ChatMessage) {
    val isUser = msg.role == "user"
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
        SectionLabel(if (isUser) "You" else "Model")
        Surface(
            shape = Rounded,
            color = if (isUser) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.padding(top = 6.dp),
        ) {
            Text(msg.content, Modifier.padding(14.dp), fontSize = 16.sp, lineHeight = 24.sp)
        }
    }
}
