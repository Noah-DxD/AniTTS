package dev.animetts.tts

import dev.animetts.engine.GenerationSettings
import dev.animetts.storage.VoiceProfile
import dev.animetts.storage.boundedCopy
import dev.animetts.storage.digestFile
import dev.animetts.storage.publish
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Each run owns its exact reference bytes, finalized PCM WAV files and an atomic JSON manifest. */
internal class ComparisonStore(private val root: File) {
    private val recording = ConcurrentHashMap.newKeySet<String>()
    data class Entry(val id: String, val created: Long, val voice: String, val prompt: String)
    companion object {
        const val MANIFEST = "comparison.json"
        val ratingNames = linkedMapOf(
            "resemblance" to "Speaker resemblance", "naturalness" to "Naturalness",
            "pronunciation" to "Japanese pronunciation", "expression" to "Emotional expression"
        )
        private val referenceName = Regex("reference[.][a-z0-9]{1,10}")
        private val passName = Regex("cold|warm(?:-[23])?")
        private val wavName = Regex("[a-z0-9_]+-(${passName.pattern})[.]wav")
    }

    fun directory(id: String): File {
        require(UUID.fromString(id).toString() == id) { "Invalid comparison ID" }
        return File(root, id)
    }

    fun begin(profile: VoiceProfile, prompt: String, targets: List<BackendBenchmark.Target>, threads: Int,
              settings: GenerationSettings, cancelled: () -> Boolean = { false }): String {
        check(root.isDirectory || root.mkdirs()) { "Cannot create comparison storage" }
        val id = UUID.randomUUID().toString()
        val stage = File(root, ".$id")
        check(stage.mkdir())
        try {
            val suffix = profile.sourceName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val extension = suffix.takeIf { it.matches(Regex("[a-z0-9]{1,10}")) } ?: "audio"
            val reference = File(stage, "reference.$extension")
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(profile.audio.inputStream(), digest).use { input ->
                reference.outputStream().use { output ->
                    boundedCopy(input, output, profile.audio.length()) {
                        if (cancelled()) throw CancellationException("Benchmark cancelled")
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
            check(hash.equals(profile.audioHash, true)) { "Reference recording changed before comparison" }
            val configurations = JSONArray()
            for (t in targets) configurations.put(JSONObject().put("engine", t.id.name)
                .put("label", t.id.label).put("modelRevision", t.revision).put("cacheKey", t.cacheKey)
                .put("sampleRate", t.id.sampleRate).put("modelBytes", t.modelBytes)
                .put("sampling", if (t.id == dev.animetts.engine.BackendId.FISH) "requestedTemperatureAndTopP" else "nativeDefaults"))
            val manifest = JSONObject().put("schemaVersion", 1).put("id", id)
                .put("createdAtUnixMs", System.currentTimeMillis()).put("status", "In progress")
                .put("prompt", prompt).put("profileId", profile.id).put("voice", profile.name)
                .put("transcript", profile.transcript).put("reference", reference.name)
                .put("sourceName", profile.sourceName).put("referenceSha256", hash)
                .put("requestedThreads", threads).put("requestedSeed", settings.seed ?: JSONObject.NULL)
                .put("requestedTemperature", settings.temperature.toDouble()).put("requestedTopP", settings.topP.toDouble())
                .put("configurations", configurations).put("passes", JSONArray()).put("failures", JSONArray())
            write(stage, manifest)
            recording.add(id)
            try { publish(stage, directory(id)) } catch (e: Exception) {
                recording.remove(id)
                throw e
            }
            return id
        } finally { if (stage.exists()) stage.deleteRecursively() }
    }

    fun list(): List<Entry> = root.listFiles().orEmpty().mapNotNull { folder ->
        if (!folder.isDirectory || folder.name.startsWith('.')) return@mapNotNull null
        runCatching {
            val m = read(folder.name)
            Entry(folder.name, m.getLong("createdAtUnixMs"), m.getString("voice"), m.getString("prompt"))
        }.getOrNull()
    }.sortedByDescending { it.created }

    fun read(id: String) = JSONObject(File(directory(id), MANIFEST).readText(Charsets.UTF_8)).also {
        if (it.getString("status") == "In progress" && id !in recording) it.put("status", "Interrupted before completion")
    }

    fun audio(id: String, filename: String): File {
        require(referenceName.matches(filename) || wavName.matches(filename)) { "Invalid comparison audio filename" }
        return File(directory(id), filename).also { check(it.isFile) { "Comparison audio is missing" } }
    }

    @Synchronized fun recordPass(id: String, target: BackendBenchmark.Target, provider: String,
                                 kind: String, pass: BackendBenchmark.Pass) {
        require(passName.matches(kind))
        require(pass.output == audio(id, target.id.name.lowercase(Locale.ROOT) + "-$kind.wav"))
        val m = read(id)
        val row = JSONObject().put("engine", target.id.name).put("provider", provider).put("pass", kind)
            .put("wav", pass.output.name).put("sha256", digestFile(pass.output))
            .put("firstAndTotalIncludePreparation", kind == "cold")
            .put("firstPcmMs", pass.firstPcmMs).put("totalMs", pass.totalMs)
            .put("preparationMs", pass.preparationMs).put("synthesisMs", pass.synthesisMs)
            .put("modelLoadMs", pass.modelLoadMs).put("referenceConditioningMs", pass.referenceConditioningMs)
            .put("pcmCallbacks", pass.pcmCallbacks).put("maxPlaybackGapMs", pass.maxPlaybackGapMs)
            .put("graphTimings", JSONArray().apply {
                for (timing in pass.graphTimings) put(JSONObject().put("graph", timing.graph)
                    .put("loadMs", timing.loadNanos / 1_000_000.0).put("runMs", timing.runNanos / 1_000_000.0)
                    .put("calls", timing.calls))
            })
            .put("durationSeconds", pass.durationSeconds).put("realTimeFactor", pass.realTimeFactor)
            .put("peakPssKiB", pass.peakPssKiB)
            .put("processCpuMs", pass.processCpuMs)
            .put("deviceBefore", pass.deviceBefore?.json() ?: JSONObject.NULL)
            .put("deviceAfter", pass.deviceAfter?.json() ?: JSONObject.NULL)
            .put("humanRatings", JSONObject())
        m.getJSONArray("passes").put(row)
        write(directory(id), m)
    }

    @Synchronized fun finish(id: String, state: BackendBenchmark.State) {
        try {
            val m = read(id)
            val failures = JSONArray()
            for (f in state.failures) failures.put(JSONObject().put("engine", f.backendId.name).put("message", f.message))
            write(directory(id), m.put("status", state.message).put("failures", failures)
                .put("endedAtUnixMs", System.currentTimeMillis()))
        } finally { recording.remove(id) }
    }

    @Synchronized fun rate(id: String, filename: String, scores: Map<String, Int>) {
        require(scores.all { (key, value) -> key in ratingNames && value in 1..5 })
        val m = read(id)
        val passes = m.getJSONArray("passes")
        val pass = (0 until passes.length()).map(passes::getJSONObject).first { it.getString("wav") == filename }
        pass.put("humanRatings", JSONObject(scores)).put("ratingsUpdatedAtUnixMs", System.currentTimeMillis())
        write(directory(id), m)
    }

    @Synchronized fun export(id: String, output: OutputStream) {
        check(id !in recording) { "Wait for this comparison to finish or cancel it first" }
        val m = read(id)
        val passes = m.getJSONArray("passes")
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(m.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            val filenames = listOf(m.getString("reference")) +
                (0 until passes.length()).map { passes.getJSONObject(it).getString("wav") }
            for (name in filenames) {
                zip.putNextEntry(ZipEntry(name))
                audio(id, name).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    @Synchronized fun delete(id: String) {
        check(id !in recording) { "Cancel this comparison before deleting it" }
        val dir = directory(id)
        check(dir.isDirectory && dir.deleteRecursively()) { "Unable to delete comparison" }
    }

    private fun write(dir: File, m: JSONObject) {
        val temporary = File.createTempFile(".manifest-", ".tmp", dir)
        try {
            temporary.writeText(m.toString(2), Charsets.UTF_8)
            publish(temporary, File(dir, MANIFEST))
        } finally { temporary.delete() }
    }
}
