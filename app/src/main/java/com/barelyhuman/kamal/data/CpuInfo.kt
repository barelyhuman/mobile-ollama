package com.barelyhuman.kamal.data

import java.io.File

/**
 * How many of the phone's cores are worth generating on, and what "automatic" threads means on this phone.
 *
 * Mirrors the native side, which reads the same files and pins its threads to the fast cores: a core is fast when its
 * highest clock is at least 80% of the highest on the phone. Several message screens show this so that the thread
 * setting is not a number a person has to guess.
 */
data class CpuInfo(val fastCores: Int = 0, val cores: Int = 0) {
    /**
     * The threads the engine uses when the setting is automatic: one fewer than the fast cores, kept between 2 and 3.
     * One core is left alone so scrolling and typing stay smooth while the model writes.
     */
    val autoThreads: Int
        get() = when {
            fastCores > 0 -> (fastCores - 1).coerceIn(2, 3)
            cores > 0 -> (cores - 1).coerceIn(2, 3)
            else -> 0
        }

    /**
     * True when [threads] is every fast core (or more), which is when generation competes with the screen: on a phone
     * with four fast cores, 4 is the number that makes the app feel slow while it writes.
     */
    fun usesEveryFastCore(threads: Int) = fastCores > 1 && threads >= fastCores

    companion object {
        /** Reads the maximum clock of each core. Never throws: an unreadable phone gives an empty [CpuInfo]. */
        fun read(root: File = File("/sys/devices/system/cpu")): CpuInfo {
            val freqs = runCatching {
                root.listFiles().orEmpty()
                    .filter { it.name.matches(Regex("cpu\\d+")) }
                    .mapNotNull { dir ->
                        runCatching { File(dir, "cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
                    }
            }.getOrDefault(emptyList())
            val top = freqs.maxOrNull() ?: 0L
            if (top <= 0L) return CpuInfo(cores = freqs.size)
            val fast = freqs.count { it * 10 >= top * 8 }
            // Every core the same speed means there are no fast cores to pick out; the engine then uses the core count.
            return CpuInfo(fastCores = if (fast == freqs.size) 0 else fast, cores = freqs.size)
        }
    }
}
