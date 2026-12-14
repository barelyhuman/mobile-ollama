package com.barelyhuman.kamal.models

import java.io.File

/** A model file on the phone. */
data class LocalModel(val fileName: String, val sizeBytes: Long) {
    val displayName: String get() = fileName.removeSuffix(".gguf")

    /** Downloads are stored as `owner__repo__file.gguf`; the kind comes from the original file name. */
    val kind: FileKind get() = fileKind(fileName.substringAfterLast("__"))
}

/** How comfortably a model should run, judged only from its size against the phone's RAM. */
enum class Fit { Good, Tight, TooBig }

fun fitFor(fileBytes: Long, totalRamBytes: Long): Fit = when {
    totalRamBytes <= 0 -> Fit.Good
    fileBytes <= totalRamBytes * 0.35 -> Fit.Good
    fileBytes <= totalRamBytes * 0.55 -> Fit.Tight
    else -> Fit.TooBig
}

/** The downloaded models are just the .gguf files in a folder. The folder is read fresh every time. */
class ModelStore(val dir: File) {
    init { dir.mkdirs() }

    fun list(): List<LocalModel> =
        dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".gguf") }
            .map { LocalModel(it.name, it.length()) }.sortedBy { it.fileName }

    /** Downloads that stopped part way (`name.gguf.part`), with how much of each is on disk. They take real space and can be resumed or deleted. */
    fun partials(): List<LocalModel> =
        dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".gguf.part") }
            .map { LocalModel(it.name.removeSuffix(".part"), it.length()) }.sortedBy { it.fileName }

    fun deletePartial(fileName: String): Boolean = safe(fileName)?.let { File(it.parentFile, it.name + ".part").delete() } == true

    fun file(fileName: String): File? = safe(fileName)?.takeIf { it.isFile }

    fun delete(fileName: String): Boolean = safe(fileName)?.delete() == true

    /** Where a download goes. The name is derived from the repository and file so two repos never collide. */
    fun target(repoId: String, path: String): File =
        File(dir, localName(repoId, path))

    private fun safe(fileName: String): File? =
        fileName.takeIf { it == File(it).name && it.endsWith(".gguf") }?.let { File(dir, it) }

    companion object {
        /** `owner/repo` + `sub/file.gguf` -> `owner__repo__file.gguf`, free of path separators and odd characters. */
        fun localName(repoId: String, path: String): String =
            "${repoId.replace("/", "__")}__${path.substringAfterLast('/')}".replace(Regex("[^A-Za-z0-9._-]"), "_")
    }
}
