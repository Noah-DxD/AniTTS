package dev.animetts.tts

import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Caller identity comes from the framework UID only, never from untrusted synthesis parameters. */
internal object NavigationCallers {
    private val known = setOf("com.here.app.maps", "net.osmand", "net.osmand.plus", "app.organicmaps", "nl.flitsmeister", "com.google.android.apps.maps")
    fun accepted(name: String?, debug: Boolean) = name in known || (debug && name == "dev.animetts.probe")
}

internal data class RequestRecord(
    val uid: Int, val caller: String?, val language: String, val requestedVoice: String,
    val engine: String, val speed: Int, val pitch: Int, val policy: String,
    var text: String? = null, val time: Long = System.currentTimeMillis(), val id: String = UUID.randomUUID().toString(),
    var voice: String = "", var scope: String = "", var config: String = "", var availability: Int? = null,
    var parser: String = "unchecked", var reason: String = "lookup pending", var source: String = "pending",
    var hit: Boolean = false, var modelMs: Long = -1, var referenceMs: Long = -1,
    var firstMs: Long = -1, var totalMs: Long = -1, var deficitMs: Long = 0, var bufferedMs: Long = 0,
    var cancelled: Boolean = false, var error: String = "", var saved: Boolean = false
) {
    val success get() = !cancelled && error.isEmpty() && firstMs >= 0
    val reusable get() = !text.isNullOrBlank() && scope.isNotEmpty() && pitch == 100 && speed in 25..400
    val key get() = scope to text
    val status get() = when {
        cancelled -> "Cancelled"
        error.isNotEmpty() -> error
        else -> "Completed"
    }

    /** Redacted output never serializes text, reference hashes, profile identifiers or raw caller-supplied strings. */
    fun json(privateFields: Boolean = false): JSONObject = JSONObject()
        .put("id", id).put("time", time).put("uid", uid).put("caller", caller)
        .put("language", language).put("requestedVoice", requestedVoice).put("engine", engine)
        .put("speed", speed).put("pitch", pitch).put("policy", policy).put("config", config)
        .put("availability", availability).put("voiceSelected", voice.isNotEmpty())
        .put("parser", parser).put("hit", hit).put("reason", reason).put("source", source)
        .put("modelMs", modelMs).put("referenceMs", referenceMs).put("firstMs", firstMs)
        .put("totalMs", totalMs).put("deficitMs", deficitMs).put("bufferedMs", bufferedMs)
        .put("cancelled", cancelled).put("error", error).put("saved", saved).apply {
            if (privateFields) put("text", text).put("voice", voice).put("scope", scope)
        }

    companion object {
        fun read(j: JSONObject) = with(j) {
            RequestRecord(getInt("uid"), optString("caller").ifBlank { null }, getString("language"),
                getString("requestedVoice"), getString("engine"), getInt("speed"), getInt("pitch"), getString("policy"),
                if (isNull("text")) null else getString("text"), getLong("time"), getString("id"),
                optString("voice"), optString("scope"), optString("config"),
                if (isNull("availability")) null else getInt("availability"),
                getString("parser"), getString("reason"), getString("source"), getBoolean("hit"),
                getLong("modelMs"), getLong("referenceMs"), getLong("firstMs"), getLong("totalMs"),
                getLong("deficitMs"), getLong("bufferedMs"), getBoolean("cancelled"), getString("error"), getBoolean("saved"))
        }
    }
}

/** One atomic file per finished request. Clearing also revokes pending writes from an in-flight request. */
internal class RequestHistory(private val root: File, private val capacity: Int = 200) {
    @Volatile var epoch = 0L
        private set
    private var records: MutableList<RequestRecord>? = null

    private fun file(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(root, "$id.json")
    }

    private fun loaded(): MutableList<RequestRecord> = records ?: root.listFiles().orEmpty()
        .also { files -> files.filter { it.extension == "part" }.forEach(File::delete) }
        .filter { it.extension == "json" && it.length() <= 65536 }
        .mapNotNull { f -> runCatching {
            RequestRecord.read(JSONObject(f.readText())).takeIf { file(it.id) == f }
        }.getOrNull() }.sortedByDescending { it.time }.toMutableList().also { records = it }

    @Synchronized fun all(): List<RequestRecord> = loaded().toList()

    @Synchronized fun append(item: RequestRecord, started: Long): Boolean {
        if (started != epoch) return false
        val rows = loaded()
        root.mkdirs()
        val target = file(item.id)
        val part = File(root, item.id + ".part")
        try {
            part.writeText(item.json(true).toString())
            check(part.renameTo(target))
        } finally { part.delete() }
        rows.add(0, item)
        while (rows.size > capacity) file(rows.removeAt(rows.lastIndex).id).delete()
        return true
    }

    @Synchronized fun delete(id: String) {
        val target = file(id)
        check(!target.exists() || target.delete())
        loaded().removeAll { it.id == id }
    }

    @Synchronized fun revoke() { epoch++ }

    @Synchronized fun clear() {
        epoch++
        records = null
        root.listFiles().orEmpty().filter { it.extension in listOf("json", "part") }.forEach { check(it.delete()) }
    }

    companion object {
        fun candidates(rows: List<RequestRecord>, minimum: Int = 1): List<RequestRecord> =
            rows.filter { it.reusable }.groupBy { it.key }.values.filter { it.size >= minimum }
                .sortedByDescending { it.size }.map { it.first() }

        fun mismatch(previous: RequestRecord, current: RequestRecord): String? = when {
            previous.text == null || previous.text != current.text || !previous.success ||
                previous.scope.isEmpty() || previous.scope == current.scope -> null
            previous.voice != current.voice -> "different voice"
            previous.language != current.language -> "different language"
            previous.speed != current.speed -> "different speech speed"
            previous.config != current.config -> "different inference configuration"
            else -> "different reference, revision or generation settings"
        }
    }
}
