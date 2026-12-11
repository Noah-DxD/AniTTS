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
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class Job(
    val trace: LiveSynthesisTrace? = null, val bypassCache: Boolean = false,
    val skipWholeNavigation: Boolean = false, val navigationPreview: Boolean = false
) {
    val stopped = AtomicBoolean(false)
    val inferenceStopped = AtomicBoolean(false)
    var navigationDynamicMs = 0L
        internal set
}

internal class Runtime private constructor(val context: Context) {
    companion object {
        private const val MIB = 1024L * 1024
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
    private val navigationClips = NavigationClipStore(File(context.noBackupFilesDir, "navigation-clips"))
    private val navigationHits = linkedMapOf<String, Long>()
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

    private class NavigationClipLimit : RuntimeException()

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

    fun selectFishArena(arena: Boolean) = selectComputeOption(BackendId.FISH, "arenaFish", prefs.arenaFish, arena)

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

    private fun modeFor(id: BackendId) =
        ComputeMode(prefs.statefulFish, prefs.sharedFish, prefs.causalQwen, prefs.arenaFish).forBackend(id)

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
        warmRepetitions: Int = 1, sharedFish: Boolean = prefs.sharedFish, causalQwen: Boolean = prefs.causalQwen,
        arenaFish: Boolean = prefs.arenaFish
    ) {
        val profile = requireNotNull(profiles.list().firstOrNull { it.id == profileId }) { "Choose a voice profile" }
        require(text.isNotBlank()) { "Choose a sentence" }
        require(warmRepetitions in 1..3)
        val installed = BackendId.entries.filter { model(it).ready }
        require(engines == null || installed.containsAll(engines)) { "Install the requested comparison engines first" }
        val mode = ComputeMode(statefulFish, sharedFish, causalQwen, arenaFish)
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
        navigationClips.clear(profileId = id)
    }.get() }
    fun trimCache() { worker.execute { cache.trim(prefs.cacheMb * 1048576L) } }
    fun clearCache() { worker.submit { cache.trim(0) }.get() }
    fun clearPreparedNavigation() { worker.submit {
        navigationCache.trim(0)
        navigationClips.clear(kind = NavigationClipStore.Kind.PREPARED)
    }.get() }

    fun trimLearnedNavigation() { worker.execute { navigationClips.trimLearned(prefs.learnedNavigationMb * MIB) } }
    fun clearLearnedNavigation(profileId: String, category: String? = null) { worker.submit {
        navigationClips.clear(NavigationClipStore.Kind.LEARNED, profileId, category)
    }.get() }
    fun namedNavigation(profileId: String) = navigationClips.entries(profileId)
        .filter { it.key.context != NavigationSynthesis.FIXED_CONTEXT }
    fun deleteNavigationClip(entry: NavigationClipStore.Entry) { worker.submit { navigationClips.remove(entry) }.get() }
    fun listenToNavigationClip(entry: NavigationClipStore.Entry): File {
        val pcm = requireNotNull(navigationClips.readEntry(entry)) { "This clip is no longer available" }
        val wave = File.createTempFile("navigation-preview-", ".wav", context.cacheDir)
        try {
            writePcm16Wave(wave, pcm, entry.key.identity.sampleRate)
            return wave
        } catch (e: Exception) {
            wave.delete()
            throw e
        }
    }
    fun approveNavigationClip(entry: NavigationClipStore.Entry) { worker.submit {
        check(navigationClips.markReviewed(entry)) { "The clip changed. Listen to the current clip first." }
    }.get() }
    fun navigationStorage(profileId: String?) = navigationCache.size(profileId) to navigationClips.stats(profileId)
    @Synchronized fun navigationHitCounts() = navigationHits.toMap()

    private fun settingsFor(profile: VoiceProfile) = GenerationSettings(
        temperature = profile.settings.optDouble("temperature", prefs.temperature.toDouble()).toFloat().coerceIn(0.1f, 1.5f),
        topP = profile.settings.optDouble("topP", prefs.topP.toDouble()).toFloat().coerceIn(0.1f, 1f)
    )

    private fun cacheFields(
        selected: BackendId, profile: VoiceProfile, text: String, locale: Locale, speed: Int,
        settings: GenerationSettings, mode: ComputeMode
    ) = arrayOf(selected.synthesisCacheKey(mode), profile.audioHash, profile.transcript, text, locale.toLanguageTag(),
        speed.toString(), settings.toString(), profile.settings.toString())

    private fun navigationIdentity(
        selected: BackendId, profile: VoiceProfile, locale: Locale, speed: Int,
        settings: GenerationSettings, mode: ComputeMode
    ) = NavigationClipStore.Identity(
        profile.id, NavigationClipStore.referenceIdentity(profile.audioHash, profile.transcript),
        selected.name, model(selected).revision, selected.synthesisCacheKey(mode), locale.toLanguageTag(),
        speed, 100, selected.sampleRate, settings.toString()
    )

    private fun navigationKey(identity: NavigationClipStore.Identity, segment: NavigationSegment) =
        NavigationClipStore.Key(identity, segment.text, when (segment) {
            is NavigationSegment.Fixed -> NavigationSynthesis.FIXED_CONTEXT
            is NavigationSegment.Dynamic -> segment.context
        })

    private fun preparedPhrase(
        selected: BackendId, profile: VoiceProfile, text: String, locale: Locale, speed: Int,
        settings: GenerationSettings, mode: ComputeMode
    ) = navigationCache.path(profile.id, model(selected).revision, *cacheFields(selected, profile, text, locale, speed, settings, mode))

    private fun synthesizePcm(
        model: InferenceBackend, text: String, voice: VoiceCondition, settings: GenerationSettings, speed: Int,
        cancelled: () -> Boolean, output: (ByteArray) -> Unit
    ) {
        val rate = RateConverter(speed)
        model.synthesize(text, voice, settings, cancelled) { output(rate.convert(it)) }
        output(rate.finish())
    }

    /** Run explicit prep on the same worker as inference. A live request can interrupt it. */
    fun prepareNavigation(job: Job, text: String, speed: Int, progress: (Int, Int) -> Unit): Int =
        prepareNavigationPack(job, text.lineSequence().filter(String::isNotBlank)
            .map { NavigationPreparationItem(it) }.toList(), speed) { progress(it.checked, it.total) }

    fun navigationPreparationScope(speed: Int, locale: Locale = Locale.JAPAN): String {
        val selected = backend
        val profile = requireNotNull(profiles.active()) { "Create and activate a voice profile first" }
        val identity = navigationIdentity(selected, profile, locale, speed, settingsFor(profile), modeFor(selected))
        return NavigationClipStore.referenceIdentity(identity.referenceId, identity.toString())
    }

    fun prepareNavigationPack(
        job: Job, requested: List<NavigationPreparationItem>, speed: Int, expectedScope: String? = null,
        locale: Locale = Locale.JAPAN,
        progress: (NavigationPreparationProgress) -> Unit
    ): Int {
        val phrases = requested.distinctBy { it.text to it.context }
        require(phrases.size in 1..600) { "Choose between 1 and 600 phrases" }
        require(phrases.all { it.text.isNotBlank() && it.text.length <= TextToSpeech.getMaxSpeechInputLength() }) {
            "A phrase is empty or too long for Android TTS"
        }
        require(speed in 25..400) { "Unsupported speaking rate" }
        val selected = backend
        require(supports(locale, selected) && (locale == Locale.JAPAN || phrases.all { it.context == null })) {
            "The selected language does not support these navigation clips"
        }
        val mode = modeFor(selected)
        val pack = model(selected)
        check(pack.ready) { "Install ${selected.label} first" }
        val profile = requireNotNull(profiles.active()) { "Create and activate a voice profile first" }
        val settings = settingsFor(profile)
        val identity = navigationIdentity(selected, profile, locale, speed, settings, mode)
        val scope = NavigationClipStore.referenceIdentity(identity.referenceId, identity.toString())
        check(expectedScope == null || scope == expectedScope) { "Select the original voice, engine and settings to resume" }
        val work = Callable {
            synchronized(this) { owner = job }
            val cancelled = job.inferenceStopped::get
            fun checkActive() {
                if (cancelled() || navigationPreparationScope(speed, locale) != scope) {
                    throw CancellationException("Navigation preparation stopped")
                }
            }
            try {
                checkActive()
                navigationCache.discardPartialWrites()
                val model by lazy { open(selected, mode = mode) }
                val voice by lazy { model.prepare(profile, profiles, cancelled) }
                var preparation = NavigationPreparationProgress(total = phrases.size)
                var exactBytes = navigationCache.size().second
                val preparedKind = NavigationClipStore.Kind.PREPARED
                progress(preparation)
                for (phrase in phrases) {
                    checkActive()
                    val remaining = prefs.preparedNavigationMb * MIB - exactBytes - navigationClips.stats().preparedBytes
                    val start = SystemClock.elapsedRealtime()
                    val deadline = start + if (phrase.context == null) 90_000 else 45_000
                    val timedOut = { SystemClock.elapsedRealtime() >= deadline }
                    val stopClip = { cancelled() || timedOut() }
                    var written = 0L
                    var skipped = false
                    try {
                        if (phrase.context == null) {
                            val path = preparedPhrase(selected, profile, phrase.text, locale, speed, settings, mode)
                            if (!navigationCache.contains(path)) {
                                check(remaining > 0) { "Prepared navigation storage is full" }
                                navigationCache.generate(path, remaining, {}, evict = false) { output ->
                                    var bytes = 0L
                                    synthesizePcm(model, phrase.text, voice, settings, speed, stopClip) { pcm ->
                                        bytes += pcm.size
                                        if (bytes > selected.sampleRate * 2L * 30) throw NavigationClipLimit()
                                        output(pcm)
                                    }
                                    checkActive()
                                    if (timedOut()) throw NavigationClipLimit()
                                }
                                check(navigationCache.contains(path)) { "Could not save prepared speech within the storage limit" }
                                written = path.length()
                                exactBytes += written
                            }
                        } else {
                            val key = NavigationClipStore.Key(identity, phrase.text, phrase.context)
                            if (navigationClips.contains(key, preparedKind)) {
                                preparation = preparation.checked()
                                progress(preparation)
                                continue
                            }
                            check(remaining > 0) { "Prepared navigation storage is full" }
                            val pcm = NavigationSynthesis.capture(selected.sampleRate, stopClip) {
                                synthesizePcm(model, phrase.text, voice, settings, speed, stopClip, it)
                            } ?: throw NavigationClipLimit()
                            checkActive()
                            if (timedOut()) throw NavigationClipLimit()
                            check(navigationClips.put(key, preparedKind, pcm, prefs.preparedNavigationMb * MIB - exactBytes,
                                phrase.category, phrase.label, cancelled)) { "Could not save the prepared navigation clip" }
                            written = pcm.size.toLong()
                        }
                    } catch (_: NavigationClipLimit) {
                        checkActive()
                        skipped = true
                    } catch (error: CancellationException) {
                        checkActive()
                        if (!timedOut()) throw error
                        skipped = true
                    }
                    preparation = preparation.checked(if (written > 0) SystemClock.elapsedRealtime() - start else 0, written, skipped)
                    progress(preparation)
                }
                preparation.checked - preparation.skipped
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
        if (source == "Prepared navigation" || source.startsWith("Navigation ")) {
            navigationHits[source] = navigationHits.getOrDefault(source, 0) + 1
        }
        if (prefs.logging) runCatching {
            if (log.length() > 128 * 1024) log.delete()
            log.appendText("${System.currentTimeMillis()}\t$source\t$first\t$total\n")
        }
    }
    fun run(job: Job, text: String, id: String?, locale: Locale, speed: Int, fallbackAllowed: Boolean,
            overrideSettings: GenerationSettings?, pitch: Int = 100, sink: AudioSink) {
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
                val limit = if (job.bypassCache || job.skipWholeNavigation) 0L else prefs.cacheMb * MIB
                val emit = { bytes: ByteArray -> if (bytes.isNotEmpty()) push(Event.Audio(bytes)) }
                val cancelled = job.inferenceStopped::get
                trace?.worker("cache-lookup")
                if (!job.bypassCache && !job.skipWholeNavigation) {
                    if (pitch == 100 && navigationCache.replay(prepared, emit)) {
                        push(Event.End("Prepared navigation"))
                        return@Runnable
                    }
                    if (limit > 0 && cache.replay(path, emit)) {
                        push(Event.End("Audio cache"))
                        return@Runnable
                    }
                }

                val instruction = if (!job.bypassCache && prefs.hybridNavigation && locale.language == "ja"
                    && pitch == 100 && speed in 25..400 && (selected == BackendId.FISH || selected == BackendId.QWEN)) {
                    NavigationText.parse(text)
                } else null
                val model by lazy {
                    trace?.worker("opening-model")
                    if (cancelled()) throw CancellationException()
                    open(selected, mode = mode)
                }
                val reference by lazy {
                    trace?.worker("conditioning")
                    model.prepare(profile, profiles, cancelled)
                }
                fun generate(input: String, output: (ByteArray) -> Unit, stopped: () -> Boolean = cancelled) {
                    val activeModel = model
                    val tracedFish = trace?.let { activeTrace ->
                        (activeModel as? FishBackend)?.apply { observeNativeStage(activeTrace::native) }
                    }
                    try {
                        val voice = reference
                        trace?.worker("generating")
                        synthesizePcm(activeModel, input, voice, settings, speed, stopped, output)
                        trace?.worker("finalizing-audio")
                    } finally { tracedFish?.observeNativeStage(null) }
                }
                if (instruction != null) {
                    val replayed = !job.skipWholeNavigation && instruction.text != text && navigationCache.replay(
                        preparedPhrase(selected, profile, instruction.text, locale, speed, settings, mode), emit
                    )
                    if (replayed) {
                        push(Event.End("Navigation prepared template"))
                        return@Runnable
                    }
                    val identity = navigationIdentity(selected, profile, locale, speed, settings, mode)
                    val learnedLimit = prefs.learnedNavigationMb * MIB
                    val assembled = NavigationSynthesis.assemble(instruction, selected.sampleRate,
                        job.navigationPreview && prefs.generateNavigationClips,
                        cancelled, lookup = { segment ->
                            val key = navigationKey(identity, segment)
                            navigationClips.read(key, requireReviewed = segment is NavigationSegment.Dynamic && !job.navigationPreview)
                                ?: if (segment is NavigationSegment.Fixed) {
                                val exact = preparedPhrase(selected, profile, segment.text, locale, speed, settings, mode)
                                try {
                                    if (navigationCache.contains(exact) &&
                                        exact.length() <= selected.sampleRate * 2L * NavigationSynthesis.MAX_CLIP_SECONDS) {
                                        exact.readBytes()
                                    } else null
                                } catch (_: IOException) { null }
                            } else null
                        }, generate = { segment ->
                            val dynamicStart = SystemClock.elapsedRealtime()
                            val stopClip = { cancelled() || SystemClock.elapsedRealtime() - dynamicStart >= 30_000 }
                            try {
                                NavigationSynthesis.capture(selected.sampleRate, stopClip) { generate(segment.text, it, stopClip) }
                            } catch (e: CancellationException) {
                                if (cancelled()) throw e else null
                            } catch (_: Exception) { null }
                            finally { job.navigationDynamicMs += SystemClock.elapsedRealtime() - dynamicStart }
                        }, remember = { segment, pcm ->
                            if (learnedLimit > 0) navigationClips.put(navigationKey(identity, segment),
                                NavigationClipStore.Kind.LEARNED, pcm, learnedLimit,
                                segment.context.substringBefore('/'), segment.name, cancelled)
                        })
                    if (assembled != null) {
                        for (offset in assembled.pcm.indices step 8192) {
                            if (cancelled()) throw CancellationException()
                            emit(assembled.pcm.copyOfRange(offset, minOf(offset + 8192, assembled.pcm.size)))
                        }
                        val source = when {
                            assembled.generated > 0 -> "Navigation generated name"
                            instruction.segments.any { it is NavigationSegment.Dynamic } -> "Navigation cached name"
                            else -> "Navigation cached clips"
                        }
                        push(Event.End(source))
                        return@Runnable
                    }
                }
                cache.generate(path, limit, emit) { generate(text, it) }
                push(Event.End(if (instruction != null) "Navigation full synthesis" else model.provider))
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
            trace?.completed(source)
            record(source, requireNotNull(window.firstMs), SystemClock.elapsedRealtime() - start)
        } finally {
            trace?.consumer("cleaning-worker")
            cancelInference(job)
            task?.cancel(false)
        }
    }
}
