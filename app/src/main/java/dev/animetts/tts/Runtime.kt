package dev.animetts.tts

import android.content.Context
import android.media.AudioFormat
import android.os.SystemClock
import dev.animetts.engine.BackendId
import dev.animetts.engine.GenerationSettings
import dev.animetts.engine.InferenceBackend
import dev.animetts.engine.createBackend
import dev.animetts.storage.ModelManager
import dev.animetts.storage.ProfileStore
import java.io.File
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class Job {
    val stopped = AtomicBoolean(false)
    val inferenceStopped = AtomicBoolean(false)
}

internal class Runtime private constructor(val context: Context) {
    companion object {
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
    private val cache = AudioCache(File(context.cacheDir, "speech"))
    private val log = File(context.filesDir, "performance.log")
    private var engine: InferenceBackend? = null
    private var threadCount = 0
    private var owner: Job? = null
    private val warming = AtomicReference<Job?>(null)
    private val benchmarking = AtomicReference<Job?>(null)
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
    private fun cancelInference(job: Job) = synchronized(this) {
        job.inferenceStopped.set(true)
        if (owner === job) engine?.cancel()
    }
    private fun unload() {
        synchronized(this) { engine?.close(); engine = null }
        provider = "Unloaded"
    }
    private fun open(id: BackendId, threads: Int = prefs.threads): InferenceBackend {
        val pack = model(id)
        check(pack.ready) { "Install and verify ${id.label} first" }
        if (engine?.id != id || threads != threadCount) {
            unload()
            threadCount = threads
            val opened = createBackend(id, pack, threadCount)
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
        synchronized(this) {
            owner?.let(::cancel)
            check(prefs.data.edit().putString("backend", id.name).commit())
        }
        worker.execute { if (engine?.id != backend) unload() }
        if (prefs.preload) preload()
    }

    fun preload() {
        val job = Job()
        val selected = backend
        warming.getAndSet(job)?.let(::cancel)
        worker.execute {
            try {
                if (job.stopped.get() || selected != backend) return@execute
                synchronized(this) { owner = job }
                val model = open(selected)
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

    fun startBenchmark(text: String, profileId: String, engines: Set<BackendId>? = null) {
        val profile = requireNotNull(profiles.list().firstOrNull { it.id == profileId }) { "Choose a voice profile" }
        require(text.isNotBlank()) { "Choose a sentence" }
        val installed = BackendId.entries.filter { model(it).ready }
        require(engines == null || installed.containsAll(engines)) { "Install the requested comparison engines first" }
        val targets = installed.filter { engines == null || it in engines }.map {
            BackendBenchmark.Target(it, model(it).totalBytes, model(it).revision)
        }
        check(targets.isNotEmpty()) { "Install a model before benchmarking" }
        val job = Job()
        val threads = prefs.threads
        val settings = GenerationSettings(seed = 42L)
        check(benchmarking.compareAndSet(null, job)) { "A benchmark is already running" }
        warming.getAndSet(null)?.let(::cancel)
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
                val result = BackendBenchmark.run(text, profile.copy(audio = reference), profiles, targets,
                    comparisons.directory(id), settings, { open(it, threads) }, ::unload, job.stopped::get,
                    { runCatching { DeviceReading.sample(context) }.getOrNull() },
                    { target, provider, kind, pass -> comparisons.recordPass(id, target, provider, kind, pass) }) {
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

    fun deleteProfile(id: String) { worker.submit { profiles.delete(id); cache.forget(id) }.get() }
    fun trimCache() { worker.execute { cache.trim(prefs.cacheMb * 1048576L) } }
    fun clearCache() { worker.submit { cache.trim(0) }.get() }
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
        warming.getAndSet(null)?.let(::cancel)
        cancelBenchmark()
        val selected = backend
        require(supports(locale, selected)) { "${selected.label} does not support ${locale.displayLanguage}" }
        val start = SystemClock.elapsedRealtime()
        val target = prefs.fallback.takeIf { fallbackAllowed && it.isNotEmpty() }
        val window = FirstAudioWindow(start, target?.let { prefs.thresholdMs.toLong() })
        val events = ArrayBlockingQueue<Event>(3)
        fun push(event: Event) {
            while (!job.inferenceStopped.get()) if (events.offer(event, 25, TimeUnit.MILLISECONDS)) return
            throw CancellationException()
        }
        // An uninstalled pack must fail immediately, even when the worker is downloading it.
        val task = if (!model(selected).ready) {
            events.add(Event.Failed(IllegalStateException("Install the voice model first")))
            null
        } else worker.submit {
            if (job.inferenceStopped.get()) return@submit
            synchronized(this) { owner = job }
            try {
                val profile = if (id == null) profiles.active() else profiles.list().firstOrNull { it.id == id }
                requireNotNull(profile) { "Create and activate a voice profile first" }
                check(backend == selected) { "The AI engine changed before this request started" }
                check(model(selected).ready) { "The voice model is missing or incomplete" }
                val settings = overrideSettings ?: GenerationSettings(
                    temperature = profile.settings.optDouble("temperature", prefs.temperature.toDouble()).toFloat().coerceIn(0.1f, 1.5f),
                    topP = profile.settings.optDouble("topP", prefs.topP.toDouble()).toFloat().coerceIn(0.1f, 1f))
                val path = cache.path(profile.id, selected.cacheKey, profile.audioHash, profile.transcript,
                    text, locale.toLanguageTag(), speed.toString(), settings.toString(), profile.settings.toString())
                val limit = prefs.cacheMb * 1048576L
                val emit = { bytes: ByteArray -> if (bytes.isNotEmpty()) push(Event.Audio(bytes)) }
                if (limit > 0 && cache.replay(path, emit)) push(Event.End("Audio cache"))
                else {
                    val model = open(selected)
                    val cancelled = { job.inferenceStopped.get() }
                    if (cancelled()) throw CancellationException()
                    val reference = model.prepare(profile, profiles, cancelled)
                    cache.generate(path, limit, emit) { output ->
                        val rate = RateConverter(speed)
                        model.synthesize(text, reference, settings, cancelled) {
                            output(rate.convert(it))
                        }
                        output(rate.finish())
                    }
                    push(Event.End(model.provider))
                }
            } catch (e: Exception) {
                if (!job.inferenceStopped.get()) runCatching { push(Event.Failed(e)) }
            } catch (e: OutOfMemoryError) {
                if (!job.inferenceStopped.get()) runCatching { push(Event.Failed(IllegalStateException("Insufficient memory for ${selected.label}", e))) }
            } catch (e: LinkageError) {
                if (!job.inferenceStopped.get()) runCatching { push(Event.Failed(IllegalStateException("Could not load the inference runtime", e))) }
            } finally {
                synchronized(this) { if (owner === job) owner = null }
            }
        }
        fun deliver(format: Format, bytes: ByteArray) {
            if (job.stopped.get()) throw CancellationException()
            window.accept(SystemClock.elapsedRealtime())
            sink.write(format, bytes)
        }
        try {
            var source = ""
            while (source.isEmpty()) {
                if (job.stopped.get()) throw CancellationException()
                val waitMs = window.remaining(SystemClock.elapsedRealtime())
                if (waitMs == 0L) break
                when (val event = events.poll(minOf(25L, waitMs), TimeUnit.MILLISECONDS)) {
                    null -> continue
                    is Event.Audio -> {
                        if (window.remaining(SystemClock.elapsedRealtime()) == 0L) break
                        deliver(Format(selected.sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1), event.data)
                    }
                    is Event.End -> {
                        check(window.firstMs != null) { "The AI engine returned no PCM" }
                        source = event.source
                    }
                    is Event.Failed -> if (window.canFallback) break else throw event.cause
                }
            }
            if (source.isEmpty()) {
                cancelInference(job)
                OfflineFallback.synthesize(context, requireNotNull(target), locale, text, speed, job.stopped::get, ::deliver)
                source = "Offline fallback"
            }
            record(source, requireNotNull(window.firstMs), SystemClock.elapsedRealtime() - start)
        } finally {
            cancelInference(job)
            task?.cancel(false)
        }
    }
}
