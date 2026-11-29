package dev.animetts.engine

data class Reference(val transcript: String, val codes: Array<IntArray>)

data class GenerationSettings(
    val temperature: Float = 0.8f,
    val topP: Float = 0.8f,
    val seed: Long? = null
) {
    init {
        require(temperature > 0f && temperature < 2f)
        require(topP > 0f && topP <= 1f)
    }
}

internal const val BOOKS = 10
internal const val CONTEXT = 4096
internal const val SAMPLES_PER_FRAME = 2048

internal fun referenceValid(ref: Reference) {
    require(ref.transcript.isNotBlank()) { "A reference needs its exact transcript" }
    require(ref.codes.size == BOOKS && ref.codes[0].isNotEmpty()) { "Invalid number of codebooks or frames" }
    ref.codes.forEachIndexed { book, row ->
        val limit = if (book == 0) 4096 else 1024
        require(row.size == ref.codes[0].size && row.all { it in 0 until limit }) { "Invalid reference codebook $book" }
    }
}

internal fun referencePrefix(tokenizer: FishTokenizer, refs: List<Reference>): LongArray {
    val columns = ArrayList<IntArray>()
    fun append(tokens: IntArray) = tokens.forEach { columns.add(intArrayOf(it)) }
    val speaker = tokenizer.speaker()
    append(intArrayOf(tokenizer.special("<|interleave|>")))
    for (ref in refs) {
        append(speaker)
        append(tokenizer.encode(ref.transcript))
        for (frame in ref.codes[0].indices) {
            columns.add(IntArray(BOOKS + 1) { row ->
                if (row == 0) tokenizer.semanticStart + ref.codes[0][frame] else ref.codes[row - 1][frame]
            })
        }
        append(intArrayOf(tokenizer.end))
    }
    append(speaker)
    require(columns.size < CONTEXT - 1) { "Reference audio and text exceed the exported 4096-position context" }
    val packed = LongArray(columns.size * (BOOKS + 1))
    for ((index, column) in columns.withIndex()) {
        column.forEachIndexed { row, id -> packed[row * columns.size + index] = id.toLong() }
    }
    return packed
}

internal fun appendTarget(prefix: LongArray, ids: IntArray): LongArray {
    val prefixLength = prefix.size / (BOOKS + 1)
    val length = prefixLength + ids.size
    require(length < CONTEXT - 1) { "Reference and text exceed the exported 4096-position context" }
    val result = LongArray((BOOKS + 1) * length)
    for (row in 0..BOOKS) {
        System.arraycopy(prefix, row * prefixLength, result, row * length, prefixLength)
    }
    ids.forEachIndexed { i, id -> result[prefixLength + i] = id.toLong() }
    return result
}

internal fun prompt(tokenizer: FishTokenizer, refs: List<Reference>, text: String): LongArray =
    appendTarget(referencePrefix(tokenizer, refs), tokenizer.encode(text))
