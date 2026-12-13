package com.barelyhuman.kamal.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp

/** Floating message composer, DESIGN.md 6.9. */
@Composable
fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    running: Boolean,
    locked: Boolean,
    model: String,
    onModelClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Whether the next reply thinks first. The pill shows only when [onThinkChange] is given. */
    think: Boolean = false,
    onThinkChange: ((Boolean) -> Unit)? = null,
) {
    val colors = MaterialTheme.kamal
    val ink = MaterialTheme.colorScheme.onBackground
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var focused by remember { mutableStateOf(false) }
    val expanded = focused || value.isNotEmpty()
    val shape = RoundedCornerShape(28.dp)
    val focusRequester = remember { FocusRequester() }
    val canSend = value.isNotBlank() && !locked
    val keyboard = LocalSoftwareKeyboardController.current
    // Focus alone is not enough: if the keyboard was dismissed (back, or a pause while an approval was waiting) the
    // field still has focus, and requestFocus() on a focused field does nothing. So every tap asks for the keyboard too.
    val openKeyboard = { focusRequester.requestFocus(); keyboard?.show(); Unit }
    // A locked composer keeps focus (see readOnly below); remember it so it can be put back if something stole it.
    var focusedBeforeLock by remember { mutableStateOf(false) }
    LaunchedEffect(locked) {
        if (locked) focusedBeforeLock = focused
        else if (focusedBeforeLock) {
            focusedBeforeLock = false
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    val trailing: @Composable () -> Unit = {
        if (running) {
            Box(
                Modifier
                    .heightIn(min = 44.dp)
                    .background(colors.fillStrong, RoundedCornerShape(22.dp))
                    .clickable(role = Role.Button, onClick = onStop)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Stop", style = MaterialTheme.typography.labelMedium, color = ink)
            }
        } else {
            Box(
                Modifier
                    .size(44.dp)
                    .background(if (canSend) ink else colors.fillStrong, CircleShape)
                    .semantics { contentDescription = "Send" }
                    .clickable(enabled = canSend, role = Role.Button, onClick = onSend),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.ArrowUpward,
                    contentDescription = null,
                    tint = if (canSend) MaterialTheme.colorScheme.background else muted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }

    Column(
        modifier
            .testTag("composer")
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
            .imePadding()
            .padding(start = 12.dp, end = 12.dp, bottom = 20.dp)
            .fillMaxWidth()
            .alpha(if (locked) 0.6f else 1f)
            .background(colors.fill, shape)
            .then(if (expanded) Modifier.border(BorderStroke(2.dp, ink), shape) else Modifier)
            .animateContentSize(tween(200))
            // The whole rounded box opens the keyboard, not just the 44dp text row: the edges, the gap beside the model
            // chip and the padding all looked like part of the box but did nothing. The chip and Send button sit on top
            // and take their own taps first.
            .clickable(enabled = !locked, indication = null, interactionSource = remember { MutableInteractionSource() }) { openKeyboard() }
            .then(
                if (expanded) Modifier.padding(start = 18.dp, top = 14.dp, end = 8.dp, bottom = 8.dp)
                else Modifier.padding(start = 18.dp, top = 6.dp, end = 6.dp, bottom = 6.dp),
            ),
    ) {
        val field: @Composable (Modifier) -> Unit = { m ->
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                // readOnly, not disabled: a disabled field drops focus and hides the keyboard, and after an approval
                // (which locks the composer) it never came back, so the message box would not open the keyboard again.
                readOnly = locked,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = ink),
                cursorBrush = SolidColor(ink),
                maxLines = 6,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = m.testTag("composer-field").focusRequester(focusRequester).onFocusChanged { focused = it.isFocused },
                decorationBox = { inner ->
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp)
                            .clickable(enabled = !locked, indication = null, interactionSource = null) { openKeyboard() },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty()) {
                            Text("Message", style = MaterialTheme.typography.bodyMedium, color = muted)
                        }
                        inner()
                    }
                },
            )
        }
        // One stable slot for the field so focus survives the collapsed/expanded switch.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            field(Modifier.weight(1f))
            if (!expanded) trailing()
        }
        if (expanded) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier
                            .weight(1f, fill = false)
                            .heightIn(min = 40.dp)
                            .background(MaterialTheme.colorScheme.background, RoundedCornerShape(20.dp))
                            .semantics { contentDescription = "Choose model, now $model" }
                            .clickable(enabled = !locked, role = Role.Button, onClick = onModelClick)
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            model,
                            Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = ink,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        Icon(Icons.Rounded.ExpandMore, null, tint = muted, modifier = Modifier.size(14.dp))
                    }
                    if (onThinkChange != null) {
                        Box(
                            Modifier
                                .heightIn(min = 40.dp)
                                .background(if (think) ink else MaterialTheme.colorScheme.background, RoundedCornerShape(20.dp))
                                .semantics { stateDescription = if (think) "On" else "Off" }
                                .clickable(enabled = !locked, role = Role.Switch) { onThinkChange(!think) }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "Think",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (think) MaterialTheme.colorScheme.background else muted,
                                maxLines = 1,
                            )
                        }
                    }
                }
                trailing()
            }
        }
    }
}
