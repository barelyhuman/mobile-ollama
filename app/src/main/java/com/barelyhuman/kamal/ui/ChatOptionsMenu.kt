package com.barelyhuman.kamal.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/**
 * The chat's options (§6.11): Notes, Rename, Delete. Place it inside the options button's Box so it opens under it.
 * The caller draws the `scrimWash` behind it. Each item closes the menu and then runs its action.
 */
@Composable
fun ChatOptionsMenu(
    expanded: Boolean, onDismiss: () -> Unit, hasNotes: Boolean,
    onNotes: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit,
) {
    val dark = MaterialTheme.kamal == DarkKamalColors
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.width(200.dp).padding(horizontal = 6.dp),
        offset = DpOffset(0.dp, 4.dp),
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.kamal.raised,
        tonalElevation = 0.dp,
        shadowElevation = if (dark) 0.dp else 8.dp,
        border = if (dark) BorderStroke(1.dp, MaterialTheme.kamal.hairline) else null,
    ) {
        KamalMenuItem("Notes", onClick = { onDismiss(); onNotes() }, trailing = if (hasNotes) "Saved" else null)
        KamalMenuItem("Rename", onClick = { onDismiss(); onRename() })
        KamalMenuItem("Delete", onClick = { onDismiss(); onDelete() }, destructive = true)
    }
}
