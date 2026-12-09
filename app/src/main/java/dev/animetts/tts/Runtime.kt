package dev.animetts.tts

import android.content.Context
import android.media.AudioFormat
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import dev.animetts.engine.BackendId
import dev.animetts.engine.ComputeMode
import dev.animetts.engine.FishBackend
import dev.animetts.engine.GenerationSettings
import dev.animetts.engine.InferenceBackend
import dev.animetts.engine.VoiceCondition
import dev.animetts.engine.createBackend
import dev.animetts.storage.ModelManager
import dev.animetts.storage.ProfileStore
import dev.animetts.storage.VoiceProfile
import java.io.File
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class Job(val trace: LiveSynthesisTrace? = null, val bypassCache: Boolean = false) {
    val stopped = AtomicBoolean(false)
    val inferenceStopped = AtomicBoolean(false)
}

internal class Runtime private constructor(val context: Context) {
    companion object {
        private const val PREPARED_LIMIT = 64L * 1024 * 1024
        @Volatile private var instance: Runtime? = null
        fun get(context: Context): Runtime = instance ?: synchronized(this) {
            instance ?: Runtime(context.applicationContext).also { instance = it }
        }
    }
    val prefs = Preferences(context)
    private val packs = BackendId.entries.associateWith { ModelManager(context, it) }
    val backend: BackendId
        get() = runCatching { BackendId.valueOf(prefs.data.getString("backend", "FISH") ?: "FISH") }
            .getOrDefault(BackendId.FISH)
    val models get() = model(backend)
    fun model(id: BackendId): ModelManager = packs.getValue(id)
    fun supports(locale: Locale, id: BackendId = backend): Boolean = id == BackendId.FISH || locale.language == "ja"
    val profiles = ProfileStore(context)
    val comparisons = ComparisonStore(File(context.noBackupFilesDir, "comparisons"))
    private val worker = Executors.newSingleThreadExecutor()
    private val requestSubmission = Any()
    private val cache = AudioCache(File(context.cacheDir, "speech"))
    private val navigationCache = AudioCache(File(context.noBackupFilesDir, "navigation-phrases"))
    private val log = File(context.filesDir, "performance.log")
    private var engine: InferenceBackend? = null
    private var threadCount = 0
    private var engineMode = ComputeMode()
    private var owner: Job? = null
    private val warming = AtomicReference<Job?>(null)
    private val benchmarking = AtomicReference<Job?>(null)
    private val preparing = AtomicReference<Job?>(null)
    @Volatile var benchmarkState = BackendBenchmark.State()
        private set
    @Volatile var provider = "Unloaded"
        private set
    @Volatile var lastStats = "No completed request"
        private set

    private sealed interface Event {
        class Audio(val data: ByteArray) : Event
        class End(val source: String) : Event
        class Failed(val cause: Exception) : Event
    }

    fun cancel(job: Job) { job.stopped.set(true); cancelInference(job) }
    private fun cancelInference(job: Job) {
        job.trace?.termination("waiting-lock")
        synchronized(this) {
            job.inferenceStopped.set(true)
            if (owner === job) {
                job.trace?.termination("native-cancel")
                engine?.cancel()
            }
        }
        job.trace?.termination("returned")
    }
    private fun unload() {
        synchronized(this) { engine?.close(); engine = null }
        provider = "Unloaded"
    }
    private fun open(
        id: BackendId, threads: Int = prefs.threads, mode: ComputeMode = modeFor(id),
        graphTiming: ((String, Boolean, Long) -> Unit)? = null
    ): InferenceBackend {
        val pack = model(id)
        check(pack.ready) { "Install and verify ${id.label} first" }
        if (engine?.id != id || threads != threadCount || engineMode != mode) {
            unload()
            threadCount = threads
            val opened = createBackend(id, pack, threadCount, mode, graphTiming)
            engineMode = mode
            synchronized(this) { engine = opened }
            provider = opened.provider
        }
        return requireNotNull(engine)
    }
    fun selectBackend(id: BackendId) {
        if (id == backend) return
        check(model(id).ready) { "Install ${id.label} from Models first" }
        check(id == BackendId.FISH || android.os.Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a") {
            "${id.label} requires an ARM64 Android device"
        }
        warming.getAndSet(null)?.let(::cancel)
        cancelBenchmark()
        preparing.get()?.let(::cancel)
        synchronized(this) {
            owner?.let(::cancel)
            check(prefs.data.edit().putString("backend", id.name).commit())
        }
        worker.execute { if (engine?.id != backend) unload() }
        if (prefs.preload) preload()
    }

    fun selectFishDecoder(stateful: Boolean) = selectComputeOption(BackendId.FISH, "statefulFish", prefs.statefulFish, stateful)

    fun selectFishTransformer(shared: Boolean) = selectComputeOption(BackendId.FISH, "sharedFish", prefs.sharedFish, shared)

    fun selectQwenCausal(causal: Boolean) = selectComputeOption(BackendId.QWEN, "causalQwen", prefs.causalQwen, causal)

    private fun selectComputeOption(id: BackendId, key: String, previous: Boolean, enabled: Boolean) {
        if (previous == enabled) return
        check(!enabled || model(id).ready) { "Install and verify ${id.label} first" }
        cancelBenchmark()
        if (backend == id) {
            warming.getAndSet(null)?.let(::cancel)
            preparing.get()?.let(::cancel)
        }
        synchronized(this) {
            if (backend == id) owner?.let(::cancel)
            check(prefs.data.edit().putBoolean(key, enabled).commit())
        }
        worker.execute { if (engine?.id == id && engineMode != modeFor(id)) unload() }
        if (backend == id && prefs.preload) preload()
    }

    private fun modeFor(id: BackendId) = ComputeMode(prefs.statefulFish, prefs.sharedFish, prefs.causalQwen).forBackend(id)

    fun preload() {
        val job = Job()
        val selected = backend
        val mode = modeFor(selected)
        warming.getAndSet(job)?.let(::cancel)
        worker.execute {
            try {
                if (job.stopped.get() || selected != backend || mode != modeFor(selected)) return@execute
                synchronized(this) { owner = job }
                val model = open(selected, mode = mode)
                val profile = profiles.active()
                val reference = profile?.let { model.prepare(it, profiles, job.stopped::get) }
                model.preload(job.stopped::get)
                reference?.let { model.warm(it, job.stopped::get) }
            } catch (_: CancellationException) {
                // The next user request takes priority over optional preloading.
            } catch (_: Exception) {
                if (!job.stopped.get()) unload()
            } catch (_: OutOfMemoryError) {
                unload()
            } catch (_: LinkageError) {
                unload()
            } finally {
                warming.compareAndSet(job, null)
                synchronized(this) { if (owner === job) owner = null }
            }
        }
    }
    fun install(id: BackendId = backend, action: () -> Unit) {
        if (id == backend) worker.submit { unload(); action() }.get() else action()
    }
    fun release() { warming.getAndSet(null)?.let(::cancel); worker.execute { unload() } }
    fun deleteModel(id: BackendId = backend) { worker.submit {
        if (engine?.id == id) unload()
        model(id).delete()
    }.get() }

    fun cancelBenchmark() {
        benchmarking.get()?.let(::cancel)
    }

    fun startBenchmark(
        text: String, profileId: String, engines: Set<BackendId>? = null, statefulFish: Boolean = prefs.statefulFish,
        warmRepetitions: Int = 1, sharedFish: Boolean = prefs.sharedFish, causalQwen: Boolean = prefs.causalQwen
    ) {
        val profile = requireNotNull(profiles.list().firstOrNull { it.id == profileId }) { "Choose a voice profile" }
        require(text.isNotBlank()) { "Choose a sentence" }
        require(warmRepetitions in 1..3)
        val installed = BackendId.entries.filter { model(it).ready }
        require(engines == null || installed.containsAll(engines)) { "Install the requested comparison engines first" }
        val mode = ComputeMode(statefulFish, sharedFish, causalQwen)
        val targets = installed.filter { engines == null || it in engines }.map {
            BackendBenchmark.Target(it, model(it).totalBytes, model(it).revision, it.synthesisCacheKey(mode))
        }
        check(targets.isNotEmpty()) { "Install a model before benchmarking" }
        val job = Job()
        val threads = prefs.threads
        val settings = GenerationSettings(seed = 42L)
        check(benchmarking.compareAndSet(null, job)) { "A benchmark is already running" }
        warming.getAndSet(null)?.let(::cancel)
        preparing.get()?.let(::cancel)
        benchmarkState = BackendBenchmark.State(
            running = true, message = "Waiting for the inference worker", sentence = text, voiceName = profile.name
        )
        worker.execute {
            var comparisonId: String? = null
            try {
                synchronized(this) { owner = job }
                unload()
                if (job.stopped.get()) throw CancellationException("Benchmark cancelled")
                val id = comparisons.begin(profile, text, targets, threads, settings, job.stopped::get)
                comparisonId = id
                val reference = comparisons.audio(id, comparisons.read(id).getString("reference"))
                val timings = linkedMapOf<String, LongArray>()
                val graphTiming: (String, Boolean, Long) -> Unit = { graph, load, nanos ->
                    val counts = timings.getOrPut(graph) { LongArray(3) }
                    if (load) counts[0] += nanos else {
                        counts[1] += nanos
                        counts[2]++
                    }
                }
                val result = BackendBenchmark.run(text, profile.copy(audio = reference), profiles, targets,
                    comparisons.directory(id), settings, {
                        timings.clear()
                        open(it, threads, mode.forBackend(it), if (it == BackendId.FISH) graphTiming else null)
                    }, ::unload, job.stopped::get,
                    { runCatching { DeviceReading.sample(context) }.getOrNull() }, warmRepetitions,
                    { target, provider, kind, pass ->
                        val stages = timings.map { (name, counts) ->
                            BackendBenchmark.GraphTiming(name, counts[0], counts[1], counts[2])
                        }
                        comparisons.recordPass(id, target, provider, kind, pass.copy(graphTimings = stages))
                        timings.clear()
                    }) {
                    if (it.running) benchmarkState = it.copy(comparisonId = id)
                }
                comparisons.finish(id, result)
                benchmarkState = result.copy(comparisonId = id)
            } catch (e: Exception) {
                val failed = benchmarkState.copy(running = false, message = e.message ?: "Comparison failed",
                    comparisonId = comparisonId)
                comparisonId?.let { runCatching { comparisons.finish(it, failed) } }
                benchmarkState = failed
            } finally {
                synchronized(this) { if (owner === job) owner = null }
                benchmarking.compareAndSet(job, null)
            }
        }
    }

    fun deleteProfile(id: String) { worker.submit {
        profiles.delete(id)
        cache.forget(id)
        navigationCache.forget(id)
    }.get() }
    fun trimCache() { worker.execute { cache.trim(prefs.cacheMb * 1048576L) } }
    fun clearCache() { worker.submit { cache.trim(0) }.get() }
    fun clearPreparedNavigation() { worker.submit { navigationCache.trim(0) }.get() }

    private fun settingsFor(profile: VoiceProfile) = GenerationSettings(
        temperature = profile.settings.optDouble("temperature", prefs.temperature.toDouble()).toFloat().coerceIn(0.1f, 1.5f),
        topP = profile.settings.optDouble("topP", prefs.topP.toDouble()).toFloat().coerceIn(0.1f, 1f)
    )

    private fun cacheFields(
        selected: BackendId, profile: VoiceProfile, text: String, locale: Locale, speed: Int,
        settings: GenerationSettings, mode: ComputeMode
    ) = arrayOf(selected.synthesisCacheKey(mode), profile.audioHash, profile.transcript, text, locale.toLanguageTag(),
        speed.toString(), settings.toString(), profile.settings.toString())

    private fun synthesizePcm(
        model: InferenceBackend, text: String, voice: VoiceCondition, settings: GenerationSettings, speed: Int,
        cancelled: () -> Boolean, output: (ByteArray) -> Unit
    ) {
        val rate = RateConverter(speed)
        model.synthesize(text, voice, settings, cancelled) { output(rate.convert(it)) }
        output(rate.finish())
    }

    /** Run explicit prep on the same worker as inference. A live request can interrupt it. */
    fun prepareNavigation(job: Job, text: String, speed: Int, progress: (Int, Int) -> Unit): Int {
        val phrases = text.lineSequence().filter(String::isNotBlank).distinct().toList()
        require(phrases.isNotEmpty()) { "Enter at least one Japanese phrase" }
        require(phrases.all { it.length <= TextToSpeech.getMaxSpeechInputLength() }) { "A phrase is too long for Android TTS" }
        val selected = backend
        val mode = modeFor(selected)
        val pack = model(selected)
        check(pack.ready) { "Install ${selected.label} first" }
        val profile = requireNotNull(profiles.active()) { "Create and activate a voice profile first" }
        val settings = settingsFor(profile)
        val work = Callable {
            synchronized(this) { owner = job }
            val cancelled = job.inferenceStopped::get
            fun checkActive() {
                if (cancelled() || selected != backend || mode != modeFor(selected)) {
                    throw CancellationException("Navigation preparation stopped")
                }
            }
            try {
                checkActive()
                navigationCache.trim(PREPARED_LIMIT)
                val model by lazy { open(selected, mode = mode) }
                val voice by lazy { model.prepare(profile, profiles, cancelled) }
                val paths = phrases.map { phrase ->
                    val fields = cacheFields(selected, profile, phrase, Locale.JAPAN, speed, settings, mode)
                    navigationCache.path(profile.id, pack.revision, *fields)
                }
                for ((i, phrase) in phrases.withIndex()) {
                    checkActive()
                    progress(i, phrases.size)
                    val path = paths[i]
                    if (navigationCache.contains(path)) continue
                    checkActive()
                    navigationCache.generate(path, PREPARED_LIMIT, {}) { output ->
                        synthesizePcm(model, phrase, voice, settings, speed, cancelled, output)
                        checkActive()
                    }
                    check(navigationCache.contains(path)) { "Could not save prepared speech" }
                }
                paths.count(navigationCache::contains)
            } finally {
                synchronized(this) { if (owner === job) owner = null }
            }
        }
        try {
            val task = synchronized(requestSubmission) {
                check(preparing.compareAndSet(null, job)) { "A navigation batch is already running" }
                warming.getAndSet(null)?.let(::cancel)
                cancelBenchmark()
                worker.submit(work)
            }
            return task.get()
        } catch (error: ExecutionException) {
            throw (error.cause as? Exception ?: IllegalStateException("Could not prepare navigation speech", error))
        } finally {
            preparing.compareAndSet(job, null)
        }
    }
    @Synchronized fun clearLogs() { log.delete() }
    @Synchronized private fun record(source: String, first: Long, total: Long) {
        lastStats = "$source · first PCM ${first} ms · total ${total} ms"
        if (prefs.logging) runCatching {
            if (log.length() > 128 * 1024) log.delete()
            log.appendText("${System.currentTimeMillis()}\t$source\t$first\t$total\n")
        }
    }
    fun run(job: Job, text: String, id: String?, locale: Locale, speed: Int, fallbackAllowed: Boolean,
            overrideSettings: GenerationSettings?, sink: AudioSink) {
        require(text.isNotBlank())
        val trace = job.trace
        trace?.consumer("preempting-background-work")
        warming.getAndSet(null)?.let(::cancel)
        cancelBenchmark()
        val selected = backend
        val mode = modeFor(selected)
        require(supports(locale, selected)) { "${selected.label} does not support ${locale.displayLanguage}" }
        val start = SystemClock.elapsedRealtime()
        val target = prefs.fallback.takeIf { fallbackAllowed && it.isNotEmpty() }
        val window = FirstAudioWindow(start, target?.let { prefs.thresholdMs.toLong() })
        val events = ArrayBlockingQueue<Event>(3)
        fun push(event: Event) {
            if (event is Event.Audio) trace?.produced(event.data.size)
            trace?.queue(if (event is Event.Audio) "audio-offer" else "terminal-offer")
            try {
                while (!job.inferenceStopped.get()) if (events.offer(event, 25, TimeUnit.MILLISECONDS)) return
                throw CancellationException()
            } finally {
                trace?.queue("idle")
            }
        }
        fun fail(error: Exception, diagnostic: Throwable = error) {
            if (job.inferenceStopped.get()) return
            trace?.failed(diagnostic)
            runCatching { push(Event.Failed(error)) }
        }
        val synthesize = Runnable {
            if (job.inferenceStopped.get()) return@Runnable
            trace?.worker("acquiring-owner")
            synchronized(this) { owner = job }
            try {
                trace?.worker("resolving-voice")
                val profile = if (id == null) profiles.active() else profiles.list().firstOrNull { it.id == id }
                requireNotNull(profile) { "Create and activate a voice profile first" }
                check(backend == selected) { "The AI engine changed before this request started" }
                check(mode == modeFor(selected)) {
                    "The inference configuration changed before this request started"
                }
                check(model(selected).ready) { "The voice model is missing or incomplete" }
                val settings = overrideSettings ?: settingsFor(profile)
                val fields = cacheFields(selected, profile, text, locale, speed, settings, mode)
                val path = cache.path(profile.id, *fields)
                val prepared = navigationCache.path(profile.id, model(selected).revision, *fields)
                val limit = if (job.bypassCache) 0L else prefs.cacheMb * 1048576L
                val emit = { bytes: ByteArray -> if (bytes.isNotEmpty()) push(Event.Audio(bytes)) }
                trace?.worker("cache-lookup")
                if (!job.bypassCache && navigationCache.replay(prepared, emit)) push(Event.End("Prepared navigation"))
                else if (limit > 0 && cache.replay(path, emit)) push(Event.End("Audio cache"))
                else {
                    trace?.worker("opening-model")
                    val model = open(selected, mode = mode)
                    val cancelled = { job.inferenceStopped.get() }
                    if (cancelled()) throw CancellationException()
                    val tracedFish = trace?.let { activeTrace ->
                        (model as? FishBackend)?.apply { observeNativeStage(activeTrace::native) }
                    }
                    try {
                        trace?.worker("conditioning")
                        val reference = model.prepare(profile, profiles, cancelled)
                        trace?.worker("generating")
                        cache.generate(path, limit, emit) { output ->
                            synthesizePcm(model, text, reference, settings, speed, cancelled, output)
                            trace?.worker("finalizing-audio")
                        }
                    } finally {
                        tracedFish?.observeNativeStage(null)
                    }
                    push(Event.End(model.provider))
                }
            } catch (e: Exception) {
                fail(e)
            } catch (e: OutOfMemoryError) {
                fail(IllegalStateException("Insufficient memory for ${selected.label}", e), e)
            } catch (e: LinkageError) {
                fail(IllegalStateException("Could not load the inference runtime", e), e)
            } finally {
                trace?.worker("releasing-owner")
                synchronized(this) { if (owner === job) owner = null }
                trace?.worker("exited")
            }
        }
        trace?.consumer("submitting-worker")
        val task = synchronized(requestSubmission) {
            preparing.get()?.let(::cancel)
            // An uninstalled pack must fail immediately, even when the worker is downloading it.
            if (!model(selected).ready) {
                events.add(Event.Failed(IllegalStateException("Install the voice model first")))
                null
            } else worker.submit(synthesize)
        }
        fun deliver(format: Format, bytes: ByteArray) {
            if (job.stopped.get()) throw CancellationException()
            window.accept(SystemClock.elapsedRealtime())
            trace?.consumer("delivering-pcm")
            sink.write(format, bytes)
            trace?.consumer("waiting-for-pcm")
        }
        try {
            var source = ""
            trace?.consumer("waiting-for-pcm")
            while (source.isEmpty()) {
                if (job.stopped.get()) throw CancellationException()
                val waitMs = window.remaining(SystemClock.elapsedRealtime())
                if (waitMs == 0L) break
                when (val event = awaitSynthesisEvent(events, task, minOf(25L, waitMs), job.stopped) { Event.Failed(it) }) {
                    null -> continue
                    is Event.Audio -> {
                        if (window.remaining(SystemClock.elapsedRealtime()) == 0L) break
                        deliver(Format(selected.sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1), event.data)
                    }
                    is Event.End -> {
                        check(window.firstMs != null) { "The AI engine returned no PCM" }
                        source = event.source
                    }
                    is Event.Failed -> {
                        if (job.stopped.get()) throw CancellationException()
                        trace?.failed(event.cause.cause ?: event.cause)
                        if (window.canFallback) break else throw event.cause
                    }
                }
            }
            if (source.isEmpty()) {
                trace?.consumer("fallback")
                cancelInference(job)
                OfflineFallback.synthesize(context, requireNotNull(target), locale, text, speed, job.stopped::get, ::deliver)
                source = "Offline fallback"
            }
            record(source, requireNotNull(window.firstMs), SystemClock.elapsedRealtime() - start)
        } finally {
            trace?.consumer("cleaning-worker")
            cancelInference(job)
            task?.cancel(false)
        }
    }
}
