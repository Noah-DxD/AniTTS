package dev.animetts.tts

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Base64

internal const val PREDICTIVE_AUTHORITY = "dev.animetts.predictive"
internal const val PREDICTIVE_CLIP_PATH = "clip"

internal data class PredictivePlanItem(
    val id: String,
    val rawText: String,
    val order: Int,
    val kind: String? = null,
)

internal data class PredictiveSubmission(
    val generation: Long,
    val sequence: Long,
    val distanceMeters: Int,
    val speed: Int,
    val items: List<PredictivePlanItem>,
) {
    val signature: String get() = buildString {
        append(generation).append(':').append(sequence).append(':').append(distanceMeters).append(':')
        items.forEach { append(it.id).append('@').append(it.order).append(';') }
    }
}

internal data class PredictivePreparedAudio(
    val file: File,
    val sampleRate: Int,
    val synthesisText: String,
    val dialogueProfile: String,
    val dialogueChanged: Boolean,
)

/** Display-safe punctuation cleanup for Maps NLG text. It never drops words or numbers. */
internal object PredictiveSpeechText {
    private val repeatedComma = Regex("[、,，](?:\\s*[、,，])+")
    private val spaceBeforePunctuation = Regex("\\s+([、。])")
    private val spaceAfterPunctuation = Regex("([、。])\\s+")

    fun normalize(text: String): String = text.trim()
        .replace(repeatedComma, "、")
        .replace(spaceBeforePunctuation, "$1")
        .replace(spaceAfterPunctuation, "$1")
}

internal object PredictiveClipCodec {
    fun encodeToken(text: String): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(text.toByteArray(Charsets.UTF_8))

    fun decodeToken(token: String): String? = runCatching {
        String(Base64.getUrlDecoder().decode(token), Charsets.UTF_8)
    }.getOrNull()

    fun hash(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun scopeId(scope: String): String = hash(scope).take(24)
}

internal object PredictivePlanCodec {
    private val idPattern = Regex("[A-Za-z0-9_-]{6,64}")

    fun parse(json: String): PredictiveSubmission {
        require(json.length <= 256_000) { "Predictive plan is too large" }
        val root = JSONObject(json)
        val generation = root.optLong("generation", -1L)
        val sequence = root.optLong("sequence", -1L)
        val distance = root.optInt("distance", -1)
        val speed = root.optInt("speed", 100)
        require(generation >= 0 && sequence >= 0) { "Invalid predictive plan identity" }
        require(speed in 25..400) { "Unsupported predictive speech speed" }
        val array = root.optJSONArray("items") ?: JSONArray()
        require(array.length() in 1..64) { "Choose between 1 and 64 predictive phrases" }
        val rows = ArrayList<PredictivePlanItem>(array.length())
        for (index in 0 until array.length()) {
            val row = array.getJSONObject(index)
            val text = row.optString("text", "")
            require(text.isNotBlank() && text.length <= 4_000) { "Invalid predictive phrase" }
            val order = row.optInt("order", index)
            require(order in 0..1_000) { "Invalid predictive deadline order" }
            val supplied = row.optString("id", "")
            val id = supplied.takeIf(idPattern::matches) ?: PredictiveClipCodec.hash(text).take(16)
            val kind = row.optString("kind", "").take(32).ifBlank { null }
            rows += PredictivePlanItem(id, text, order, kind)
        }
        // The Maps guidance plan is already in expected announcement order. The
        // explicit order field makes that deadline ordering durable across IPC.
        val unique = rows.sortedWith(compareBy<PredictivePlanItem> { it.order }.thenBy { it.id })
            .distinctBy { it.rawText }
        require(unique.isNotEmpty()) { "Predictive plan contains no phrases" }
        return PredictiveSubmission(generation, sequence, distance, speed, unique)
    }
}
