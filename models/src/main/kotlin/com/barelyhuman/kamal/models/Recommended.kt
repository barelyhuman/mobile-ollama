package com.barelyhuman.kamal.models

/**
 * A model worth suggesting on first run. [sha256] and [sizeBytes] were read from the Hugging Face tree API; the app
 * should refresh both from `https://huggingface.co/api/models/<repoId>/tree/main` (lfs.oid / lfs.size) at download
 * time, since a repo can be updated.
 */
data class Recommended(
    val label: String,
    val repoId: String,
    val path: String,
    val sizeBytes: Long,
    val sha256: String?,
    /** The smallest total RAM this pick is offered for. */
    val minRamBytes: Long,
)

private val QWEN3_4B = Recommended(
    "Qwen3 4B Instruct 2507", "unsloth/Qwen3-4B-Instruct-2507-GGUF", "Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
    2_497_281_120, "3605803b982cb64aead44f6c1b2ae36e3acdb41d8e46c8a94c6533bc4c67e597", 7_000_000_000,
)
private val GRANITE_MICRO = Recommended(
    "Granite 4.0 H Micro", "ibm-granite/granite-4.0-h-micro-GGUF", "granite-4.0-h-micro-Q4_K_M.gguf",
    1_942_564_512, "bcc78b9b25450101d1ad90d4b9a264e1bac892f534dfb76066f4eec792fdf023", 5_000_000_000,
)
private val QWEN3_1_7B = Recommended(
    "Qwen3 1.7B", "unsloth/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q4_K_M.gguf",
    1_107_409_472, "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897", 0,
)
private val GRANITE_TINY = Recommended(
    "Granite 4.0 H Tiny", "ibm-granite/granite-4.0-h-tiny-GGUF", "granite-4.0-h-tiny-Q4_K_M.gguf",
    4_230_976_352, "5a38b08c441ae1adbafb1d2b8a7167e0d48734d83af68b268cefea1eec553dcd", 10_000_000_000,
)

/**
 * Best first. Tiers are by the phone's total RAM; an unknown size (<= 0) gets the safest list.
 *
 * Speed is first now, not size: a model that fits but writes at 4 tokens a second is not a chat partner (see
 * [speedNote]). So the 1.7B class leads on a roomy phone, and the 4B is offered further down with its speed shown.
 */
fun recommendedFor(totalRamBytes: Long): List<Recommended> = when {
    totalRamBytes <= 0 -> listOf(QWEN3_1_7B)
    totalRamBytes >= 10_000_000_000 -> listOf(QWEN3_1_7B, GRANITE_MICRO, QWEN3_4B, GRANITE_TINY)
    totalRamBytes >= 7_000_000_000 -> listOf(QWEN3_1_7B, GRANITE_MICRO, QWEN3_4B)
    totalRamBytes >= 5_000_000_000 -> listOf(QWEN3_1_7B, GRANITE_MICRO)
    else -> listOf(QWEN3_1_7B)
}
