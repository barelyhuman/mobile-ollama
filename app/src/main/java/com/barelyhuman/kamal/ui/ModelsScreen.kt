package com.barelyhuman.kamal.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.barelyhuman.kamal.models.Fit
import com.barelyhuman.kamal.models.FileKind
import com.barelyhuman.kamal.models.splitPart
import com.barelyhuman.kamal.models.HfFile
import com.barelyhuman.kamal.models.HfModel
import com.barelyhuman.kamal.models.ModelStore
import com.barelyhuman.kamal.models.Recommended
import com.barelyhuman.kamal.models.fitFor
import com.barelyhuman.kamal.models.QUANT_GLOSSARY
import com.barelyhuman.kamal.models.quantInfo
import com.barelyhuman.kamal.models.quantLabel
import com.barelyhuman.kamal.models.speedNote
import com.barelyhuman.kamal.models.recommendedFor

/** Downloaded models, and a search of Hugging Face for more. Opening a repository lists its GGUF files. */
@Composable
fun ModelsScreen(state: UiState, actions: AppActions) {
    val m = state.models
    BackHandler { if (m.repo != null) actions.closeRepo() else actions.closeModels() }
    Column(Modifier.fillMaxSize()) {
        Header(if (m.repo != null) m.repo else "Models", if (m.repo != null) "Pick a file to download" else null)
        state.error?.let {
            Text(it, Modifier.padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
        }
        if (m.repo != null) RepoFiles(state, actions) else Browse(state, actions)
    }
}

@Composable
private fun Browse(state: UiState, actions: AppActions) {
    val m = state.models
    var query by rememberSaveable { mutableStateOf(m.query) }
    val recommended = remember(state.totalRamBytes) { recommendedFor(state.totalRamBytes) }
    val recommendedNames = remember(recommended) { recommended.map { ModelStore.localName(it.repoId, it.path) }.toSet() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 48.dp)) {
        item { SectionLabel("Recommended for this phone", Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
        items(recommended, key = { "rec:" + it.repoId + "/" + it.path }) { pick -> RecommendedRow(pick, state, actions) }
        item { SectionLabel("On this phone", Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
        if (state.installed.isEmpty()) {
            item { Muted("Nothing downloaded yet.") }
        }
        items(state.installed, key = { "i:" + it.fileName }) { model ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(modelLabel(model.fileName), style = MaterialTheme.typography.titleSmall)
                    val note = listOfNotNull(
                        humanSize(model.sizeBytes), quantShort(quantLabel(model.fileName)),
                        if (model.kind.isChatModel) speedNote(model.sizeBytes) else "not a chat model, can be deleted",
                    ).joinToString(" · ")
                    Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { actions.deleteModel(model.fileName) }) {
                    Text("Delete", color = MaterialTheme.kamal.destructive)
                }
            }
        }
        // Downloads that are not part of an open repository (still running after it was closed, or failed).
        // (The suggested models show theirs in their own rows above.)
        items(m.downloads.values.filter { it.fileName !in recommendedNames }, key = { "d:" + it.fileName }) { d -> DownloadRow(d, actions) }

        val unfinished = state.partials.filter { it.fileName !in m.downloads }
        if (unfinished.isNotEmpty()) {
            item { SectionLabel("Unfinished downloads", Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
            items(unfinished, key = { "p:" + it.fileName }) { partial ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(modelLabel(partial.fileName), style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${humanSize(partial.sizeBytes) ?: "0 MB"} saved · open the model on Hugging Face and tap Download to continue",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { actions.deletePartial(partial.fileName) }) { Text("Delete", color = MaterialTheme.kamal.destructive) }
                }
            }
        }

        item { SectionLabel("Find more on Hugging Face", Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) }
        item { QuantHelp() }
        item {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text("Search GGUF models") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { actions.searchModels(query) }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            )
        }
        if (m.searching) item { Muted("Searching…") }
        m.searchError?.let { err -> item { Muted(err) } }
        items(m.results, key = { "r:" + it.id }) { repo -> RepoRow(repo) { actions.openRepo(repo.id) } }
        if (!m.searching && m.searchError == null && m.results.isEmpty()) item { Muted("No results.") }
    }
}

/** A suggested model: name, size and whether it fits, then Download, its progress, or "Downloaded". */
@Composable
private fun RecommendedRow(pick: Recommended, state: UiState, actions: AppActions) {
    val local = ModelStore.localName(pick.repoId, pick.path)
    val installed = state.installed.any { it.fileName == local }
    val download = state.models.downloads[local]
    val fit = fitFor(pick.sizeBytes, state.totalRamBytes)
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(pick.label, style = MaterialTheme.typography.titleSmall)
        val note = listOfNotNull(
            humanSize(pick.sizeBytes),
            speedNote(pick.sizeBytes),
            if (state.totalRamBytes > 0) when (fit) {
                Fit.Good -> "fits this phone"
                Fit.Tight -> "may be slow or run out of memory"
                Fit.TooBig -> "too big for this phone"
            } else null,
        ).joinToString(" · ")
        Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when {
            download != null -> DownloadRow(download, actions)
            installed -> Text("Downloaded", style = MaterialTheme.typography.labelLarge)
            else -> TextButton(onClick = { actions.downloadRecommended(pick) }) { Text("Download") }
        }
    }
}

@Composable
private fun RepoRow(repo: HfModel, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(repo.id, style = MaterialTheme.typography.titleSmall)
        Text("${compact(repo.downloads)} downloads · ${compact(repo.likes)} likes", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RepoFiles(state: UiState, actions: AppActions) {
    val m = state.models
    val repo = m.repo ?: return
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 48.dp)) {
        item { QuantHelp() }
        if (m.filesLoading) item { Muted("Loading files…") }
        m.filesError?.let { err -> item { Muted(err) } }
        if (!m.filesLoading && m.filesError == null && m.files.isEmpty()) item { Muted("This repository has no GGUF files.") }
        items(m.files, key = { it.path }) { file -> FileRow(repo, file, state, actions) }
    }
}

@Composable
private fun FileRow(repo: String, file: HfFile, state: UiState, actions: AppActions) {
    val local = ModelStore.localName(repo, file.path)
    val installed = state.installed.any { it.fileName == local }
    val download = state.models.downloads[local]
    val kind = file.kind
    val fit = fitFor(file.sizeBytes, state.totalRamBytes)
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(file.name, style = MaterialTheme.typography.titleSmall)
        val note = listOfNotNull(
            humanSize(file.sizeBytes), speedNote(file.sizeBytes),
            when (kind) {
                FileKind.Projector -> "vision add-on, not a chat model"
                FileKind.Helper -> "speed-up helper, not a chat model"
                FileKind.SplitPart -> splitPart(file.name)?.let { (i, n) -> "part $i of $n: models split over several files are not supported yet" }
                FileKind.Model -> when (fit) {
                    Fit.Good -> "fits this phone"
                    Fit.Tight -> "may be slow or run out of memory"
                    Fit.TooBig -> "too big for this phone"
                }
            },
        ).joinToString(" · ")
        Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // What the label in the name means ("4-bit, medium · the usual pick: close to full quality").
        if (kind.isChatModel) quantInfo(file.quant)?.let { info ->
            Text(info.short, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            download != null -> DownloadRow(download, actions)
            installed -> Text("Downloaded", style = MaterialTheme.typography.labelLarge)
            kind.isChatModel -> TextButton(onClick = { actions.download(repo, file) }) { Text(if (fit == Fit.TooBig) "Download anyway" else "Download") }
        }
    }
}

@Composable
private fun DownloadRow(d: DownloadState, actions: AppActions) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (d.error != null) {
            Text("${d.label}: ${d.error}", style = MaterialTheme.typography.bodySmall)
            Row {
                if (d.file != null) TextButton(onClick = { actions.retryDownload(d.fileName) }) { Text("Retry") }
                TextButton(onClick = { actions.dismissDownloadError(d.fileName) }) { Text("Dismiss") }
            }
        } else {
            val size = if (d.total > 0) " · ${humanSize(d.bytes) ?: "0 MB"} of ${humanSize(d.total)}" else ""
            Text("${d.label} · ${(d.progress * 100).toInt()}%$size", style = MaterialTheme.typography.labelLarge)
            LinearProgressIndicator(progress = { d.progress }, modifier = Modifier.fillMaxWidth())
            d.note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            TextButton(onClick = { actions.cancelDownload(d.fileName) }) { Text("Cancel") }
        }
    }
}

/** "Q4_K_M: 4-bit, medium": the label and what it is, short enough for a size line. */
private fun quantShort(label: String?): String? {
    val info = quantInfo(label) ?: return label
    return "$label: ${info.short.substringBefore(" · ")}"
}

/** "What do Q4_K_M, IQ4_XS… mean?": a button that opens the key to the labels in file names. */
@Composable
private fun QuantHelp() {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp)) {
        Text("What do Q4_K_M, IQ4_XS… mean?")
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            containerColor = MaterialTheme.kamal.raised,
            shape = RoundedCornerShape(28.dp),
            title = { Text("Reading a model's file name", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "A model comes in several files of different sizes. The letters and numbers at the end of the name say how much it was compressed.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    for ((part, meaning) in QUANT_GLOSSARY) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(part, style = MaterialTheme.typography.titleSmall)
                            Text(meaning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { open = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                ) { Text("Got it") }
            },
        )
    }
}

@Composable
private fun Muted(text: String) {
    Text(text, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun compact(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(java.util.Locale.US, n / 1_000_000.0)
    n >= 1_000 -> "%.1fk".format(java.util.Locale.US, n / 1_000.0)
    else -> n.toString()
}
