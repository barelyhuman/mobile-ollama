package com.barelyhuman.kamal.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Rename/Delete as accessibility actions, supplied by [SwipeRevealRow] to the [ThreadRow] inside it. */
internal val LocalRowActions = compositionLocalOf<List<CustomAccessibilityAction>> { emptyList() }

private val RevealWidth = 190.dp
private const val FlingVelocity = 800f // px/s

/**
 * Drag the face left to reveal Rename and Delete underneath (anchors 0 and -190dp). A fling or a drag past half opens;
 * tapping the open face closes it. Swipe right does nothing. The face also carries Rename/Delete as accessibility
 * custom actions, so the gesture always has an alternative.
 */
@Composable
fun SwipeRevealRow(
    revealed: Boolean,
    onRevealedChange: (Boolean) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    content: @Composable () -> Unit,
) {
    val maxPx = with(LocalDensity.current) { RevealWidth.toPx() }
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val target = if (revealed) -maxPx else 0f
    LaunchedEffect(target) { offset.animateTo(target, tween(200)) }
    val drag = rememberDraggableState { delta ->
        scope.launch { offset.snapTo((offset.value + delta).coerceIn(-maxPx, 0f)) }
    }
    val colors = MaterialTheme.kamal

    Box(Modifier.fillMaxWidth().clipToBounds()) {
        if (revealed || offset.value < 0f) {
            Row(
                Modifier.matchParentSize().padding(end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SwipePill("Rename", colors.fillHigh, MaterialTheme.colorScheme.onBackground) {
                    onRevealedChange(false)
                    onRename()
                }
                SwipePill("Delete", colors.destructiveContainer, colors.onDestructiveContainer) {
                    onRevealedChange(false)
                    onDelete()
                }
            }
        }
        Box(
            Modifier
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .background(MaterialTheme.colorScheme.background)
                .draggable(
                    state = drag,
                    orientation = Orientation.Horizontal,
                    onDragStopped = { velocity ->
                        val open = when {
                            velocity < -FlingVelocity -> true
                            velocity > FlingVelocity -> false
                            else -> offset.value < -maxPx / 2
                        }
                        onRevealedChange(open)
                        offset.animateTo(if (open) -maxPx else 0f, tween(200))
                    },
                )
        ) {
            // A merged row node does not absorb actions set above it, so ThreadRow reads them from here.
            CompositionLocalProvider(LocalRowActions provides listOf(
                CustomAccessibilityAction("Rename") { onRename(); true },
                CustomAccessibilityAction("Delete") { onDelete(); true },
            )) { content() }
            if (revealed) {
                // Swallows the tap so the row underneath does not open; it closes the actions instead.
                Box(
                    Modifier.matchParentSize().clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onRevealedChange(false) },
                )
            }
        }
    }
}

@Composable
private fun SwipePill(label: String, container: Color, content: Color, onClick: () -> Unit) {
    // The touch target is the full row height; the visible pill is 40dp inside it.
    Box(
        Modifier.fillMaxHeight().heightIn(min = 48.dp).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(container).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = content)
        }
    }
}
