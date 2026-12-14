package com.barelyhuman.kamal.models

/**
 * What a quantization label in a GGUF file name (Q4_K_M, IQ3_XXS, Q8_0, BF16, …) means, in words a person can use to
 * pick a file. [short] fits on a file row ("4-bit · the usual pick"); [verdict] says whether it is worth downloading.
 */
data class QuantInfo(
    /** Bits per weight, roughly: what decides the file size and how much of the model's quality is kept. */
    val bits: String,
    /** One line for a file row: bits and what that means for quality. */
    val short: String,
    val verdict: Verdict,
)

enum class Verdict {
    /** A good balance of size and quality: what most people should pick. */
    Recommended,
    /** Fine, but there is a better pick for a phone. */
    Ok,
    /** Noticeably worse answers, or too big to be worth it on a phone. */
    Avoid,
}

private val BITS = Regex("""^(?:I?Q|TQ)(\d)""")

/** The meaning of [quant] (as [HfFile.quant] gives it, upper case), or null when the label is not one we know. */
fun quantInfo(quant: String?): QuantInfo? {
    val q = quant?.uppercase() ?: return null
    when (q) {
        "F32" -> return QuantInfo("32", "32-bit, uncompressed: far too big for a phone", Verdict.Avoid)
        "F16", "BF16" -> return QuantInfo("16", "16-bit, uncompressed: full quality, but twice the size of 8-bit for no visible gain", Verdict.Avoid)
        "MXFP4" -> return QuantInfo("4", "4-bit float, made for GPUs: use Q4_K_M on a phone if there is one", Verdict.Ok)
    }
    val bits = BITS.find(q)?.groupValues?.get(1)?.toIntOrNull() ?: return null
    val iq = q.startsWith("IQ")
    val ternary = q.startsWith("TQ")
    val size = q.substringAfterLast('_', "")
    val sizeWord = when (size) {
        "XXS" -> "extra-extra small"
        "XS" -> "extra small"
        "S" -> "small"
        "M" -> "medium"
        "L" -> "large"
        "XL" -> "extra large"
        "NL" -> "non-linear"
        else -> null
    }
    val quality = when {
        ternary -> "experimental, only for models trained for it"
        bits <= 2 -> "much worse answers"
        bits == 3 -> "worse answers; only if 4-bit does not fit"
        bits == 4 -> "close to full quality"
        bits == 5 -> "very close to full quality, a bit bigger and slower than 4-bit"
        bits == 6 -> "nearly full quality, bigger and slower than 4-bit"
        else -> "practically full quality, but about twice the size of 4-bit"
    }
    val usual = q == "Q4_K_M"
    val verdict = when {
        usual || q == "Q4_K_S" || q == "IQ4_XS" || q == "IQ4_NL" -> Verdict.Recommended
        ternary || bits <= 2 -> Verdict.Avoid
        else -> Verdict.Ok
    }
    val label = listOfNotNull("$bits-bit", if (iq) "i-quant" else null, sizeWord).joinToString(", ")
    val tail = if (usual) "the usual pick: $quality" else quality
    return QuantInfo(bits.toString(), "$label · $tail", verdict)
}

/** The key to the labels, for a help dialog. Each pair is the part of the name and what it means. */
val QUANT_GLOSSARY: List<Pair<String, String>> = listOf(
    "Q4, Q5, Q8 …" to "Bits per weight. The model's numbers are stored in fewer bits to make it smaller: 4-bit is about a quarter of the original size. Fewer bits means a smaller, faster file and slightly worse answers.",
    "K (as in Q4_K_M)" to "A \"K-quant\": the newer, smarter way of packing the bits, which keeps the important parts of each layer more precise. Better than the older Q4_0 at the same size.",
    "S, M, L, XL" to "Small, medium, large: how many of the layers get a few extra bits. M is the usual balance.",
    "IQ (as in IQ4_XS)" to "An \"i-quant\": packs the bits even more cleverly, so a smaller file keeps more quality. Worth it at 3 bits and below; can be slower on phone CPUs.",
    "XS, XXS" to "Extra small: the smallest variant of that bit count.",
    "Q4_0, Q8_0" to "The original, simple formats. Q8_0 is near full quality but twice the size of 4-bit.",
    "F16, BF16, F32" to "Not compressed at all. Too big and slow for a phone.",
    "Which one?" to "Q4_K_M for almost everything. If it does not fit, IQ4_XS or Q3_K_M. Below 3 bits answers get noticeably worse; above 5 bits they barely get better.",
)
