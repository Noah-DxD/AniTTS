package dev.animetts.benchmark

import dev.animetts.storage.digestFile
import dev.animetts.storage.publish
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationReading
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.NavigationVariations
import dev.animetts.tts.lowercaseHex
import dev.animetts.tts.voiceDigest
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal object VoiceQuality {
    const val RATE = 44100
    const val MAX_SAMPLES = RATE * NavigationPackArchive.MAX_CLIP_SECONDS

    // Reject pathological captures *before* removing DC and normalizing the peak.
    fun check(samples: ShortArray) {
        require(samples.size in RATE / 5..MAX_SAMPLES) { "Invalid duration" }
        var clipped = 0
        var energy = 0.0
        var sum = 0L
        var active = 0
        var first = samples.size
        var last = 0
        for ((i, sample) in samples.withIndex()) {
            val amplitude = abs(sample.toInt())
            if (amplitude >= 32760) clipped++
            if (amplitude >= 128) {
                active++
                first = minOf(first, i)
                last = i
            }
            energy += sample.toDouble() * sample
            sum += sample
        }
        val dc = sum.toDouble() / samples.size
        val rms = sqrt(energy / samples.size - dc * dc)
        require(clipped * 1000L <= samples.size) { "Clipping" }
        require(rms in 64.0..20000.0 && active >= samples.size / 100) { "Low signal or excessive level" }
        require(abs(dc) <= minOf(rms * 0.5, 2048.0)) { "DC offset" }
        require(first <= RATE * 2 && samples.lastIndex - last <= RATE * 2) { "Excess edge silence" }
    }

    fun normalize(samples: ShortArray): ByteArray {
        check(samples)
        val mean = samples.average()
        val gain = 28000.0 / samples.maxOf { abs(it - mean) }
        val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) bytes.putShort(((sample - mean) * gain).roundToInt().toShort())
        return bytes.array()
    }

    fun validate(pcm: ByteArray) {
        require(pcm.size % 2 == 0)
        val samples = ShortArray(pcm.size / 2)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        check(samples)
    }
}

internal interface VoiceWorker : Closeable {
    fun render(text: String, seed: Long): ShortArray
}

/** One finished recording from another engine's own program: the exact text, take, spoken form and 44.1 kHz WAV. */
internal data class RenderedVoice(val text: String, val take: Int, val reading: String, val wave: File)

internal class VoiceBatch private constructor(
    private val identity: NavigationPackArchive.Identity,
    val rows: List<NavigationLibrary.Recording>,
    val tasks: List<Task>,
) {
    private constructor(identity: NavigationPackArchive.Identity, plan: Pair<List<NavigationLibrary.Recording>, List<Task>>) :
        this(identity, plan.first, plan.second)

    constructor(directory: File, identity: NavigationPackArchive.Identity, sources: List<String>, takes: Int,
                variants: Int, engineKey: String, firstTake: Int = 1) :
        this(identity, plan(directory, identity, sources, takes, variants, engineKey, firstTake))

    data class Task(val text: String, val reading: String, val take: Int, val seed: Long, val pcm: File, val wave: File? = null) {
        val key get() = pcm.nameWithoutExtension
        val receipt get() = File(pcm.parentFile, "$key.sha256")
    }

    data class Stats(val generated: Int, val reused: Int, val seconds: Double, val audioSeconds: Double,
        val renderSeconds: Double, val retries: Int)

    companion object {
        private fun plan(directory: File, identity: NavigationPackArchive.Identity, sources: List<String>, takes: Int,
                         variants: Int, engineKey: String, firstTake: Int): Pair<List<NavigationLibrary.Recording>, List<Task>> {
            require(takes in 1..NavigationLibrary.MAX_TAKES && variants in 1..NavigationVariations.Style.entries.size)
            require(firstTake in 1..(NavigationLibrary.MAX_TAKES - takes + 1)) { "Take range outside library limits" }
            val scope = identity.json().toString().toByteArray().voiceDigest().lowercaseHex()
            val jobs = linkedMapOf<Pair<String, Int>, Task>()
            val rows = buildList {
                for (source in sources.distinct().sorted()) {
                    for (wording in NavigationVariations.forText(source).take(variants)) {
                        for (n in firstTake until firstTake + takes) {
                            val task = jobs.getOrPut(wording.text to n) {
                                val seedKey = "fish-v1/$scope/$n/${wording.text}".toByteArray().voiceDigest()
                                val seed = ByteBuffer.wrap(seedKey).long
                                val reading = NavigationReading.forFish(wording.text)
                                // Invalidate stale speech, while keeping unchanged sentences resumable.
                                val prompt = if (reading == wording.text) "" else "kana-v1/$reading/"
                                val key = ("bank-v2/$engineKey/$prompt".toByteArray() + seedKey).voiceDigest().lowercaseHex()
                                Task(wording.text, reading, n, seed, File(directory, "${key.take(2)}/$key.pcm"))
                            }
                            add(NavigationLibrary.Recording(source, wording, n, task.pcm))
                            require(size <= NavigationLibrary.MAX_RECORDINGS) { "Split the input into route packs" }
                        }
                    }
                }
            }
            require(rows.isNotEmpty()) { "Empty input" }
            return rows to jobs.values.toList()
        }

        /** Recordings that another engine already made. Each key covers the exact WAV, so a new render is a new recording. */
        fun rendered(directory: File, identity: NavigationPackArchive.Identity, recordings: List<RenderedVoice>): VoiceBatch {
            require(recordings.isNotEmpty() && recordings.size <= NavigationLibrary.MAX_RECORDINGS)
            require(recordings.distinctBy { it.text to it.take }.size == recordings.size) { "Repeated take" }
            val scope = identity.json().toString().toByteArray().voiceDigest().lowercaseHex()
            val tasks = recordings.sortedWith(compareBy({ it.text }, { it.take })).map { r ->
                require(r.take in 1..NavigationLibrary.MAX_TAKES && r.text.isNotBlank() && r.reading.isNotBlank())
                val name = "rendered-v1/$scope/${r.take}/${digestFile(r.wave)}/${r.reading}/${r.text}"
                val key = name.toByteArray().voiceDigest().lowercaseHex()
                Task(r.text, r.reading, r.take, 0, File(directory, "${key.take(2)}/$key.pcm"), r.wave)
            }
            return VoiceBatch(identity, tasks.map {
                NavigationLibrary.Recording(it.text, NavigationVariations.forText(it.text).first(), it.take, it.pcm)
            }, tasks)
        }
    }

    /** Bring rendered WAVs to the library's level and format, with the same quality limits as every other recording. */
    fun load() {
        val used = hashSetOf<String>()
        for (task in tasks) {
            if (!valid(task)) {
                val pcm = NavigationPackArchive.parseWave(requireNotNull(task.wave).readBytes(), VoiceQuality.RATE)
                val samples = ShortArray(pcm.size / 2)
                ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                val audio = try {
                    VoiceQuality.normalize(samples).also(VoiceQuality::validate)
                } catch (bad: IllegalArgumentException) {
                    throw IllegalArgumentException("${task.wave.name}: ${bad.message}", bad)
                }
                atomic(task.pcm, audio)
                atomic(task.receipt, "${task.key} ${audio.voiceDigest().lowercaseHex()}".toByteArray())
            }
            require(used.add(task.receipt.readText().substringAfter(' '))) { "Repeated PCM" }
        }
    }

    private fun valid(task: Task): Boolean {
        if (task.pcm.length() !in 2..VoiceQuality.MAX_SAMPLES * 2L || task.receipt.length() != 129L) return false
        return try {
            val audio = task.pcm.readBytes()
            require(task.receipt.readText() == "${task.key} ${audio.voiceDigest().lowercaseHex()}")
            VoiceQuality.validate(audio)
            true
        } catch (_: Exception) { false }
    }

    private fun atomic(target: File, data: ByteArray) {
        target.parentFile.mkdirs()
        val stage = File.createTempFile(".voice-", ".part", target.parentFile)
        try {
            stage.writeBytes(data)
            publish(stage, target)
        } finally {
            stage.delete()
        }
    }

    /** Fixed pool, one long-lived engine per worker. No futures or PCM queue per utterance. */
    fun run(workers: Int, progress: (Int) -> Unit = {}, factory: (Int) -> VoiceWorker): Stats {
        require(workers in 1..32)
        val start = System.nanoTime()
        val next = AtomicInteger()
        val generated = AtomicInteger()
        val completed = AtomicInteger()
        val retries = AtomicInteger()
        val used = ConcurrentHashMap.newKeySet<String>()
        val renderNanos = AtomicLong()
        val samples = AtomicLong()
        val errors = ConcurrentLinkedQueue<Exception>()
        val pool = Executors.newFixedThreadPool(minOf(workers, tasks.size))
        try {
            val futures = List(minOf(workers, tasks.size)) { worker ->
                pool.submit {
                    var renderer: VoiceWorker? = null
                    try {
                        while (true) {
                            val task = tasks.getOrNull(next.getAndIncrement()) ?: break
                            if (valid(task) && used.add(task.receipt.readText().substringAfter(' '))) {
                                progress(completed.incrementAndGet())
                                continue
                            }
                            val engine = renderer ?: factory(worker).also { renderer = it }
                            try {
                                for (attempt in 0..2) {
                                    val before = System.nanoTime()
                                    val raw = engine.render(task.reading, task.seed + attempt)
                                    renderNanos.addAndGet(System.nanoTime() - before)
                                    val audio = try {
                                        VoiceQuality.normalize(raw).also {
                                            VoiceQuality.validate(it)
                                            require(used.add(it.voiceDigest().lowercaseHex())) { "Repeated PCM" }
                                        }
                                    } catch (bad: IllegalArgumentException) {
                                        if (attempt == 2) throw bad
                                        retries.incrementAndGet()
                                        continue
                                    }
                                    atomic(task.pcm, audio)
                                    val receipt = "${task.key} ${audio.voiceDigest().lowercaseHex()}"
                                    atomic(task.receipt, receipt.toByteArray())
                                    samples.addAndGet(audio.size / 2L)
                                    generated.incrementAndGet()
                                    break
                                }
                            } catch (e: Exception) {
                                errors.add(IllegalStateException("Recording ${task.key} failed: ${e.message}", e))
                            }
                            progress(completed.incrementAndGet())
                        }
                    } finally {
                        renderer?.close()
                    }
                }
            }
            futures.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        if (errors.isNotEmpty()) throw IllegalStateException("${errors.size} failed, no library published", errors.first())
        return Stats(generated.get(), tasks.size - generated.get(), (System.nanoTime() - start) / 1e9,
            samples.get().toDouble() / VoiceQuality.RATE, renderNanos.get() / 1e9, retries.get())
    }

    /** A check is valid only for this exact rendering, not another take of the sentence. */
    fun requireChecks(report: File) {
        val remaining = tasks.associateBy { it.key }.toMutableMap()
        report.forEachLine { line ->
            val row = JSONObject(line)
            val task = requireNotNull(remaining.remove(row.getString("key"))) { "Unexpected or duplicate check" }
            require(row.get("passed") == true && row.getString("sentence") == task.text &&
                row.getString("sha256") == task.pcm.readBytes().voiceDigest().lowercaseHex()) {
                "Stale or failed review for ${task.key}"
            }
        }
        require(remaining.isEmpty()) { "Missing audio checks" }
    }

    fun pack(output: File, opus: Boolean = false) {
        require(tasks.all(::valid)) { "Incomplete or damaged generation cache" }
        if (!opus) return NavigationLibrary.write(output, identity, rows)
        val directory = java.nio.file.Files.createTempDirectory(output.absoluteFile.parentFile.toPath(), ".opus-").toFile()
        val files = mutableMapOf<File, File>()
        try {
            for (task in tasks) files[task.pcm] = File(directory, "${task.key}.opus")
            tasks.parallelStream().forEach { task ->
                val encoded = files.getValue(task.pcm)
                val process = ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", "-f", "s16le",
                    "-ar", "44100", "-ac", "1", "-i", task.pcm.absolutePath, "-map_metadata", "-1",
                    "-fflags", "+bitexact", "-c:a", "libopus", "-b:a", "96k", "-vbr", "off",
                    "-frame_duration", "20", encoded.absolutePath)
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start()
                try {
                    check(process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() == 0) {
                        "Opus encoding failed. Verify FFmpeg with libopus is available."
                    }
                } finally { if (process.isAlive) process.destroyForcibly() }
            }
            NavigationLibrary.write(output, identity, rows.map { it.copy(opus = files.getValue(it.pcm)) })
        } finally {
            files.values.forEach { it.delete() }
            directory.delete()
        }
    }

    /** Strict v1 projection for builds that only understand one take per exact sentence. */
    fun legacy(output: File) {
        val records = rows.filter { it.number == 1 && it.source == it.wording.text }
        require(records.size <= NavigationPackArchive.MAX_CLIPS &&
            records.sumOf { it.pcm.length() + 44 } <= NavigationPackArchive.MAX_ARCHIVE_BYTES - NavigationPackArchive.MAX_MANIFEST_BYTES)
        require(tasks.all(::valid))
        val stage = File.createTempFile(".legacy-", ".part", output.absoluteFile.parentFile)
        try {
            NavigationPackArchive.write(stage.outputStream(), identity, records.map { it.source to it.pcm.readBytes() })
            publish(stage, output)
        } finally {
            stage.delete()
        }
    }
}
