package com.barelyhuman.kamal.models

/**
 * What a .gguf file is for. Hugging Face repositories mix real models with files that cannot chat on their own, and
 * downloading the wrong one wastes gigabytes (and the file then fails to load).
 */
enum class FileKind {
    /** A model that can be loaded and chatted with. */
    Model,
    /** The vision add-on (`mmproj`) of a multimodal model. Not usable alone. */
    Projector,
    /** A speed-up helper for another model (multi-token prediction, draft models). Not usable alone. */
    Helper,
    /** One shard of a model split over several files (`-00001-of-00003.gguf`). Needs all shards, which the app does not handle yet. */
    SplitPart;

    val isChatModel: Boolean get() = this == Model
}

private val SPLIT = Regex("""-(\d{5})-of-(\d{5})\.gguf$""", RegexOption.IGNORE_CASE)
private val HELPER_FOLDERS = setOf("mtp", "dflash", "draft", "drafter", "eagle", "speculative")
private val HELPER_PREFIXES = listOf("mtp-", "mtp_", "dflash-", "dflash_", "eagle-", "draft-")

/** (index, count) for a split shard such as `model-00002-of-00003.gguf`, else null. */
fun splitPart(fileName: String): Pair<Int, Int>? =
    SPLIT.find(fileName)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

/** Classifies a repository path (`MTP/mtp-x.gguf`) or a bare file name. */
fun fileKind(path: String): FileKind {
    val name = path.substringAfterLast('/')
    val lower = name.lowercase()
    val folders = path.lowercase().substringBeforeLast('/', "").split('/')
    return when {
        "mmproj" in lower -> FileKind.Projector
        HELPER_PREFIXES.any { lower.startsWith(it) } || folders.any { it in HELPER_FOLDERS } -> FileKind.Helper
        splitPart(name) != null -> FileKind.SplitPart
        else -> FileKind.Model
    }
}
