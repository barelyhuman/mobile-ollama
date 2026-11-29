package com.barelyhuman.mobileollama.agent

import java.io.File

/**
 * The only directory tools may touch. Paths are canonicalized (which resolves symlinks) before the
 * containment check, so `..` and symlinks pointing outside are both rejected.
 */
class Workspace(root: File) {
    val root: File = root.canonicalFile
    private val readPaths = mutableSetOf<String>()

    fun resolve(path: String): File {
        val given = File(path)
        val candidate = if (given.isAbsolute) given else File(root, path)
        val canonical = candidate.canonicalFile
        if (canonical != root && !canonical.path.startsWith(root.path + File.separator)) {
            throw ToolException("error: '$path' is outside the workspace")
        }
        return canonical
    }

    fun relative(file: File): String = if (file == root) "." else file.relativeTo(root).path

    fun markRead(file: File) { readPaths += file.path }
    fun wasRead(file: File): Boolean = file.path in readPaths
}
