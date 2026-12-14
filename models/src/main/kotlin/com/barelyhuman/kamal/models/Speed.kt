package com.barelyhuman.kamal.models

/**
 * Roughly how fast a model writes on a phone.
 *
 * Every token reads the whole file once, so the ceiling is the phone's memory bandwidth: no amount of CPU tuning gets
 * past it. A mid-range Snapdragon (7s Gen 3) really does about 12 GB/s on a 2.5 GB model, which is 5 tokens a second; a
 * phone with slower memory is worse. 11 GB/s is used here, slightly under that, so the estimate is not optimistic.
 *
 * This is the CPU ceiling. A transformer offloaded to the GPU can be faster; a Mamba model cannot.
 */
private const val BYTES_PER_SECOND = 11_000_000_000.0

/** Tokens a second to expect from a file of [sizeBytes] on the CPU, or null when the size is unknown. */
fun estimatedTokensPerSecond(sizeBytes: Long): Int? {
    if (sizeBytes <= 0) return null
    return (BYTES_PER_SECOND / sizeBytes).toInt().coerceAtLeast(1)
}

/**
 * "about 9 tok/s", or with a warning when it will feel slow ("about 4 tok/s, slow"). Null when the size is unknown.
 * Deliberately says "about": the memory in a phone varies, so the real number moves by a token or two either way.
 */
fun speedNote(sizeBytes: Long): String? {
    val tps = estimatedTokensPerSecond(sizeBytes) ?: return null
    return when {
        tps <= 3 -> "about $tps tok/s, too slow to read"
        tps <= 5 -> "about $tps tok/s, slow"
        else -> "about $tps tok/s"
    }
}
