package com.barelyhuman.kamal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.barelyhuman.kamal.models.LocalModel
import java.util.Locale

internal fun humanSize(bytes: Long?): String? {
    if (bytes == null || bytes <= 0) return null
    val gb = bytes / 1_000_000_000.0
    if (gb >= 1) return if (gb >= 10) "${gb.toLong()} GB" else String.format(Locale.US, "%.1f GB", gb)
    val mb = bytes / 1_000_000.0
    if (mb >= 1) return "${mb.toLong()} MB"
    return "${bytes / 1000} KB"
}

/** In-composition model picker, DESIGN.md 6.10. Not a window: scrim plus bottom-anchored surface. */
@Composable
fun ModelSheet(
    visible: Boolean,
    models: List<LocalModel>,
    current: String?,
    onPick: (String) -> Unit,
    onGetMore: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val colors = MaterialTheme.kamal
    val ink = MaterialTheme.colorScheme.onBackground
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(colors.scrimDark).clickable(onClick = onDismiss))
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .background(colors.raised, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .clickable(enabled = false, onClick = {})
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 24.dp),
        ) {
            Box(
                Modifier.align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp)
                    .background(colors.fillStrong, RoundedCornerShape(2.dp)),
            )
            Text(
                "Model",
                style = MaterialTheme.typography.titleLarge,
                color = ink,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
            )
            Text(
                "Used for your next messages in this thread.",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            )
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onGetMore).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { Text("Get more models", style = MaterialTheme.typography.labelLarge, color = ink) }
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                when {
                    models.none { it.kind.isChatModel } -> Text(
                        "No chat models on this phone yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                        modifier = Modifier.padding(12.dp),
                    )
                    else -> models.filter { it.kind.isChatModel }.forEach { m ->
                        val isCurrent = m.fileName == current
                        val note = listOfNotNull(humanSize(m.sizeBytes), if (isCurrent) "current" else null)
                            .joinToString(" · ")
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .background(if (isCurrent) colors.fill else colors.raised, RoundedCornerShape(20.dp))
                                .semantics { selected = isCurrent }
                                .clickable(role = Role.Button) { onPick(m.fileName) }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(modelLabel(m.fileName), style = MaterialTheme.typography.titleSmall, color = ink)
                                if (note.isNotEmpty()) {
                                    Text(
                                        note,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = muted,
                                        modifier = Modifier.padding(top = 1.dp),
                                    )
                                }
                            }
                            Box(Modifier.size(20.dp)) {
                                if (isCurrent) {
                                    Icon(Icons.Rounded.Check, "Current model", tint = ink, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** "owner__repo__file-Q4_K_M.gguf" is stored that way on disk; people see "file-Q4_K_M". */
fun modelLabel(fileName: String): String = fileName.removeSuffix(".gguf").substringAfterLast("__").ifBlank { fileName }
