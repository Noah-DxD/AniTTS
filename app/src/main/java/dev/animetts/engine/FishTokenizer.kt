package dev.animetts.engine

import org.json.JSONObject
import java.io.File
import java.util.Base64

/** Byte-level BPE with the pre-tokenization pattern from the pinned S1 implementation. */
class FishTokenizer(modelDir: File) {
    private val ranks = HashMap<String, Int>(205_000)
    private val specials = JSONObject(File(modelDir, "special_tokens.json").readText())
    val semanticStart = special("<|semantic:0|>")
    val end = special("<|im_end|>")

    init {
        require(special("<|semantic:4095|>") == semanticStart + 4095)
        val decoder = Base64.getDecoder()
        File(modelDir, "tokenizer.tiktoken").useLines { lines ->
            lines.filter { it.isNotBlank() }.forEach { line ->
                val split = line.lastIndexOf(' ')
                val symbol = line.substring(0, split)
                if (symbol != "=") {
                    ranks[decoder.decode(symbol).toString(Charsets.ISO_8859_1)] = line.substring(split + 1).toInt()
                }
            }
        }
    }

    fun special(text: String): Int = specials.getInt(text)

    /** Structural tokens are inserted by the prompt builder. Client text stays literal. */
    fun encode(text: String): IntArray {
        val result = ArrayList<Int>()
        for (match in pieces.findAll(text)) {
            val bytes = match.value.toByteArray(Charsets.UTF_8).toString(Charsets.ISO_8859_1)
            val whole = ranks[bytes]
            if (whole != null) {
                result.add(whole)
                continue
            }
            val parts = bytes.mapTo(ArrayList()) { it.toString() }
            while (parts.size > 1) {
                var lowest = Int.MAX_VALUE
                var at = -1
                for (i in 0 until parts.lastIndex) {
                    val rank = ranks[parts[i] + parts[i + 1]] ?: continue
                    if (rank < lowest) {
                        lowest = rank
                        at = i
                    }
                }
                if (at < 0) break
                parts[at] = parts[at] + parts.removeAt(at + 1)
            }
            parts.forEach { result.add(ranks.getValue(it)) }
        }
        return result.toIntArray()
    }

    fun speaker(): IntArray = if (specials.has("<|speaker:0|>")) {
        intArrayOf(special("<|speaker:0|>"))
    } else {
        encode("<|speaker:0|>")
    }

    companion object {
        // Explicit Unicode whitespace also works with Android's ICU regex implementation.
        private const val WS = """\x09-\x0D\x{85}\p{Z}"""
        private val pieces = Regex(
            """(?i:'s|'t|'re|'ve|'m|'ll|'d)|\p{P}|[^\r\n\p{L}\p{N}]?\p{L}+|\p{N}| ?[^""" +
                WS + """\p{L}\p{N}]+[\r\n]*|[""" + WS + """]*[\r\n]+|[""" +
                WS + """]+(\?![^""" + WS + """])|[""" + WS + """]+"""
        )
    }
}
