package com.barelyhuman.kamal.data

import java.io.File

/**
 * How fast each model file actually wrote, on the CPU and on the GPU, in tokens a second. One line per file:
 *
 * ```
 * Qwen__Qwen3-4B…Q4_K_M.gguf	cpu=4.9	gpu=3.8
 * ```
 *
 * Used to settle "is the GPU worth it for this model" with a measurement instead of an opinion: the phone's GPU shares
 * its memory with the CPU, so on a memory-bound model (writing a token reads the whole file) the GPU is often slower.
 * Best-so-far is kept, so one slow reply (a hot phone, a background download) does not decide it.
 */
class GpuSpeedStore(private val file: File) {

    /** Tokens a second seen for [model], by where it ran. Null when it has not been measured. */
    fun cpu(model: String): Double? = read()[model]?.get(CPU)

    fun gpu(model: String): Double? = read()[model]?.get(GPU)

    /**
     * Records [tokensPerSecond] for [model] and returns the best CPU speed known for it, so a caller can compare the
     * two in the same breath. A slower measurement than the one stored is ignored.
     */
    fun record(model: String, onGpu: Boolean, tokensPerSecond: Double): Double? {
        if (!tokensPerSecond.isFinite() || tokensPerSecond <= 0) return cpu(model)
        val all = read().toMutableMap()
        val entry = all[model].orEmpty().toMutableMap()
        val key = if (onGpu) GPU else CPU
        val best = entry[key]
        if (best == null || tokensPerSecond > best) entry[key] = tokensPerSecond
        all[model] = entry
        write(all)
        return all[model]?.get(CPU)
    }

    private fun read(): Map<String, Map<String, Double>> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            file.readLines().mapNotNull { line ->
                val name = line.substringBefore('\t', "")
                if (name.isBlank()) return@mapNotNull null
                val speeds = line.substringAfter('\t', "").split(' ').mapNotNull { part ->
                    val k = part.substringBefore('=', "")
                    val v = part.substringAfter('=', "").toDoubleOrNull()
                    if (k.isBlank() || v == null) null else k to v
                }.toMap()
                name to speeds
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun write(all: Map<String, Map<String, Double>>) {
        runCatching {
            file.parentFile?.mkdirs()
            val text = all.entries.joinToString("\n") { (name, speeds) ->
                name + "\t" + speeds.entries.joinToString(" ") { "${it.key}=${"%.1f".format(java.util.Locale.US, it.value)}" }
            }
            // Written whole and then moved into place, so a kill mid-write cannot leave a half line behind.
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) { file.writeText(text); tmp.delete() }
        }
    }

    private companion object {
        const val CPU = "cpu"
        const val GPU = "gpu"
    }
}
