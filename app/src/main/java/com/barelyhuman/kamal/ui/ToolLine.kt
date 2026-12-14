package com.barelyhuman.kamal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.barelyhuman.kamal.assistant.ChatItem
import com.barelyhuman.kamal.assistant.ChatRow
import com.barelyhuman.kamal.assistant.ToolStatus

/** The tool calls in a reply, one muted line each: what was used and with what. A failed call says so in words. */
@Composable
fun ToolLines(group: ChatRow.ToolGroup) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        group.calls.forEach { ToolLine(it) }
    }
}

@Composable
private fun ToolLine(call: ChatItem.ToolCall) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (call.status == ToolStatus.Error) {
            Icon(Icons.Rounded.Close, contentDescription = null, tint = MaterialTheme.kamal.destructive, modifier = Modifier.size(14.dp))
        }
        val state = when (call.status) {
            ToolStatus.Running -> "working…"
            ToolStatus.Error -> "failed"
            ToolStatus.Done -> ""
        }
        val summary = call.summary.takeIf { it.isNotBlank() }?.let { "($it)" }.orEmpty()
        Text(
            listOf("${call.name}$summary", state).filter { it.isNotEmpty() }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}
