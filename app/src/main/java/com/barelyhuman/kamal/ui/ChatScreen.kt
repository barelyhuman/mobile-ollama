package com.barelyhuman.kamal.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.barelyhuman.kamal.assistant.ChatItem
import com.barelyhuman.kamal.assistant.ChatRow
import com.barelyhuman.kamal.assistant.groupItems

private const val EMPTY_CHAT = "Ask anything. Everything runs on this phone, and it can keep notes about you that stay with this thread."
private const val EMPTY_NOTES = "Nothing saved yet. Kamal saves short facts here when you ask it to remember something."

@Composable
fun ChatScreen(state: UiState, actions: AppActions) {
    val chat = state.chat ?: return
    BackHandler(onBack = actions::closeChat)
    var input by rememberSaveable { mutableStateOf("") }
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var showNotes by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var pickingModel by rememberSaveable { mutableStateOf(false) }
    // Declared after the screen's own handler, so back closes an overlay before it closes the chat.
    BackHandler(enabled = showNotes) { showNotes = false }
    BackHandler(enabled = pickingModel) { pickingModel = false }
    val listState = rememberLazyListState()
    // Rebuilt only when the items change, not on every recomposition of a streaming chat.
    val rows = remember(chat.items) { groupItems(chat.items) }
    // §7: an empty chat starts with the composer focused (and so expanded).
    val composerFocus = remember { FocusRequester() }
    LaunchedEffect(chat.threadId) { if (chat.items.isEmpty()) runCatching { composerFocus.requestFocus() } }

    // The list is bottom-anchored (reverseLayout): index 0 is the newest row, so a row that grows stays pinned to
    // the bottom edge and a long reply never grows off-screen. What is left is following new rows.
    val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 2 } }
    val newestKey: Any = if (state.error != null) ERROR_KEY else rows.lastOrNull()?.id ?: EMPTY_KEY
    // Whether the person was at the bottom when the newest row appeared (read before the new layout shifts anything).
    val wasAtBottom = remember(newestKey) { atBottom }
    val forceBottom = remember { booleanArrayOf(false) }
    LaunchedEffect(newestKey) {
        if (wasAtBottom || forceBottom[0]) listState.scrollToItem(0)
        forceBottom[0] = false
    }
    LaunchedEffect(chat.threadId) { listState.scrollToItem(0) }
    val scope = rememberCoroutineScope()

    val subtitle = buildString {
        val phase = chat.phase
        if (state.running) {
            // The step first, then the model: the step is what changes.
            append(phase?.label() ?: "Replying")
            append(" · ")
            append(modelLabel(chat.model))
        } else {
            append(modelLabel(chat.model))
            chat.speed?.let { append(" · $it") }
        }
    }
    // Spoken without the changing number, so TalkBack announces a step once, not on every speed update.
    val spoken = if (state.running) "${chat.phase?.spoken() ?: "Replying"}, ${modelLabel(chat.model)}" else subtitle

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            ChatHeader(chat.title, subtitle, spoken, onBack = actions::closeChat, optionsOpen = menuOpen, onOptions = { menuOpen = true }) {
                ChatOptionsMenu(
                    expanded = menuOpen,
                    onDismiss = { menuOpen = false },
                    hasNotes = chat.notes.isNotBlank(),
                    onNotes = { showNotes = true },
                    onRename = { renaming = true },
                    onDelete = { confirmDelete = true },
                )
            }
            if (renaming) {
                RenameField(
                    current = chat.title,
                    onSave = { actions.renameThread(chat.threadId, it); renaming = false },
                    onCancel = { renaming = false },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (chat.items.isEmpty() && state.error == null) {
                    Text(
                        EMPTY_CHAT, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp),
                    )
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize().testTag("messages"),
                        state = listState,
                        reverseLayout = true,
                        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        // Newest first: the error row, then the rows from the end of the conversation backwards.
                        state.error?.let { err -> item(key = ERROR_KEY) { ErrorRow(err) } }
                        items(rows.asReversed(), key = { it.id }) { row ->
                            when (row) {
                                is ChatRow.ToolGroup -> ToolLines(row)
                                is ChatRow.Message -> when (val item = row.item) {
                                    is ChatItem.User -> Bubble(item.text, mine = true)
                                    is ChatItem.Assistant -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (item.reasoning.isNotBlank()) ThoughtChip(item)
                                        if (item.text.isNotBlank()) Bubble(item.text, mine = false)
                                        if (chat.truncated && !state.running && item.id == chat.items.lastOrNull()?.id) {
                                            CutOffLine(onContinue = { forceBottom[0] = true; actions.continueReply() })
                                        }
                                    }
                                    is ChatItem.ToolCall -> ToolLines(ChatRow.ToolGroup(listOf(item))) // groupItems never does this
                                }
                            }
                        }
                    }
                }
                JumpToLatest(
                    visible = !atBottom,
                    onClick = { scope.launch { listState.animateScrollToItem(0) } },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
                )
            }
            Composer(
                value = input,
                onValueChange = { input = it },
                onSend = { forceBottom[0] = true; actions.send(input); input = "" },
                onStop = actions::stop,
                running = state.running,
                locked = false,
                model = modelLabel(chat.model),
                onModelClick = { pickingModel = true },
                think = chat.think,
                onThinkChange = actions::setThink,
                modifier = Modifier.focusRequester(composerFocus),
            )
        }

        if (menuOpen) {
            // Dims without darkening, over everything including the header; the menu itself is a popup above it.
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.kamal.scrimWash)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { menuOpen = false },
            )
        }

        if (showNotes) NotesSheet(chat.notes, onClear = actions::clearNotes, onDismiss = { showNotes = false })

        ModelSheet(
            visible = pickingModel,
            models = state.installed,
            current = chat.model,
            onPick = { actions.chooseThreadModel(it); pickingModel = false },
            onGetMore = { pickingModel = false; actions.openModels() },
            onDismiss = { pickingModel = false },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = MaterialTheme.kamal.raised,
            shape = RoundedCornerShape(28.dp),
            title = { Text("Delete thread?", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    "\"${chat.title}\" will be removed with its messages and notes.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { confirmDelete = false; actions.deleteOpenThread() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.kamal.destructive),
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDelete = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                ) { Text("Cancel") }
            },
        )
    }
}

/** §6.1 chat header: back, title over "{model} · {workspace}", and the options button that anchors [menu]. */
@Composable
private fun ChatHeader(
    title: String, subtitle: String, spoken: String, onBack: () -> Unit, optionsOpen: Boolean, onOptions: () -> Unit,
    menu: @Composable () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val flip = if (LocalLayoutDirection.current == LayoutDirection.Rtl) Modifier.graphicsLayer { scaleX = -1f } else Modifier
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Rounded.ChevronLeft, contentDescription = "Back", tint = ink, modifier = Modifier.size(24.dp).then(flip))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.size(1.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), // digits of equal width: the speed does not jiggle
                color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                // Polite, and only the spoken text changes on a new step (not on every tok/s update).
                modifier = Modifier.semantics { contentDescription = spoken; liveRegion = LiveRegionMode.Polite },
            )
        }
        Box {
            IconButton(
                onClick = onOptions,
                modifier = Modifier.size(44.dp),
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = if (optionsOpen) MaterialTheme.kamal.fill else androidx.compose.ui.graphics.Color.Transparent,
                ),
            ) {
                Icon(Icons.Rounded.MoreHoriz, contentDescription = "Thread options", tint = if (optionsOpen) ink else muted, modifier = Modifier.size(22.dp))
            }
            menu()
        }
    }
}

private const val ERROR_KEY = "error"
private const val EMPTY_KEY = "empty"

/** Takes the list back to the newest message. 40dp circle, 48dp touch target, faded in and out. */
@Composable
internal fun JumpToLatest(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(visible = visible, enter = fadeIn(tween(150)), exit = fadeOut(tween(150)), modifier = modifier) {
        Box(
            Modifier.size(48.dp).clickable(onClickLabel = null, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = "Jump to latest" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(40.dp)
                    .background(MaterialTheme.kamal.raised, CircleShape)
                    .border(1.dp, MaterialTheme.kamal.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** §7 error row: a Close glyph and the message in ink. No red text, no red background. */
@Composable
private fun ErrorRow(message: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        Icon(Icons.Rounded.Close, contentDescription = null, tint = MaterialTheme.kamal.destructive, modifier = Modifier.padding(top = 1.dp).size(16.dp))
        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onBackground)
    }
}

/** The thread's notes as an in-composition sheet (§6.11, §6.10 look): no window of its own, like the model sheet. */
@Composable
private fun NotesSheet(notes: String, onClear: () -> Unit, onDismiss: () -> Unit) {
    Box(
        // Tap gestures, not clickable: clickable would merge the sheet's text into one actionable node for TalkBack.
        Modifier.fillMaxSize().background(MaterialTheme.kamal.scrimDark).pointerInput(Unit) { detectTapGestures { onDismiss() } },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.kamal.raised, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .pointerInput(Unit) { detectTapGestures { } } // taps inside stay inside
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 24.dp),
        ) {
            Box(
                Modifier.align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp)).background(MaterialTheme.kamal.fillStrong),
            )
            Text(
                "Notes", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
            )
            Box(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                if (notes.isBlank()) {
                    Text(EMPTY_NOTES, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    SelectionContainer {
                        Text(notes, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                if (notes.isNotBlank()) {
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier.heightIn(min = 44.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.kamal.destructive),
                    ) { Text("Clear") }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 44.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                ) { Text("Close") }
            }
        }
    }
}
