package com.barelyhuman.mobileollama.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Rounded = RoundedCornerShape(8.dp)

@Composable
fun Header(
    title: String,
    subtitle: String? = null,
    onTitleClick: (() -> Unit)? = null,
    onSubtitleClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    Column {
        Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
            Column(Modifier.align(Alignment.CenterStart).padding(end = 96.dp)) {
                // The title and the subtitle are separate tap targets: rename and change model.
                Row(
                    Modifier.let { if (onTitleClick != null) it.clickable(onClick = onTitleClick) else it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                    if (onTitleClick != null) {
                        Icon(
                            Icons.Default.Edit, contentDescription = "Rename thread",
                            modifier = Modifier.padding(start = 8.dp).size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                subtitle?.let {
                    Text(
                        it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        modifier = Modifier.let { m -> if (onSubtitleClick != null) m.clickable(onClickLabel = "Change model", onClick = onSubtitleClick) else m },
                    )
                }
            }
            Box(Modifier.align(Alignment.CenterEnd)) { trailing() }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier = modifier,
        fontSize = 12.sp,
        letterSpacing = 1.2.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
    val focus = remember { FocusRequester() }
    val save = { if (text.isNotBlank()) onSave(text.take(MAX_TITLE)) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(modifier) {
        OutlinedTextField(
            value = text, onValueChange = { text = it }, // not rewritten while typing: the name is tidied when saved
            singleLine = true, shape = Rounded, placeholder = { Text("Thread name") },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("rename-field"),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save() }),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onCancel) { Text("Cancel") }
            TextButton(onClick = { save() }, enabled = text.isNotBlank()) { Text("Save") }
        }
    }
}
