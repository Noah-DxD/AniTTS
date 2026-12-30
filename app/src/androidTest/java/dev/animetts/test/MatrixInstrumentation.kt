package dev.animetts.test

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.net.Uri
import android.util.Log
import dev.animetts.benchmark.runMatrix
import dev.animetts.engine.BackendId
import dev.animetts.engine.FishEngine
import dev.animetts.storage.ModelManager
import dev.animetts.storage.ProfileStore
import dev.animetts.storage.ReferenceAudio
import dev.animetts.storage.ReferenceSignal
import dev.animetts.tts.Job
import dev.animetts.tts.BackendBenchmark
import dev.animetts.tts.NavigationCatalog
import dev.animetts.tts.NavigationDialogue
import dev.animetts.tts.AndroidOpus
import dev.animetts.tts.OpusPackets
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.Runtime
import java.io.File
import java.io.DataInputStream
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import android.os.SystemClock
import org.json.JSONObject
import java.util.zip.ZipFile

/** Installed separately for on-device benchmarks. Reads private test inputs via run-as. */
class MatrixInstrumentation : Instrumentation() {
    private lateinit var arguments: Bundle
    override fun onCreate(args: Bundle?) {
        super.onCreate(args)
        arguments = args ?: Bundle()
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            val input = File(targetContext.filesDir, "benchmark-input")
            val output = File(targetContext.filesDir, "benchmark-output")
            val models = ModelManager(targetContext)
            val profiles = ProfileStore(targetContext)
            when (arguments.getString("mode")) {
                "export-navigation-settings" -> {
                    check(input.isDirectory)
                    val target = File(input, "device-settings.json")
                    check(target.createNewFile())
                    try {
                        target.outputStream().use { Runtime.get(targetContext).exportLibraryIdentity(it) }
                    } catch (e: Exception) {
                        target.delete()
                        throw e
                    }
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "voice-library" -> {
                    // Needs the isolated application ID. Never drive a personal installation.
                    check(targetContext.packageName != "dev.animetts") { "Build with -PtestInstall=true" }
                    VoiceLibraryProbe(this, Runtime.get(targetContext), output, result)
                        .run(requireNotNull(arguments.getString("step")), arguments.getString("source"))
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "studio-beta-import" -> {
                    check(targetContext.packageName == "dev.animetts.uitest")
                    val rt = Runtime.get(targetContext)
                    check(rt.bankBytes(null) == 0L && !rt.models.ready && rt.profiles.list().isEmpty())
                    check(!dev.animetts.tts.NavigationAccess.allowed(targetContext))
                    rt.setNavigationOnly(true)
                    val file = File(input, "studio.anv")
                    val choice = file.inputStream().use(rt.voices::fileOptions).last()
                    val voice = rt.voices.importFile({ file.inputStream() }, "Studio test", choice)
                    try {
                        check(rt.voices.status().ready && rt.voices.activeId() == voice.id)
                        val (text, audio) = rt.voices.preview(voice.id, 0)
                        check(audio.isNotEmpty())
                        val scope = requireNotNull(rt.libraryScope(100))
                        val offer = requireNotNull(rt.preloadLibrary(text, 100, scope))
                        check(offer.pcm.isNotEmpty() && rt.preloadLibrary(text + "?", 100, scope) == null)
                        check(rt.confirmLibraryPlayback(text, 100, scope, offer.token))
                        result.putInt("verified_recordings", voice.recordings)
                        result.putInt("decoded_bytes", offer.pcm.size)
                        result.putBoolean("native_opus", OpusPackets.available)
                    } finally {
                        rt.voices.remove(voice.id)
                    }
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "exercise-indexed-pack" -> {
                    exerciseIndexedPack(Runtime.get(targetContext), input, result)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "start-pack-session", "end-pack-session" -> {
                    packSession(Runtime.get(targetContext), input, result,
                        arguments.getString("mode") == "start-pack-session")
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "review-indexed-pack" -> {
                    // Private inputs only. No installation, model, voice change or playback.
                    val json = JSONObject(File(input, "voice-settings.json").readText())
                    val identity = NavigationPackArchive.identity(json.optJSONObject("identity") ?: json)
                    val bank = NavigationLibrary.open(File(input, "review.anv"), identity, verifyAll = true)
                    val export = if (arguments.getString("exportPcm") == "true") {
                        check(bank.recordings <= 256)
                        File(input, "decoded").also { check(it.mkdir()) }
                    } else null
                    val seen = hashSetOf<String>()
                    val times = mutableListOf<Long>()
                    val nativeBefore = OpusPackets.decoded.get()
                    AndroidOpus.clear()
                    try {
                        for (source in bank.sources) for (take in bank.candidates(source)) {
                            if (!seen.add(take.sha256)) continue
                            val start = SystemClock.elapsedRealtimeNanos()
                            val pcm = bank.read(take, AndroidOpus)
                            times.add(SystemClock.elapsedRealtimeNanos() - start)
                            check(pcm.size == take.size)
                            if (export != null) File(export, "${take.sha256}.pcm").writeBytes(pcm)
                        }
                        check(times.size == bank.recordings)
                        times.sort()
                        result.putBoolean("opus", bank.compressed)
                        result.putBoolean("native_available", OpusPackets.available)
                        result.putLong("native_reads", OpusPackets.decoded.get() - nativeBefore)
                        result.putInt("instructions", bank.instructions)
                        result.putInt("recordings", times.size)
                        result.putLong("read_median_us", times[(times.size - 1) / 2] / 1000)
                        result.putLong("read_max_us", times.last() / 1000)
                        result.putLong("read_p95_us", times[(times.size * 95 - 1) / 100] / 1000)
                    } finally { AndroidOpus.clear() }
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "review-here-pack" -> {
                    val rt = Runtime.get(targetContext)
                    val profile = NavigationCatalog.Profile.HERE
                    val items = NavigationCatalog.items(profile.categories, NavigationCatalog.DistanceCoverage.ESSENTIAL, profile)
                    val rate = arguments.getString("speed", "100").toInt()
                    val saved = rt.packRecordings(items, rate)
                    check(saved.map { it.item } == items) { "Prepare the HERE Essential pack for this voice and rate first" }
                    var bytes = 0L
                    for (recording in saved) {
                        val file = recording.openWave()
                        try {
                            val info = android.media.MediaMetadataRetriever()
                            try {
                                info.setDataSource(file.absolutePath)
                                check(info.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() > 0)
                            } finally { info.release() }
                            check(file.length() > 44)
                            bytes += file.length() - 44
                        } finally { file.delete() }
                    }
                    result.putInt("reviewed", saved.size)
                    result.putLong("pcm_bytes", bytes)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "navigation-test-options" -> {
                    // Test runner only. Preserve absent settings as well as their explicit values.
                    val prefs = Runtime.get(targetContext).prefs.data
                    val change = prefs.edit()
                    val flags = listOf("navigationHistory", "diagnostics", "autoLearn", "sharedFish", "statefulFish",
                        "arenaFish", "causalQwen", "hybridNavigation")
                    for (key in flags + listOf("playback", "backend", "dialogueProfile")) {
                        result.putString(key, prefs.all[key]?.toString() ?: "unset")
                        val value = arguments.getString(key) ?: continue
                        when {
                            value == "unset" -> change.remove(key)
                            key in flags -> change.putBoolean(key, value.toBooleanStrict())
                            key == "playback" -> change.putString(key, dev.animetts.tts.PlaybackPolicy.valueOf(value).name)
                            key == "dialogueProfile" -> {
                                require(value in NavigationDialogue.profiles)
                                change.putString(key, value)
                            }
                            else -> change.putString(key, BackendId.valueOf(value).name)
                        }
                    }
                    check(change.commit())
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "fish-transformer-probe" -> {
                    runFishTransformerProbe(arguments, models, profiles, output, result)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "fish-vocoder-probe" -> {
                    runFishVocoderProbe(arguments, models, input, output, result)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "fish-dac" -> {
                    check(models.ready) { "Install the verified Fish Audio model before benchmarking its DAC" }
                    val threads = arguments.getString("threads", "4").toInt().also { require(it in 1..8) }
                    val (timings, phases) = runFishDacValidation(models.modelDir, File(input, "fish-dac"), output, threads) { row ->
                        sendStatus(1, Bundle().apply { putString("progress", row) })
                    }
                    result.putString("timings", timings)
                    result.putString("phases", phases)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "install-pocket", "install-model" -> {
                    val id = arguments.getString("backend")?.let(BackendId::valueOf) ?: BackendId.POCKET
                    require(id != BackendId.FISH)
                    val model = ModelManager(targetContext, id)
                    if (!model.ready) {
                        if (arguments.getString("source") == "download") {
                            model.download({ false }, { _, _ -> })
                        } else {
                            model.importZip(Uri.fromFile(File(input, "${id.archiveFolder}.zip")), { false }, { _, _ -> })
                        }
                    }
                    check(model.ready && model.verify())
                    check(models.ready) { "Fish model disappeared during candidate installation" }
                    result.putLong("model_bytes", model.totalBytes)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "check-bf16-removal" -> {
                    val rt = Runtime.get(targetContext)
                    val bf16 = rt.model(BackendId.POCKET_BF16)
                    check(rt.backend != BackendId.POCKET_BF16 && bf16.ready)
                    val otherPacks = BackendId.entries.filter { it != BackendId.POCKET_BF16 && rt.model(it).ready }
                    check(BackendId.POCKET in otherPacks)
                    rt.deleteModel(BackendId.POCKET_BF16)
                    check(!bf16.ready && otherPacks.all { rt.model(it).ready })
                    result.putString("models", "BF16 removed independently")
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "configure-backend" -> {
                    val rt = Runtime.get(targetContext)
                    val id = BackendId.valueOf(requireNotNull(arguments.getString("backend")))
                    val previous = rt.backend
                    rt.selectBackend(id)
                    check(rt.backend == id)
                    result.putString("previous_backend", previous.name)
                    result.putString("backend", id.name)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "configure-fish-decoder" -> {
                    val rt = Runtime.get(targetContext)
                    val mode = arguments.getString("decoder", "original")
                    require(mode == "original" || mode == "stateful")
                    val previous = rt.prefs.statefulFish
                    rt.selectFishDecoder(mode == "stateful")
                    check(rt.prefs.statefulFish == (mode == "stateful"))
                    result.putString("previous_decoder", if (previous) "stateful" else "original")
                    result.putString("decoder", mode)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "configure-fish-transformer" -> {
                    val rt = Runtime.get(targetContext)
                    val mode = arguments.getString("transformer", "original")
                    require(mode == "original" || mode == "shared")
                    val previous = rt.prefs.sharedFish
                    rt.selectFishTransformer(mode == "shared")
                    check(rt.prefs.sharedFish == (mode == "shared"))
                    result.putString("previous_transformer", if (previous) "shared" else "original")
                    result.putString("transformer", mode)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "configure-qwen-stream" -> {
                    val rt = Runtime.get(targetContext)
                    val mode = arguments.getString("stream", "original")
                    require(mode == "original" || mode == "causal")
                    val previous = rt.prefs.causalQwen
                    rt.selectQwenCausal(mode == "causal")
                    check(rt.prefs.causalQwen == (mode == "causal"))
                    result.putString("previous_stream", if (previous) "causal" else "original")
                    result.putString("stream", mode)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "fish-code-parity" -> {
                    val fixture = requireNotNull(arguments.getString("fixture"))
                    require(fixture.matches(Regex("[a-zA-Z0-9_-]+")))
                    val source = File(input, "$fixture.codes")
                    val frameCount = (source.length() / (10 * 8)).toInt()
                    require(frameCount in 1..4096 && source.length() == frameCount.toLong() * 10 * 8)
                    val codes = DataInputStream(source.inputStream().buffered()).use { stream ->
                        Array(10) { IntArray(frameCount) { stream.readLong().toInt() } }
                    }
                    val requestedChunks = requireNotNull(arguments.getString("chunks"))
                        .split(',').map(String::toInt).toIntArray()
                    require(requestedChunks.sum() == frameCount)
                    val threads = arguments.getString("threads", "8").toInt()
                    val original = ShortArray(frameCount * 2048)
                    FishEngine(models.modelDir, threads).use { engine ->
                        var offset = 0
                        engine.decodeAcousticCodes(codes, requestedChunks) { block ->
                            block.copyInto(original, offset)
                            offset += block.size
                        }
                        check(offset == original.size)
                    }
                    val stateful = models.prepareStatefulFishDecoder()
                    FishEngine(models.modelDir, threads, statefulDecoderDir = stateful).use { engine ->
                        var stop = false
                        var callbacks = 0
                        val cancelled = runCatching {
                            engine.decodeAcousticCodes(codes, requestedChunks, { stop }) {
                                callbacks++
                                stop = true
                            }
                        }.exceptionOrNull()
                        if (requestedChunks.size > 1) check(cancelled is CancellationException && callbacks == 1)
                        var peak = 0
                        var nonzero = 0L
                        for (chunks in listOf(requestedChunks, requestedChunks.reversedArray())) {
                            var offset = 0
                            engine.decodeAcousticCodes(codes, chunks) { block ->
                                for (i in block.indices) {
                                    val delta = kotlin.math.abs(original[offset + i].toInt() - block[i].toInt())
                                    peak = maxOf(peak, delta)
                                    if (delta != 0) nonzero++
                                }
                                offset += block.size
                            }
                            check(offset == original.size)
                        }
                        check(peak <= 2) { "Stateful PCM exceeds two-count tolerance: $peak" }
                        result.putInt("max_pcm16_delta", peak)
                        result.putLong("changed_pcm16", nonzero)
                    }
                    result.putInt("frames", frameCount)
                    result.putInt("samples_per_replay", original.size)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "benchmark-backends" -> {
                    benchmarkBackends(input, output, result)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "navigation-cache" -> {
                    val rt = Runtime.get(targetContext)
                    val text = requireNotNull(arguments.getString("text"))
                    val speed = arguments.getString("speed", "100").toInt()
                    val job = Job()
                    val start = SystemClock.elapsedRealtime()
                    when (arguments.getString("action")) {
                        "prepare" -> {
                            val count = rt.prepareNavigation(job, text, speed) { _, _ -> }
                            check(count == 1)
                            result.putInt("phrases", count)
                        }
                        "hit", "miss" -> {
                            var bytes = 0L
                            rt.run(job, text, null, Locale.JAPAN, speed, false, null) { format, pcm ->
                                check(format.rate == rt.backend.sampleRate && format.channels == 1)
                                bytes += pcm.size
                            }
                            val hit = arguments.getString("action") == "hit"
                            check(bytes > 0 && (rt.lastStats.startsWith("Prepared navigation") == hit)) { rt.lastStats }
                            if (hit && !rt.prefs.preload) check(rt.provider == "Unloaded") { rt.provider }
                            result.putLong("pcm_bytes", bytes)
                            result.putString("timings", rt.lastStats)
                        }
                        "interrupt" -> {
                            val pending = Job()
                            val started = CountDownLatch(1)
                            val executor = Executors.newSingleThreadExecutor()
                            try {
                                val other = requireNotNull(arguments.getString("pendingText"))
                                check(other != text)
                                val preparation = executor.submit<Throwable?> {
                                    runCatching {
                                        rt.prepareNavigation(pending, other, speed) { _, _ ->
                                            started.countDown()
                                            val deadline = SystemClock.elapsedRealtime() + 5_000
                                            while (!pending.inferenceStopped.get() && SystemClock.elapsedRealtime() < deadline) {
                                                SystemClock.sleep(5)
                                            }
                                            check(pending.inferenceStopped.get()) { "Live request did not interrupt preparation" }
                                        }
                                    }.exceptionOrNull()
                                }
                                check(started.await(5, TimeUnit.SECONDS)) { "Preparation did not reach the worker" }
                                var bytes = 0L
                                rt.run(job, text, null, Locale.JAPAN, speed, false, null) { _, pcm -> bytes += pcm.size }
                                check(bytes > 0 && rt.lastStats.startsWith("Prepared navigation")) { rt.lastStats }
                                check(preparation.get(5, TimeUnit.SECONDS) is CancellationException)
                                result.putString("timings", rt.lastStats)
                                result.putString("preparation", "cancelled by live request")
                            } finally {
                                rt.cancel(pending)
                                executor.shutdownNow()
                            }
                        }
                        else -> error("Expected prepare, hit, miss or interrupt")
                    }
                    result.putLong("wall_ms", SystemClock.elapsedRealtime() - start)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "navigation-archive" -> {
                    val rt = Runtime.get(targetContext)
                    val speed = arguments.getString("speed", "100").toInt()
                    val action = requireNotNull(arguments.getString("action"))
                    val name = arguments.getString("file", "prepared.zip")
                    require(name.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "Use a plain archive filename" }
                    when (action) {
                        "export" -> {
                            check(output.isDirectory || output.mkdirs())
                            val list = File(input, arguments.getString("phrases", "navigation-phrases.txt"))
                            val items = list.readLines(Charsets.UTF_8).map(String::trim)
                                .filter(String::isNotEmpty).distinct().map { dev.animetts.tts.NavigationPreparationItem(it) }
                            val archive = File(output, name)
                            val count = archive.outputStream().use {
                                rt.exportPreparedNavigation(items, speed, Locale.JAPAN, it)
                            }
                            result.putInt("phrases", count)
                            result.putString("archive", archive.absolutePath)
                        }
                        "import" -> {
                            val archive = File(input, name)
                            val count = archive.inputStream().use {
                                rt.importPreparedNavigation(it, speed, Locale.JAPAN)
                            }
                            val texts = ZipFile(archive).use { zip ->
                                val manifest = JSONObject(zip.getInputStream(zip.getEntry("manifest.json"))
                                    .bufferedReader(Charsets.UTF_8).use { it.readText() })
                                val clips = manifest.getJSONArray("clips")
                                List(clips.length()) { index -> clips.getJSONObject(index).getString("text") }
                            }
                            check(texts.size == count && texts.all { rt.exactPreparedFor(it, speed) }) {
                                "Imported phrases did not materialize under the active identity"
                            }
                            result.putInt("phrases", count)
                            result.putInt("verified", texts.size)
                        }
                        else -> error("Expected import or export")
                    }
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "navigation-hybrid" -> {
                    runNavigationProbe(targetContext, input, output, arguments, result)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "configure-navigation" -> {
                    val prefs = Runtime.get(targetContext).prefs
                    result.putString("previous_hybrid", if (prefs.data.contains("hybridNavigation"))
                        prefs.hybridNavigation.toString() else "unset")
                    result.putString("previous_names", if (prefs.data.contains("generateNavigationClips"))
                        prefs.generateNavigationClips.toString() else "unset")
                    val edit = prefs.data.edit()
                    for ((arg, key) in listOf("hybrid" to "hybridNavigation", "names" to "generateNavigationClips")) {
                        when (val inputValue = arguments.getString(arg)) {
                            null -> Unit
                            "unset" -> edit.remove(key)
                            else -> edit.putBoolean(key, requireNotNull(inputValue.toBooleanStrictOrNull()))
                        }
                    }
                    check(edit.commit())
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "configure-threads" -> {
                    val threads = requireNotNull(arguments.getString("threads")).toInt()
                    require(threads in 1..8)
                    val prefs = Runtime.get(targetContext).prefs
                    val previous = prefs.threads
                    check(prefs.data.edit().putInt("threads", threads).commit())
                    check(prefs.threads == threads)
                    result.putInt("previous_threads", previous)
                    result.putInt("threads", threads)
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "fallback" -> {
                    val rt = Runtime.get(targetContext)
                    val prefs = rt.prefs.data
                    val oldProvider = prefs.getString("fallback", null)
                    val oldDeadline = prefs.getInt("thresholdMs", 2000)
                    val provider = requireNotNull(arguments.getString("provider"))
                    require(provider in setOf("com.samsung.SMT", "com.google.android.tts"))
                    val job = Job()
                    try {
                        check(prefs.edit().putString("fallback", provider).putInt("thresholdMs", 250).commit())
                        var bytes = 0L
                        var sampleRate = 0
                        rt.run(job, "Turn left at the next intersection.", null, Locale.US, 100, true, null) { format, pcm ->
                            sampleRate = format.rate
                            bytes += pcm.size
                        }
                        check(bytes > 0 && rt.lastStats.startsWith("Offline fallback")) { rt.lastStats }
                        result.putString("provider", provider)
                        result.putString("timings", rt.lastStats)
                        result.putLong("pcm_bytes", bytes)
                        result.putInt("sample_rate", sampleRate)
                    } finally {
                        rt.cancel(job)
                        prefs.edit().putString("fallback", oldProvider).putInt("thresholdMs", oldDeadline).commit()
                    }
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "provision" -> {
                    check(profiles.list().isEmpty()) { "Provision only on a fresh test installation" }
                    val prepared = arguments.getString("prepared").toBoolean()
                    if (!models.ready) models.importZip(Uri.fromFile(File(input, "int8.zip")), { false }, { _, _ -> })
                    check(models.ready && models.verify())
                    val created = mutableListOf<String>()
                    fun create(stem: String): String {
                        val profile = if (prepared) profiles.importProfile(Uri.fromFile(File(input, "$stem.zip")))
                        else profiles.save("Device test " + stem, File(input, "$stem.txt")
                            .readText().trim().removePrefix("\uFEFF"), Uri.fromFile(File(input, "$stem.mp3")), null)
                        created.add(profile.id)
                        if (prepared) {
                            profiles.codes(profile) { error("Missing prepared conditioning in $stem.zip") }
                        }
                        return profile.id
                    }
                    try {
                        val navigation = create("reference_02")
                        val expressive = create("reference_03")
                        check(navigation != expressive)
                        profiles.select(expressive)
                        check(profiles.active()?.id == expressive && models.ready)
                        profiles.select(navigation)
                        check(profiles.active()?.id == navigation)
                        result.putString("navigation_voice", navigation + ":ja-JP")
                        result.putString("expressive_voice", expressive + ":ja-JP")
                        if (prepared) result.putString("conditioning", "verified caches for both imported profiles")
                    } catch (error: Exception) {
                        for (id in created.asReversed()) runCatching { profiles.delete(id) }
                        throw error
                    }
                    finish(Activity.RESULT_OK, result)
                    return
                }
                "roundtrip" -> {
                    val original = requireNotNull(profiles.active())
                    val before = profiles.codes(original) { error("Reference tokens missing after synthesis") }
                    val bundle = File(targetContext.cacheDir, "device-test-profile.zip")
                    try {
                        profiles.exportProfile(original.id, Uri.fromFile(bundle))
                        val copy = profiles.importProfile(Uri.fromFile(bundle))
                        try {
                            check(copy.audioHash == original.audioHash && copy.transcript == original.transcript)
                            check(profiles.codes(copy) { error("Imported conditioning cache miss") }.contentDeepEquals(before))
                            profiles.select(copy.id)
                            check(profiles.active()?.id == copy.id)
                        } finally { profiles.select(original.id); profiles.delete(copy.id) }
                    } finally { bundle.delete() }
                    result.putString("roundtrip", "audio, transcript, voice selection and cached codebooks passed")
                    finish(Activity.RESULT_OK, result)
                    return
                }
            }
            val only = arguments.getString("cases").orEmpty().split(',').filter { it.isNotEmpty() && it != "all" }.toSet()
            val threads = arguments.getString("threads", "4").toInt().also { require(it in 1..8) }
            val spinMicros = arguments.getString("spinUs", "0").toInt().also { require(it in 0..1000) }
            runMatrix(models.modelDir, input, File(input, "matrix.json"),
                output, threads, only, { ReferenceAudio.decode(it) }, { ReferenceSignal.normalize(it) }, spinMicros) { line ->
                Log.i("AnimeTTSBench", line)
                sendStatus(1, Bundle().apply { putString("progress", line) })
            }
            result.putString("timings", File(output, "timings.csv").readText())
            finish(Activity.RESULT_OK, result)
        } catch (error: Exception) {
            Log.e("AnimeTTSBench", "Benchmark failed", error)
            result.putString("failure", error.toString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun benchmarkBackends(input: File, output: File, result: Bundle) {
        val rt = Runtime.get(targetContext)
        val profiles = rt.profiles
        val selected = rt.backend
        val activeBefore = profiles.active()?.id
        val engines = arguments.getString("backends")?.split(',')?.map { BackendId.valueOf(it.trim()) }?.toSet()
        val installed = engines?.size ?: BackendId.entries.count { rt.model(it).ready }
        val sha = arguments.getString("referenceSha256")
        val staged = arguments.getString("testReference")
        require(sha == null || staged == null) { "Choose either an installed or a staged reference" }
        val temporary = staged?.let { stem ->
            require(stem.matches(Regex("[A-Za-z0-9_-]{1,48}"))) { "Invalid staged reference name" }
            profiles.save("Comparison reference", File(input, "$stem.txt").readText().removePrefix("\uFEFF").trim(),
                Uri.fromFile(File(input, "$stem.wav")), null)
        }
        try {
            val profile = temporary ?: if (sha == null) requireNotNull(profiles.active()) { "No active voice profile" }
            else requireNotNull(profiles.list().firstOrNull { it.audioHash.equals(sha, ignoreCase = true) }) {
                "No installed voice profile matches the requested reference hash"
            }
            result.putString("profile", profile.name)
            result.putString("reference_sha256", profile.audioHash)
            val fishDecoder = arguments.getString("fishDecoder")
            require(fishDecoder == null || fishDecoder == "stateful" || fishDecoder == "original")
            val transformer = arguments.getString("fishTransformer")
            require(transformer == null || transformer == "original" || transformer == "shared")
            val qwenStream = arguments.getString("qwenStream")
            require(qwenStream == null || qwenStream == "original" || qwenStream == "causal")
            val fishArena = arguments.getString("fishArena")?.toBooleanStrict() ?: rt.prefs.arenaFish
            rt.startBenchmark(arguments.getString("text", BackendBenchmark.DEFAULT_SENTENCE), profile.id, engines,
                fishDecoder?.let { it == "stateful" } ?: rt.prefs.statefulFish,
                arguments.getString("warmRepetitions", "1").toInt(),
                transformer?.let { it == "shared" } ?: rt.prefs.sharedFish,
                qwenStream?.let { it == "causal" } ?: rt.prefs.causalQwen,
                fishArena)
            val limit = SystemClock.elapsedRealtime() + 540_000
            var message = ""
            while (rt.benchmarkState.running && SystemClock.elapsedRealtime() < limit) {
                val progress = rt.benchmarkState.message
                if (message != progress) {
                    message = progress
                    sendStatus(1, Bundle().apply { putString("progress", progress) })
                }
                SystemClock.sleep(100)
            }
            if (rt.benchmarkState.running) {
                rt.cancelBenchmark()
                error("Backend benchmark timed out")
            }
            val state = rt.benchmarkState
            check(rt.backend == selected)
            val id = requireNotNull(state.comparisonId) { state.message }
            result.putString("comparison_id", id)
            val saved = rt.comparisons.read(id)
            check(saved.getString("prompt") == state.sentence && saved.getString("referenceSha256") == profile.audioHash)
            if (arguments.getString("exportComparison") == "true") {
                check(output.isDirectory || output.mkdirs())
                val archive = File(output, "comparison-$id.zip")
                archive.outputStream().use { rt.comparisons.export(id, it) }
                result.putString("comparison_archive", archive.absolutePath)
            }
            check(state.failures.isEmpty() && state.results.size == installed) {
                state.failures.joinToString { "${it.backendId}: ${it.message}" }.ifEmpty { state.message }
            }
            val pocketVariants = setOf(BackendId.POCKET, BackendId.POCKET_BF16, BackendId.POCKET_MIXED)
            val pockets = state.results.map { it.backendId }.filter { it in pocketVariants }
            if (pockets.size > 1) {
                val files = pockets.map { backend ->
                    profiles.ggufCondition(profile, backend, rt.model(backend).revision, { false }) { _, _ ->
                        error("Missing conditioning cache after synthesis for ${backend.name}")
                    }
                }
                check(files.toSet().size == pockets.size) { "Pocket variants share a conditioning cache path" }
                result.putString("pocket_conditioning", "independent verified caches")
            }
            for (measurement in state.results) {
                result.putString(measurement.backendId.name, measurement.provider)
                for ((name, pass) in listOf("cold" to measurement.cold, "warm" to measurement.warm)) {
                    check(pass.output.isFile)
                    result.putString("${measurement.backendId.name}_$name",
                        "prep=${pass.preparationMs} first=${pass.firstPcmMs} total=${pass.totalMs} synth=${pass.synthesisMs} " +
                            "seconds=${pass.durationSeconds} rtf=${pass.realTimeFactor} pss_kib=${pass.peakPssKiB} " +
                            "model_load=${pass.modelLoadMs} reference=${pass.referenceConditioningMs} " +
                            "pcm_blocks=${pass.pcmCallbacks} gap_ms=${pass.maxPlaybackGapMs}")
                }
            }
        } finally {
            if (temporary != null) rt.deleteProfile(temporary.id)
            check(profiles.active()?.id == activeBefore) { "Comparison changed the active voice profile" }
        }
    }
}
