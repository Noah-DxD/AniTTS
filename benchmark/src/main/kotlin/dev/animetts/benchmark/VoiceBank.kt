package dev.animetts.benchmark

import ai.onnxruntime.providers.OrtCUDAProviderOptions
import dev.animetts.engine.BackendId
import dev.animetts.engine.FishEngine
import dev.animetts.engine.GenerationSettings
import dev.animetts.engine.Reference
import dev.animetts.storage.ModelPack
import dev.animetts.storage.ReferenceSignal
import dev.animetts.storage.ReferenceTokens
import dev.animetts.storage.digestFile
import dev.animetts.storage.publish
import dev.animetts.tts.KaorukoDelivery
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.NavigationPackArchive.Identity
import dev.animetts.tts.NavigationVariations
import dev.animetts.tts.lowercaseHex
import dev.animetts.tts.voiceDigest
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.concurrent.atomic.AtomicLong

private class FishWorker(
    directory: File, threads: Int, cuda: Set<String>, device: Int,
    private val identity: Identity, reference: Reference, profile: File?, dacNanos: AtomicLong,
) : VoiceWorker {
    private val engine = FishEngine(directory, threads, graphTiming = { name, loading, nanos ->
        if (name == "dac_decoder" && !loading) dacNanos.addAndGet(nanos)
    })
    private val references = listOf(reference)
    private var frames = 0

    init {
        try {
            engine.configureSession = { graph, options ->
                if (graph == "dac_decoder" && profile != null) options.enableProfiling(profile.absolutePath)
                if (graph in cuda) {
                    OrtCUDAProviderOptions(device).use { provider ->
                        // Navigation lengths vary. Avoid exhaustive cuDNN searches on every new shape.
                        provider.add("cudnn_conv_algo_search", "HEURISTIC")
                        options.addCUDA(provider)
                    }
                    println("CUDA requested for $graph on device $device")
                }
            }
            engine.offlineDecode = true
            engine.acousticFrameObserver = {
                require(++frames * 2048 <= VoiceQuality.MAX_SAMPLES) { "Fish exceeded the 30 s limit" }
            }
            engine.preload()
            engine.prepareVoice(references)
        } catch (failure: Throwable) {
            engine.close()
            throw failure
        }
    }

    override fun render(text: String, seed: Long): ShortArray {
        frames = 0
        val chunks = mutableListOf<ShortArray>()
        val settings = GenerationSettings(identity.temperature, identity.topP, seed)
        engine.synthesize(text, references, settings, { Thread.currentThread().isInterrupted }) { chunks.add(it) }
        val samples = ShortArray(chunks.sumOf { it.size })
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(samples, offset)
            offset += chunk.size
        }
        return samples
    }

    override fun close() = engine.close()
}

private fun conditioning(model: File, threads: Int, identity: Identity, source: File, work: File): Reference {
    val revision = identity.modelRevision
    val hash = identity.audioHash
    val codes = ReferenceTokens.read(source, revision, hash) ?: run {
        require(source.length() in 45..16_000_000L && digestFile(source) == hash) {
            "Expected matching AniTTS conditioning.bin or the exact reference WAV"
        }
        val cache = File(work, "ref-${ReferenceSignal.VERSION}-$hash-${revision.take(12)}.bin")
        ReferenceTokens.read(cache, revision, hash) ?: run {
            val wave = source.readBytes()
            val rate = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN).getInt(24)
            require(rate in 8000..192000)
            val pcm = NavigationPackArchive.parseWave(wave, rate)
            val input = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val samples = FloatArray(input.remaining()) { input.get() / 32768f }
            val signal = ReferenceSignal.normalize(ReferenceSignal.resample(samples, rate))
            val encoded = FishEngine(model, threads).use { it.encode(signal) }
            work.mkdirs()
            val temp = File.createTempFile(".reference-", ".part", work)
            try {
                ReferenceTokens.write(temp, revision, hash, encoded)
                publish(temp, cache)
            } finally {
                temp.delete()
            }
            encoded
        }
    }
    return Reference(identity.transcript, codes)
}

internal fun lookupMetrics(file: File, identity: Identity, sources: List<String>, count: Int): JSONObject {
    require(count in 1..1_000_000)
    val start = System.nanoTime()
    val bank = NavigationLibrary.open(file, identity)
    val openMs = (System.nanoTime() - start) / 1e6
    val delivery = KaorukoDelivery()
    val random = Random(42)
    val hits = LongArray(count)
    val searches = LongArray(count)
    repeat(count + 50) { index ->
        val source = sources[random.nextInt(sources.size)]
        val before = System.nanoTime()
        val candidates = bank.candidates(source)
        val found = System.nanoTime()
        val take = delivery.choose(candidates, NavigationVariations.context(source))
        bank.read(take)
        delivery.delivered(take)
        val after = System.nanoTime()
        if (index >= 50) {
            hits[index - 50] = after - before
            searches[index - 50] = found - before
        }
    }
    hits.sort()
    searches.sort()
    fun LongArray.us(percent: Int) = this[(size * percent - 1) / 100] / 1000.0
    return JSONObject().put("instructions", bank.instructions).put("recordings", bank.recordings)
        .put("libraryBytes", file.length()).put("indexOpenMs", openMs).put("lookups", count)
        .put("mapP50Us", searches.us(50)).put("mapP95Us", searches.us(95))
        .put("verifiedP50Us", hits.us(50)).put("verifiedP95Us", hits.us(95)).put("verifiedP99Us", hits.us(99))
}

internal fun review(batch: VoiceBatch, file: File, waves: File?) {
    waves?.mkdirs()
    val readings = batch.tasks.associate { it.pcm to it.reading }
    file.bufferedWriter().use { writer ->
        for (r in batch.rows) {
            val pcm = r.pcm.readBytes()
            val key = r.pcm.nameWithoutExtension
            val row = JSONObject().put("source", r.source).put("sentence", r.wording.text)
                .put("reading", readings.getValue(r.pcm))
                .put("style", r.wording.style.name).put("take", r.number).put("key", key)
                .put("sha256", pcm.voiceDigest().lowercaseHex()).put("samples", pcm.size / 2)
            writer.appendLine(row.toString())
            if (waves != null) File(waves, "$key.wav").writeBytes(NavigationPackArchive.pcm16Wave(pcm, VoiceQuality.RATE))
        }
    }
}

/** Validate the lab handoff verbatim. A list's mode never triggers playback or device work here. */
internal fun readVoiceSources(input: File, format: String): List<String> {
    if (format == "lines") return input.readLines().mapIndexed { i, line ->
        if (i == 0) line.removePrefix("\uFEFF") else line
    }.filter { it.isNotBlank() }.distinct()
    require(format == "phase10" && input.length() in 1..32768L) { "Invalid input format or preload list size" }
    val rows = input.readLines()
    require(rows.size in 2..33 && rows.first() in setOf("lookup", "prepare")) { "Invalid Phase 10 header or count" }
    val seen = hashSetOf<String>()
    return rows.drop(1).map { row ->
        val pair = row.split('\t')
        require(pair.size == 2)
        val (key, raw) = pair
        require(raw.isNotBlank() && raw.length <= 160 && seen.add(key) &&
            raw.toByteArray().voiceDigest().lowercaseHex().take(16) == key) { "Invalid Phase 10 raw key" }
        raw
    }
}

/** See docs/voice-library.md for the desktop CLI, input formats and provider setup. */
fun main(args: Array<String>) {
    require(args.size % 2 == 0) { "Use --option value pairs" }
    val opts = args.toList().chunked(2).associate { it.first() to it.last() }
    val allowed = setOf("--identity", "--reference", "--model", "--manifest", "--input", "--output",
        "--work", "--takes", "--variants", "--workers", "--threads", "--cuda", "--device",
        "--legacy", "--waves", "--lookups", "--metrics", "--profile-dac", "--checks", "--stage-only",
        "--input-format", "--pack-only", "--opus", "--first-take")
    require(opts.size * 2 == args.size && opts.keys.all { it in allowed }) { "Invalid or duplicate option" }
    fun file(key: String) = File(requireNotNull(opts[key]) { "Missing $key" })
    fun int(key: String, default: Int) = opts[key]?.toInt() ?: default
    val stageOnly = opts["--stage-only"]?.toBooleanStrict() ?: false
    val packOnly = opts["--pack-only"]?.toBooleanStrict() ?: false
    val opus = opts["--opus"]?.toBooleanStrict() ?: false
    require(!opus || packOnly) { "Opus packaging requires checked, staged recordings and --pack-only true" }
    require(!packOnly || (!stageOnly && "--checks" in opts)) { "Pack-only needs checks for every take" }
    require(!stageOnly || ("--waves" in opts && "--legacy" !in opts && "--checks" !in opts))
    val started = System.nanoTime()
    val manifest = ModelPack(File(opts["--manifest"] ?: "app/src/main/assets/model-int8.json").readText())
    val json = JSONObject(file("--identity").readText().removePrefix("\uFEFF"))
    val identity = NavigationPackArchive.identity(json.optJSONObject("identity") ?: json)
    require(identity.backend == "FISH" && identity.modelRevision == manifest.revision &&
        identity.synthesisConfig == BackendId.FISH.cacheKey && identity.language == "ja-JP" &&
        identity.sampleRate == VoiceQuality.RATE && identity.speed == 100 && identity.pitch == 100) {
        "Use an exported standard Japanese Fish identity at 100% speed and pitch"
    }
    val threads = int("--threads", 4)
    val workers = int("--workers", 1)
    val device = int("--device", 0)
    require(threads in 1..128 && device >= 0)
    val cuda = opts["--cuda"]?.split(",")?.toSet().orEmpty()
    require(cuda.all { it in setOf("dac_decoder", "slow_prefill", "slow_decode", "fast_prefill", "fast_decode") })
    val work = file("--work")
    val model = file("--model")
    val reference = file("--reference")
    val sources = readVoiceSources(file("--input"), opts["--input-format"] ?: "lines")
    val output = file("--output")
    val batch = VoiceBatch(work, identity, sources, int("--takes", 2), int("--variants", 4),
        "offline-1/${cuda.sorted()}${if (cuda.isEmpty()) "" else "/heuristic"}/${digestFile(reference)}",
        firstTake = int("--first-take", 1))
    println("Planning ${batch.tasks.size} distinct renders for ${batch.rows.size} entries")
    // A fully cached rebuild does not initialize ORT, load weights or allocate GPU memory.
    val voice by lazy {
        require(manifest.verify(model) {}) { "Check the pinned model files and checksums" }
        conditioning(model, threads, identity, reference, work)
    }
    val profile = opts["--profile-dac"]?.let { File(it).apply { mkdirs() } }
    val dacNanos = AtomicLong()
    val stats = batch.run(workers, progress = { n ->
        if (n % 100 == 0 || n == batch.tasks.size) println("Checked $n / ${batch.tasks.size}")
    }) { worker ->
        check(!packOnly) { "Missing or invalid staged audio. Rebuild and review it before packing." }
        FishWorker(model, threads, cuda, device, identity, voice, profile?.let { File(it, "dac-$worker") }, dacNanos)
    }
    output.absoluteFile.parentFile?.mkdirs()
    fun writeReview() = review(batch, File(output.path + ".jsonl"), opts["--waves"]?.let(::File))
    if (stageOnly) {
        writeReview()
        println("Staged ${batch.tasks.size} recordings for review")
        return
    }
    opts["--checks"]?.let { batch.requireChecks(File(it)) }
    val packStart = System.nanoTime()
    batch.pack(output, opus)
    val packSeconds = (System.nanoTime() - packStart) / 1e9
    writeReview()
    opts["--legacy"]?.let { batch.legacy(File(it)) }
    val storage = if (opus) JSONObject().put("format", "ANV3 Opus 96k")
        .put("instructions", sources.size).put("recordings", batch.tasks.size).put("libraryBytes", output.length())
        else lookupMetrics(output, identity, sources, int("--lookups", 1000))
    val metrics = storage
        .put("generated", stats.generated).put("reused", stats.reused).put("retries", stats.retries)
        .put("dacRunSeconds", dacNanos.get() / 1e9).put("renderWorkerSeconds", stats.renderSeconds)
        .put("generatedAudioSeconds", stats.audioSeconds).put("generationSeconds", stats.seconds)
        .put("workers", workers).put("threadsPerWorker", threads).put("cudaGraphs", cuda.sorted())
        .put("generationPerMinute", stats.generated * 60 / stats.seconds).put("packSeconds", packSeconds)
        .put("pcmBytes", batch.tasks.sumOf { it.pcm.length() }).put("elapsedSeconds", (System.nanoTime() - started) / 1e9)
    if (stats.audioSeconds > 0) {
        metrics.put("realTimeFactor", stats.seconds / stats.audioSeconds)
        metrics.put("workerRenderFactor", stats.renderSeconds / stats.audioSeconds)
    }
    println(metrics.toString(2))
    opts["--metrics"]?.let { File(it).writeText(metrics.toString(2)) }
}
