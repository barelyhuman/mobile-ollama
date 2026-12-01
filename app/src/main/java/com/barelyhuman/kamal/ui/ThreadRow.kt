package com.barelyhuman.kamal.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * One thread: title, a status word, and a dot slot that is always 7dp wide, so a status change never moves the title.
 *
 * The row is one merged accessibility node. Rename and Delete custom actions are supplied by the [SwipeRevealRow] around it.
 * [dimmed] only stops the row taking taps (the screen's scrim already dims it); nothing is drawn at reduced alpha.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ThreadRow(
    title: String,
    stateText: String,
    stateDescription: String?,
    attention: Boolean,
    held: Boolean,
    dimmed: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    menu: @Composable () -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    val rowActions = LocalRowActions.current
    Box(modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (held) MaterialTheme.kamal.fill else Color.Transparent)
                .combinedClickable(
                    enabled = !dimmed,
                    onLongClickLabel = "Options",
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    },
                    onClick = onClick,
                )
                .semantics(mergeDescendants = true) {
                    if (rowActions.isNotEmpty()) customActions = rowActions
                }
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stateText,
                if (stateDescription != null) Modifier.semantics { contentDescription = "Status: $stateDescription" } else Modifier,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            AttentionDotSlot(attention)
        }
        menu()
    }
}

/** Always 7dp: red when the person is needed, transparent otherwise, so nothing next to it moves. */
@Composable
private fun AttentionDotSlot(visible: Boolean) {
    Box(
        Modifier
            .size(7.dp)
            .background(if (visible) MaterialTheme.kamal.attention else Color.Transparent, CircleShape)
            .clearAndSetSemantics { if (visible) testTag = "attention-dot" },
    )
}
