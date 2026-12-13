package com.barelyhuman.kamal.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.barelyhuman.kamal.assistant.ChatItem

/** How long the model thought, e.g. "Thought for 12s". No time known: just "Thought". */
fun thoughtLabel(thoughtMs: Long?): String {
    if (thoughtMs == null || thoughtMs < 0) return "Thought"
    val s = ((thoughtMs + 500) / 1000).coerceAtLeast(1)
    return if (s < 60) "Thought for ${s}s" else "Thought for ${s / 60}m ${s % 60}s"
}

/** The last few lines of reasoning, for the live card. */
internal fun lastLines(text: String, count: Int = 6): String =
    text.lines().filter { it.isNotBlank() }.takeLast(count).joinToString("\n") { it.trim() }

/**
 * The model's reasoning above its answer. While it is still thinking: an open card, "Thinking…", with the last few
 * lines. After: a collapsed chip, "Thought for 12s", that opens a scrollable, selectable block. [item] needs reasoning.
 */
@Composable
fun ThoughtChip(item: ChatItem.Assistant, modifier: Modifier = Modifier) {
    val k = MaterialTheme.kamal
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val label = MaterialTheme.typography.labelMedium
    if (item.thinking) {
        val tail = remember(item.reasoning) { lastLines(item.reasoning) }
        Column(
            modifier.fillMaxWidth().testTag("thought-live")
                .clip(RoundedCornerShape(14.dp)).background(k.raised)
                .border(BorderStroke(1.dp, k.hairline), RoundedCornerShape(14.dp))
                .animateContentSize(tween(200))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Thinking…", style = label, color = MaterialTheme.colorScheme.onBackground)
            Text(tail, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 6)
        }
        return
    }
    var open by rememberSaveable(item.id) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().animateContentSize(tween(200)), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(20.dp)).background(k.chip)
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .clickable(role = Role.Button) { open = !open }
                .padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(thoughtLabel(item.thoughtMs), style = label, color = muted)
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = muted, modifier = Modifier.size(16.dp).rotate(if (open) 180f else 0f))
        }
        if (open) {
            SelectionContainer {
                Text(
                    item.reasoning.trim(), style = MaterialTheme.typography.bodySmall, color = muted,
                    modifier = Modifier.testTag("thought-text").fillMaxWidth().heightIn(max = 240.dp)
                        .clip(RoundedCornerShape(14.dp)).background(k.inset)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/** Under a reply that stopped at the reply limit: says so, and offers to carry on. */
@Composable
fun CutOffLine(onContinue: () -> Unit, modifier: Modifier = Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.testTag("cut-off"), verticalAlignment = Alignment.CenterVertically) {
        Text("Cut off at the reply limit · ", style = MaterialTheme.typography.bodySmall, color = muted)
        Box(
            Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onContinue).padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("Continue", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground)
        }
    }
}
