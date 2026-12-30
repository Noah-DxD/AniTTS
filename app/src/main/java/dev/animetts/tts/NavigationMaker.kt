package dev.animetts.tts

import dev.animetts.storage.publish
import org.json.JSONArray
import java.io.File

/** The bundled instruction list. The PC tool reads the same file. */
internal object NavigationInstructions {
    const val ASSET = "navigation/google-maps-ja.txt"

    fun parse(text: String): Map<String, List<String>> {
        val sets = linkedMapOf<String, MutableList<String>>()
        var current: MutableList<String>? = null
        for (line in text.removePrefix("\uFEFF").lineSequence()) when {
            line.startsWith("## ") -> current = sets.getOrPut(line.removePrefix("## ").trim()) { mutableListOf() }
            line.startsWith("#") || line.isBlank() -> Unit
            else -> requireNotNull(current) { "Instruction outside a set" }.add(line)
        }
        val all = sets.values.flatten()
        require(all.isNotEmpty() && all.size == all.toSet().size) { "Empty or repeated instruction" }
        all.forEach(NavigationPackArchive::validateText)
        return sets
    }
}

/** One instruction of a voice that is being made on this phone. */
internal data class MakerCue(
    val text: String, val file: File, val installed: Boolean,
    val bytes: Long = 0, val digest: String? = null, val approved: Boolean = false,
) {
    val missing get() = !installed && digest == null
    val waiting get() = !installed && digest != null && !approved
    val ready get() = !installed && digest != null && approved

    /** Checked readings last 0.12 to 0.30 seconds per character. Far outside that, words are usually lost or added. */
    val oddLength get() = digest != null && (bytes / 88_200.0).let { it < 0.07 * text.length || it > 0.7 + 0.42 * text.length }
}

internal object NavigationMaker {
    /** Mean of 98 checked recordings, in mono PCM16 at 44.1 kHz. */
    private const val BYTES_PER_CHARACTER = 18_800L
    const val MAX_BYTES = 44_100L * 60

    fun estimatedBytes(texts: List<String>) = texts.sumOf { it.length * BYTES_PER_CHARACTER }

    /** Based only on recordings this phone has already made. */
    fun estimatedMs(texts: List<String>, msPerByte: Float?) =
        msPerByte?.takeIf { it > 0 }?.let { (estimatedBytes(texts) * it).toLong() }
}

/** Remembers which exact audio a person approved. A new take has another digest, so it needs a new review. */
internal class NavigationReview(private val file: File) {
    private val approved: LinkedHashSet<String> by lazy {
        val saved = runCatching { JSONArray(file.readText()) }.getOrNull()
        (0 until (saved?.length() ?: 0)).mapNotNullTo(linkedSetOf()) { i -> saved?.optString(i)?.takeIf { it.length == 64 } }
    }

    @Synchronized operator fun contains(digest: String) = digest in approved

    @Synchronized fun set(digest: String, good: Boolean) {
        if (if (good) !approved.add(digest) else !approved.remove(digest)) return
        while (approved.size > 5_000) approved.remove(approved.first())
        val stage = File(file.path + ".new")
        stage.writeText(JSONArray(approved.toList()).toString())
        publish(stage, file)
    }
}
