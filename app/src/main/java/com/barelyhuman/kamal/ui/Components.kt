package com.barelyhuman.kamal.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The shape other screens still use for cards, buttons and fields; now soft instead of square. */
val Rounded: Shape = RoundedCornerShape(14.dp)

/** A held thread row and text fields: 16dp. */
val RowShape: Shape = RoundedCornerShape(16.dp)

/** A chat bubble. Mine has the 6dp tail at the bottom end; the other side is a plain 20dp round. */
fun bubbleShape(mine: Boolean): Shape =
    if (mine) RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp) else RoundedCornerShape(20.dp)

@Composable
fun Header(title: String, subtitle: String? = null, onTitleClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 28.dp, bottom = 12.dp)) {
        Column(
            Modifier.align(Alignment.CenterStart).padding(end = 96.dp)
                .let { if (onTitleClick != null) it.clickable(onClick = onTitleClick) else it },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                if (onTitleClick != null) {
                    Icon(
                        Icons.Rounded.Edit, contentDescription = "Rename thread",
                        modifier = Modifier.padding(start = 8.dp).size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.align(Alignment.CenterEnd)) { trailing() }
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier = modifier,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * One row of a menu: 48dp tall, 14dp inset, a fill highlight with 14dp corners while pressed, start-aligned label
 * in the menu-item type, and an optional muted [trailing] word ("Saved"). Destructive items use the destructive colour.
 */
@Composable
fun KamalMenuItem(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, destructive: Boolean = false, trailing: String? = null,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
            .clickable(interactionSource = source, indication = androidx.compose.material3.ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text, modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
            color = if (destructive) MaterialTheme.kamal.destructive else MaterialTheme.colorScheme.onBackground,
        )
        if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Renames a thread in place: a text box with Save and Cancel, shown where the name is (a thread's row, or under a
 * chat's header). It is not a dialog on purpose: a text field inside a dialog window never finished measuring in
 * the UI tests at ordinary phone widths (360 and 411 dp), even with the stock Material dialog, and an inline editor
 * has no window of its own to get wrong. A blank name cannot be saved, and the name is cut to 80 characters.
 */
@Composable
fun RenameField(current: String, onSave: (String) -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf(current) }
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val save = { if (text.isNotBlank()) onSave(text.take(MAX_TITLE)) }
    val ink = MaterialTheme.colorScheme.onBackground
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(modifier) {
        BasicTextField(
            value = text, onValueChange = { text = it }, // not rewritten while typing: the name is tidied when saved
            singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = ink),
            cursorBrush = SolidColor(ink),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RowShape).background(MaterialTheme.kamal.fill)
                .let { if (focused) it.border(BorderStroke(2.dp, ink), RowShape) else it }
                .onFocusChanged { focused = it.isFocused }.focusRequester(focus).testTag("rename-field"),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save() }),
            decorationBox = { inner ->
                Box(Modifier.heightIn(min = 52.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) Text("Thread name", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    inner()
                }
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            val colors = ButtonDefaults.textButtonColors(contentColor = ink, disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onCancel, colors = colors) { Text("Cancel") }
            TextButton(onClick = { save() }, enabled = text.isNotBlank(), colors = colors) { Text("Save") }
        }
    }
}
