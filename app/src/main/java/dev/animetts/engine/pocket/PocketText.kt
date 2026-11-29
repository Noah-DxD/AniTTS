package dev.animetts.engine.pocket

/** Text rules from takuma104/pocket-tts-ja-cc japanese.yaml and Kyutai v3.3.0 prepare_text_prompt. */
object PocketText {
    private const val discarded = "\"'#*()[]「」『』【】〈〉《》“”‘’♪"
    private const val terminal = ".!?…"
    private const val weak = ",;:-–—"
    private const val closers = "\"'”’)]»"
    private val redundantSeparator = Regex("([.!?…]) *[,;:]")

    fun normalize(text: String): String {
        val cleaned = buildString(text.length) {
            var insertSpace = false
            for (original in text) {
                // The checkpoint specifies this full-width ASCII range explicitly.
                val ascii = if (original in '！'..'～') (original.code - 0xFEE0).toChar() else original
                val mapped = when (ascii) {
                    in discarded -> continue
                    '。' -> '.'
                    '、' -> ','
                    '〜', '~', '―', '‐' -> 'ー'
                    else -> ascii
                }
                if (mapped.isWhitespace() || mapped == '\u0085') {
                    insertSpace = isNotEmpty()
                } else {
                    if (insertSpace) append(' ')
                    insertSpace = false
                    append(mapped)
                }
            }
        }
        require(cleaned.isNotEmpty()) { "Japanese text is empty after punctuation normalization" }
        val spoken = redundantSeparator.replace(cleaned, "$1").replace(';', ',')
        val core = spoken.trimEnd { it == ' ' || it in closers }
        if (core.isEmpty() || core.last() in terminal) return spoken
        if (core.last() in weak) {
            val suffix = spoken.substring(core.length).trim()
            return core.trimEnd { it == ' ' || it in weak } + "." + suffix
        }
        return "$spoken."
    }
}
