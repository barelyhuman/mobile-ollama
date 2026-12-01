package com.barelyhuman.kamal.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Docked above the composer while the agent waits for a yes or no. Monochrome: the preview's -/+ carry the meaning. */
@Composable
fun ApprovalCard(pending: PendingApproval, onAllow: () -> Unit, onDeny: () -> Unit) {
    val k = MaterialTheme.kamal
    val ink = MaterialTheme.colorScheme.onBackground
    val shape = RoundedCornerShape(28.dp)
    Column(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
            .clip(shape).background(k.raised)
            .let { if (isLightSurface()) it.border(BorderStroke(1.dp, k.hairline), shape) else it }
            .padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 14.dp)
            .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = "Approval needed: ${pending.toolName}" },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(k.attention))
            Spacer(Modifier.width(8.dp))
            Text("Allow ${pending.toolName}?", style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(10.dp))
        // 12 lines of the 18sp line height, then it scrolls.
        Text(
            pending.preview, style = KamalType.codeBlock, color = ink, maxLines = 12,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(k.inset)
                .heightIn(max = 18.dp * 12 + 20.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Deny", k.fill, ink, onDeny, Modifier.weight(1f))
            Pill("Allow", ink, MaterialTheme.colorScheme.background, onAllow, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Pill(label: String, container: Color, content: Color, onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(container).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = MaterialTheme.typography.labelLarge, color = content) }
}
