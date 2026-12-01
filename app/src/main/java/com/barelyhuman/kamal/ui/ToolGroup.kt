package com.barelyhuman.kamal.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.barelyhuman.kamal.agent.ChatItem
import com.barelyhuman.kamal.agent.ChatRow
import com.barelyhuman.kamal.agent.ToolStatus

/** Light mode draws a 1dp hairline ring on raised cards; dark draws nothing (DESIGN.md 1.7). */
@Composable
internal fun isLightSurface(): Boolean = MaterialTheme.colorScheme.background.luminance() > 0.5f

/**
 * A run of tool calls. A chip ("Read 2 files · edited 1") that opens into a card of its calls. A group with a call
 * running is an open card headed "Working…", and folds back to the chip when done unless the person opened it.
 */
@Composable
fun ToolGroup(group: ChatRow.ToolGroup) {
    val k = MaterialTheme.kamal
    var openByUser by rememberSaveable(group.id) { mutableStateOf(false) }
    val running = group.running > 0
    val showCard = running || openByUser
    val summary = toolSummary(group.calls)
    val fill by animateColorAsState(if (showCard) k.raised else k.chip, tween(200), label = "toolFill")
    val radius by animateDpAsState(if (showCard) 20.dp else 18.dp, tween(200), label = "toolRadius")
    val shape = RoundedCornerShape(radius)

    Box(Modifier.fillMaxWidth().animateContentSize(tween(200))) {
        if (showCard) {
            Column(
                Modifier.fillMaxWidth().clip(shape).background(fill)
                    .let { if (isLightSurface()) it.border(BorderStroke(1.dp, k.hairline), shape) else it }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 28.dp).minimumInteractiveComponentSize()
                        .clickable(role = Role.Button) { openByUser = false }
                        .semantics { stateDescription = "Expanded"; contentDescription = "Tool calls: ${if (running) "Working" else summary}" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (running) "Working…" else summary, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Rounded.ExpandLess, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(k.chip))
                group.calls.forEach { ToolCallRow(it) }
            }
        } else {
            Row(
                Modifier.align(Alignment.CenterStart).minimumInteractiveComponentSize()
                    .clip(shape).background(fill)
                    .clickable(role = Role.Button) { openByUser = true }
                    .semantics(mergeDescendants = true) {
                        stateDescription = "Collapsed"
                        contentDescription = "Tool calls: $summary"
                    }
                    .heightIn(min = 36.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusIcon(if (group.failed > 0) ToolStatus.Error else ToolStatus.Done, 14.dp)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Icon(
                    Icons.Rounded.ChevronRight, null,
                    Modifier.size(14.dp).flipForRtl(),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Modifier.flipForRtl(): Modifier =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl) graphicsLayer { scaleX = -1f } else this

@Composable
private fun StatusIcon(status: ToolStatus, size: androidx.compose.ui.unit.Dp) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (status) {
        ToolStatus.Running -> CircularProgressIndicator(Modifier.size(size), color = muted, strokeWidth = 2.dp)
        ToolStatus.Done -> Icon(Icons.Rounded.Check, null, Modifier.size(size), tint = muted)
        ToolStatus.Error -> Icon(Icons.Rounded.Close, null, Modifier.size(size), tint = MaterialTheme.kamal.destructive)
    }
}

/** One call inside the open card. Tap to show what it returned. */
@Composable
fun ToolCallRow(call: ChatItem.ToolCall) {
    val k = MaterialTheme.kamal
    var open by rememberSaveable(call.id) { mutableStateOf(false) }
    val output = call.output
    val tappable = output != null
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp).let {
                if (tappable) it.clickable(role = Role.Button) { open = !open }
                    .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                else it
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { StatusIcon(call.status, 16.dp) }
            Text(
                describeTool(call), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Text(
                if (call.status == ToolStatus.Error) "failed" else "",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open && output != null) {
            SelectionContainer {
                Text(
                    output, style = KamalType.codeBlock, color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).clip(RoundedCornerShape(14.dp)).background(k.inset)
                        .heightIn(max = 18.dp * 20 + 20.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }
}
