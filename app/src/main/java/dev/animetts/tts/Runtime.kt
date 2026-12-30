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
import dev.animetts.voices.NavigationVoices
import dev.animetts.voices.Problem
import dev.animetts.voices.problem
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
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
    val skipWholeNavigation: Boolean = false, val navigationPreview: Boolean = false,
    val playback: PlaybackPolicy = PlaybackPolicy.PROGRESSIVE, val report: RequestRecord? = null,
    val epoch: Long = -1, val playbackOnly: Boolean = false
) {
    var learning: NavigationLearning? = null
    var requirePrepared = false
    var kaorukoSource: String? = null
    var fallbackText: String? = null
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
        get() = if (prefs.navigationOnly) BackendId.FISH else runCatching { BackendId.valueOf(prefs.data.getString("backend", "FISH") ?: "FISH") }
            .getOrDefault(BackendId.FISH)
    val models get() = model(backend)
    fun model(id: BackendId): ModelManager = packs.getValue(id)
    fun supports(locale: Locale, id: BackendId = backend): Boolean = id == BackendId.FISH || locale.language == "ja"
    val profiles = ProfileStore(context)
    val comparisons = ComparisonStore(File(context.noBackupFilesDir, "comparisons"))
    private val worker = Executors.newSingleThreadExecutor()
    private val requestSubmission = Any()
    private val cache = AudioCache(File(context.cacheDir, "speech"))
    private val banks = NavigationBanks(File(context.noBackupFilesDir, "navigation-banks"), AndroidOpus,
        SystemClock::elapsedRealtime)
    val voices = NavigationVoices(context, prefs, profiles, banks, ::bankIdentity) { action ->
        try { worker.submit(action).get() } catch (e: ExecutionException) { throw e.cause ?: e }
    }
    init {
        banks.variety = prefs.variety
        // All imports use this same queue. Readers can use the last published pack immediately.
        worker.execute {
            banks.discardInterruptedImports()
            runCatching { voices.recover() }
        }
    }
    private val navigationCache = AudioCache(File(context.noBackupFilesDir, "navigation-phrases"))
    private val navigationClips = NavigationClipStore(File(context.noBackupFilesDir, "navigation-clips"))
    val history = RequestHistory(File(context.noBackupFilesDir, "navigation-requests"))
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
        class Audio(val data: ByteArray, val cached: Boolean) : Event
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
        check(!prefs.navigationOnly) { "Switch to Studio to generate speech" }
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
        check(!prefs.navigationOnly) { "Switch to Studio to select a generation engine" }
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
        if (prefs.navigationOnly) return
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

    /** Offer the choice of modes once. An installation with any existing setup keeps opening as before. */
    val freshInstall: Boolean get() = !prefs.welcomed && !prefs.data.contains("navigationOnly") &&
        profiles.list().isEmpty() && banks.bytes() == 0L && packs.values.all { it.installedBytes == 0L }

    /** Run off the UI thread. Keep Studio's engine, voice settings and saved jobs intact. */
    fun setNavigationOnly(enabled: Boolean) {
        synchronized(requestSubmission) {
            check(prefs.data.edit().putBoolean("navigationOnly", enabled).commit())
            if (enabled) {
                warming.getAndSet(null)?.let(::cancel)
                preparing.get()?.let(::cancel)
                cancelBenchmark()
                synchronized(this) { owner?.let(::cancel) }
            }
        }
        if (enabled) worker.submit { unload() }.get()
        else if (prefs.preload && models.ready) preload()
    }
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
        check(!prefs.navigationOnly) { "Switch to Studio to benchmark speech" }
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
        history.revoke()
        profiles.delete(id)
        cache.forget(id)
        navigationCache.forget(id)
        // An installed navigation voice does not depend on a Studio profile with the same ID.
        if (!voices.managed(id)) banks.clear(id)
        AndroidOpus.clear()
        navigationClips.clear(profileId = id)
    }.get() }
    fun trimCache() { worker.execute { cache.trim(prefs.cacheMb * 1048576L) } }
    fun clearCache() { worker.submit { cache.trim(0) }.get() }
    fun clearPreparedNavigation() { worker.submit {
        navigationCache.trim(0)
        banks.ids().filterNot(voices::managed).forEach(banks::clear)
        AndroidOpus.clear()
        navigationClips.clear(kind = NavigationClipStore.Kind.PREPARED)
    }.get() }

    fun trimLearnedNavigation() { worker.execute { navigationClips.trimLearned(prefs.learnedNavigationMb * MIB) } }
    fun clearLearnedNavigation(profileId: String, category: String? = null) { worker.submit {
        history.revoke()
        navigationClips.clear(NavigationClipStore.Kind.LEARNED, profileId, category)
    }.get() }
    fun learnedCategories(profileId: String) = navigationClips.entries(profileId, NavigationClipStore.Kind.LEARNED)
        .map { it.category }.distinct().sorted()
    fun namedNavigation(profileId: String) = navigationClips.entries(profileId)
        .filter { it.key.context !in setOf(NavigationSynthesis.FIXED_CONTEXT, NavigationLearning.CONTEXT) }
    fun deleteNavigationClip(entry: NavigationClipStore.Entry) { worker.submit { navigationClips.remove(entry) }.get() }
    fun listenToNavigationClip(entry: NavigationClipStore.Entry): File {
        val pcm = requireNotNull(navigationClips.readEntry(entry)) { "This clip is no longer available" }
        return previewWave(pcm, entry.key.identity.sampleRate)
    }

    private fun previewWave(pcm: ByteArray, rate: Int): File {
        val wave = File.createTempFile("navigation-preview-", ".wav", context.cacheDir)
        try {
            writePcm16Wave(wave, pcm, rate)
            return wave
        } catch (e: Exception) {
            wave.delete()
            throw e
        }
    }
    fun approveNavigationClip(entry: NavigationClipStore.Entry) { worker.submit {
        check(navigationClips.markReviewed(entry)) { "The clip changed. Listen to the current clip first." }
    }.get() }
    fun hasBankFor(profileId: String?): Boolean {
        val id = profileId ?: profiles.active()?.id ?: return false
        return runCatching { banks.bytes(id) > 0L }.getOrDefault(false)
    }
    fun bankBytes(profileId: String?) = banks.bytes(profileId)

    fun importOptions(id: String, input: InputStream): List<NavigationLibrary.Option> {
        val profile = requireNotNull(profiles.active()?.takeIf { it.id == id }) { "Voice changed" }
        return NavigationLibrary.choices(bankIdentity(profile), input.buffered())
    }

    fun packAllowance(id: String): Long = minOf(
        prefs.packLimitMiB * MIB - (banks.bytes() - banks.bytes(id)),
        preparedSpace(context.noBackupFilesDir)
    ).coerceAtLeast(0)

    fun setPackLimit(mib: Int) = worker.submit {
        require(mib in 1..32768)
        if (banks.bytes() > mib * MIB) problem(Problem.IN_USE)
        check(prefs.data.edit().putInt("packLimitMiB", mib).commit())
    }.get()

    /** Heard from the next instruction on. Installed voices stay as they are. */
    internal fun setVariety(level: NavigationVariations.Variety) = worker.submit {
        check(prefs.data.edit().putString("variety", level.name).commit())
        banks.variety = level
    }.get()

    fun removeBank(id: String) = worker.submit {
        banks.clear(id)
        if (voices.managed(id)) voices.replacedByHand(id)
        AndroidOpus.clear()
    }.get()

    fun bankDetails(id: String): NavigationBanks.Details {
        val profile = requireNotNull(profiles.active()?.takeIf { it.id == id }) { "Voice changed" }
        return requireNotNull(banks.details(bankIdentity(profile))) { "No matching voice pack" }
    }

    fun bankPreview(id: String, text: String): File {
        val profile = requireNotNull(profiles.active()?.takeIf { it.id == id }) { "Voice changed" }
        val pcm = requireNotNull(banks.preview(bankIdentity(profile), text)) { "No exact recording for this cue" }
        return previewWave(pcm, 44100)
    }

    /** Text and WAV for the Navigation screens. Does not rotate the next take. */
    fun voicePreview(id: String, turn: Int): Pair<String, File> =
        voices.preview(id, turn).let { (text, pcm) -> text to previewWave(pcm, 44100) }

    fun varietyExample(id: String, turn: Int): Pair<String, File> =
        voices.example(id, turn).let { (text, pcm) -> text to previewWave(pcm, 44100) }

    private fun indexedVoice(speed: Int): NavigationPackArchive.Identity? {
        if (speed != 100 || backend != BackendId.FISH || prefs.dialogueProfile != "kaoruko") return null
        if (prefs.navigationOnly) return voices.activeIdentity()
        val profile = profiles.active() ?: return null
        return bankIdentity(profile)
    }

    // The desktop renderer uses standard Fish. Its revision comes from the bundled
    // manifest. Phone-only acceleration settings do not describe the imported PCM.
    private fun bankIdentity(profile: VoiceProfile) =
        packIdentity(BackendId.FISH, profile, Locale.JAPAN, 100, settingsFor(profile), ComputeMode())

    fun exportLibraryIdentity(output: OutputStream) {
        require(prefs.dialogueProfile == "kaoruko" && backend == BackendId.FISH) { "Select Fish and Kaoruko dialogue" }
        val identity = bankIdentity(requireNotNull(profiles.active()) { "Select an active voice" })
        output.write(identity.json().toString().toByteArray(Charsets.UTF_8))
    }

    // Provider boundary. No dialogue rewrite, inference, queue submission or normalized-key fallback.
    fun libraryScope(speed: Int): String? = indexedVoice(speed)?.let(banks::scope)

    fun preloadLibrary(text: String, speed: Int, scope: String, requiredToken: String? = null): LibraryOffer? {
        val expected = indexedVoice(speed) ?: return null
        val hit = banks.prefetch(text, expected, scope, requiredToken) ?: return null
        return hit.takeIf { indexedVoice(speed) == expected && banks.scope(expected) == scope }
    }

    fun confirmLibraryPlayback(text: String, speed: Int, scope: String, token: String): Boolean {
        val expected = indexedVoice(speed) ?: return false
        return banks.played(text, expected, scope, token).also { if (it) voices.lastPlayed = System.currentTimeMillis() }
    }
    fun navigationStorage(profileId: String?) = navigationCache.size(profileId) to navigationClips.stats(profileId)
    @Synchronized fun navigationHitCounts() = navigationHits.toMap()

    fun completeRequest(job: Job) {
        val record = job.report ?: return
        // Never delay an Android completion callback for journal I/O. Single worker ordering
        // puts a learned recording ahead of the next queued lookup.
        worker.execute {
            runCatching {
                val revoked = { job.epoch != history.epoch || !prefs.autoLearn }
                if (record.text != null && !prefs.history) return@execute
                if (record.text == null && !prefs.diagnostics) return@execute
                val learning = job.learning
                if (learning != null && !revoked()) {
                    record.saved = learning.finish(navigationClips, record, prefs.learnedNavigationMb * MIB, revoked)
                }
                history.append(record, job.epoch)
            }
        }
    }

    /** Re-check the active scope on each action. UI selections may outlive a change of voice. */
    fun preparedFor(text: String, speed: Int): Boolean {
        indexedVoice(speed)?.let { if (banks.indexed(text, it)) return true }
        val profile = profiles.active() ?: return false
        val selected = backend
        return navigationCache.contains(existingOrExact(selected, profile, text, Locale.JAPAN, speed, settingsFor(profile), modeFor(selected)))
    }

    /** Exact prepared audio for the selected voice, model, settings, locale and speed. */
    fun exactPreparedFor(text: String, speed: Int, profileId: String? = null): Boolean {
        if (text.isBlank() || speed !in 25..400) return false
        val profile = (if (profileId == null) profiles.active() else profiles.list().firstOrNull { it.id == profileId })
            ?: return false
        val selected = backend
        if (!model(selected).ready) return false
        return navigationCache.contains(preparedPhrase(selected, profile, text, Locale.JAPAN, speed,
            settingsFor(profile), modeFor(selected)))
    }

    /** Existing dialogue profile applied to a Maps sentence without extending its grammar. */
    fun predictiveDialogue(text: String): NavigationDialogue.Result =
        NavigationDialogue.transform(PredictiveSpeechText.normalize(text), prefs.dialogueProfile)

    val dialogueProfileName: String get() = prefs.dialogueProfile

    /** Active voice, synthesis settings and dialogue profile all invalidate a predictive plan. */
    fun predictiveScope(speed: Int, locale: Locale = Locale.JAPAN): String {
        val selected = backend
        check(supports(locale, selected)) { "The selected engine does not support this language" }
        // An installed navigation voice works without a reference profile.
        val bank = indexedVoice(speed)?.let(banks::playbackScope)
        if (bank != null) return "indexed:$bank"
        val profile = requireNotNull(profiles.active()) { "Create and activate a voice profile first" }
        // Legacy prepared clips remain available on a configured installation.
        check(!prefs.navigationOnly && model(selected).ready) { "No matching voice library or installed model" }
        return navigationPreparationScope(speed, locale) + ":" + profile.id + ":" + prefs.dialogueProfile + ":"
    }

    fun predictiveScopeId(speed: Int): String = PredictiveClipCodec.scopeId(predictiveScope(speed))

    /**
     * Read-only prepared lookup for the Maps boundary. It never opens the model or
     * generates audio. The selected dialogue profile supplies a safe rewritten form
     * when its existing rules accept the sentence; otherwise the original text is used.
     */
    fun predictivePrepared(rawText: String, speed: Int): PredictivePreparedAudio? {
        if (prefs.navigationOnly) return null
        if (rawText.isBlank() || speed !in 25..400) return null
        val profile = profiles.active() ?: return null
        val selected = backend
        if (!model(selected).ready) return null
        val dialogue = predictiveDialogue(rawText)
        val file = preparedPhrase(selected, profile, dialogue.text, Locale.JAPAN, speed,
            settingsFor(profile), modeFor(selected))
        if (!navigationCache.contains(file)) return null
        return PredictivePreparedAudio(file, selected.sampleRate, dialogue.text, prefs.dialogueProfile,
            dialogue.changed)
    }

    fun matches(record: RequestRecord): Boolean = record.reusable && record.language == "ja-JP" &&
        runCatching { navigationPreparationScope(record.speed) == record.scope }.getOrDefault(false)

    private fun packIdentity(
        selected: BackendId, profile: VoiceProfile, locale: Locale, speed: Int,
        settings: GenerationSettings, mode: ComputeMode
    ) = NavigationPackArchive.Identity(
        profileId = profile.id, audioHash = profile.audioHash, transcript = profile.transcript,
        backend = selected.name, modelRevision = model(selected).revision,
        synthesisConfig = selected.synthesisCacheKey(mode), language = locale.toLanguageTag(),
        speed = speed, pitch = 100, sampleRate = selected.sampleRate,
        temperature = settings.temperature, topP = settings.topP,
        profileSettings = profile.settings.toString(),
    )

    /** Export exact prepared whole utterances with the identity and checksums required for re-import. */
    fun exportPreparedNavigation(
        items: List<NavigationPreparationItem>, speed: Int, locale: Locale = Locale.JAPAN, output: OutputStream
    ): Int = worker.submit(Callable {
        require(speed in 25..400) { "Unsupported speech speed" }
        val selected = backend
        check(model(selected).ready) { "Install ${selected.label} first" }
        val profile = requireNotNull(profiles.active()) { "Create and activate a voice profile first" }
        require(supports(locale, selected)) { "The selected engine does not support this language" }
        val settings = settingsFor(profile)
        val mode = modeFor(selected)
        val identity = packIdentity(selected, profile, locale, speed, settings, mode)
        val exact = items.asSequence()
            .filter { it.context == null && (it.rate == null || it.rate == speed) }
            .map { it.text }.distinct().take(NavigationPackArchive.MAX_CLIPS + 1).toList()
        require(exact.size in 1..NavigationPackArchive.MAX_CLIPS) { "Choose 1-${NavigationPackArchive.MAX_CLIPS} exact phrases" }
        val clips = exact.mapNotNull { text ->
            val file = preparedPhrase(selected, profile, text, locale, speed, settings, mode)
            if (navigationCache.contains(file)) text to file.readBytes() else null
        }
        require(clips.isNotEmpty()) { "No exact prepared audio is available for the selected voice, speed and settings" }
        NavigationPackArchive.write(output, identity, clips)
    }).get()

    /** Materialize only an archive whose complete identity and checksums match this device and selection. */
    fun importPreparedNavigation(input: InputStream, speed: Int, locale: Locale = Locale.JAPAN,
                                 libraryProfile: String? = null, choice: NavigationLibrary.Option? = null): Int =
        worker.submit(Callable {
            require(speed in 25..400) { "Unsupported speech speed" }
            val selected = backend
            val profile = requireNotNull(profiles.active()) { "Create and activate a voice profile first" }
            require(supports(locale, selected)) { "The selected engine does not support this language" }
            val stream = input.buffered()
            stream.mark(4)
            val magic = java.io.DataInputStream(stream).readInt()
            stream.reset()
            require(libraryProfile == null || profile.id == libraryProfile) { "Voice changed. Choose the file again." }
            if (magic == NavigationLibrary.MAGIC || magic == NavigationLibrary.OPUS_MAGIC) {
                require((libraryProfile != null || selected == BackendId.FISH) && locale == Locale.JAPAN && speed == 100) {
                    "Select Japanese Fish at 100% speed for indexed audio"
                }
                return@Callable banks.install(stream, bankIdentity(profile), prefs.packLimitMiB * MIB, choice)
                    .also { if (voices.managed(profile.id)) voices.replacedByHand(profile.id) }
            }
            require(choice == null && libraryProfile == null && !prefs.navigationOnly) { "Choose an indexed .anv voice pack" }
            check(model(selected).ready) { "Install ${selected.label} first" }
            val settings = settingsFor(profile)
            val mode = modeFor(selected)
            val identity = packIdentity(selected, profile, locale, speed, settings, mode)
            NavigationPackArchive.materialize(
                stream, identity, preparedSpace(context.noBackupFilesDir),
                destinationFor = { text -> preparedPhrase(selected, profile, text, locale, speed, settings, mode) },
            )
        }).get()

    class PackRecording(val item: NavigationPreparationItem, val openWave: () -> File)

    /** Only play bytes from the selected pack. Never synthesize a replacement during review. */
    fun packRecordings(items: List<NavigationPreparationItem>, speed: Int): List<PackRecording> {
        val selected = backend
        val profile = requireNotNull(profiles.active())
        val settings = settingsFor(profile)
        val mode = modeFor(selected)
        val identity = navigationIdentity(selected, profile, Locale.JAPAN, speed, settings, mode)
        val scope = NavigationClipStore.referenceIdentity(identity.referenceId, identity.toString())
        val clips = navigationClips.entries(profile.id, NavigationClipStore.Kind.PREPARED).associateBy { it.key }
        fun checkScope() = check(navigationPreparationScope(speed) == scope) { "Voice or settings changed. Reopen review." }
        return items.mapNotNull { item ->
            if (item.context == null) {
                val file = existingOrExact(selected, profile, item.text, Locale.JAPAN, speed, settings, mode)
                if (!navigationCache.contains(file)) return@mapNotNull null
                PackRecording(item) {
                    checkScope()
                    check(navigationCache.contains(file) && file.length() <= selected.sampleRate * 60L) {
                        "Prepared recording unavailable"
                    }
                    previewWave(file.readBytes(), selected.sampleRate)
                }
            } else {
                val entry = clips[NavigationClipStore.Key(identity, item.text, item.context)] ?: return@mapNotNull null
                PackRecording(item) { checkScope(); listenToNavigationClip(entry) }
            }
        }
    }

    // A navigation voice made on this phone

    private val makerReview = NavigationReview(File(context.noBackupFilesDir, "navigation-review.json"))
    val makerInstructions by lazy {
        NavigationInstructions.parse(context.assets.open(NavigationInstructions.ASSET).bufferedReader().use { it.readText() })
    }
    fun navigationSpace(): Long = preparedSpace(context.noBackupFilesDir)
    val makerRate: Float? get() = prefs.data.getFloat("makerMsPerByte", 0f).takeIf { it > 0 }

    enum class MakerNeeds(val text: String) {
        STUDIO("Switch to Studio to make recordings."),
        ENGINE("Select Fish Audio in Settings. Navigation libraries use this engine."),
        MODEL("Install the Fish Audio model first."),
        VOICE("Create or import a voice first."),
    }

    fun makerNeeds(): MakerNeeds? = when {
        prefs.navigationOnly -> MakerNeeds.STUDIO
        backend != BackendId.FISH -> MakerNeeds.ENGINE
        !models.ready -> MakerNeeds.MODEL
        profiles.active() == null -> MakerNeeds.VOICE
        else -> null
    }

    /** Reads every saved take once. Call it off the main thread. */
    fun makerCues(texts: List<String>): List<MakerCue> {
        val profile = requireNotNull(profiles.active()) { MakerNeeds.VOICE.text }
        val installed = banks.sources(bankIdentity(profile)).orEmpty().toSet()
        val settings = settingsFor(profile)
        return texts.map { text ->
            val file = preparedPhrase(BackendId.FISH, profile, text, Locale.JAPAN, 100, settings, ComputeMode())
            if (text in installed || !navigationCache.contains(file) || file.length() > NavigationMaker.MAX_BYTES) {
                return@map MakerCue(text, file, text in installed)
            }
            val digest = file.readBytes().voiceDigest().lowercaseHex()
            MakerCue(text, file, false, file.length(), digest, digest in makerReview)
        }
    }

    fun makerListen(cue: MakerCue): File {
        val pcm = cue.file.readBytes()
        check(pcm.voiceDigest().lowercaseHex() == cue.digest) { "This recording changed. Listen to it again." }
        return previewWave(pcm, 44100)
    }

    fun makerApprove(cue: MakerCue) = makerReview.set(requireNotNull(cue.digest), true)

    /** Drop one take. The next batch makes a different one. */
    fun makerReject(cue: MakerCue) {
        makerReview.set(requireNotNull(cue.digest), false)
        check(!cue.file.exists() || cue.file.delete()) { "Could not remove this recording" }
    }

    /** Only approved audio enters the library. Installed takes stay and nothing is generated here. */
    fun makerInstall(texts: List<String>): NavigationBanks.Details = worker.submit(Callable {
        val profile = requireNotNull(profiles.active()) { MakerNeeds.VOICE.text }
        val approved = makerCues(texts).filter { it.ready }
        require(approved.isNotEmpty()) { "Approve at least one recording first" }
        val rows = approved.map {
            NavigationLibrary.Recording(it.text, NavigationVariations.forText(it.text).first(), 1, it.file)
        }
        banks.extend(bankIdentity(profile), rows, prefs.packLimitMiB * MIB) {
            if (voices.managed(profile.id)) voices.replacedByHand(profile.id)
        }
    }).get()

    fun reviewInstruction(record: RequestRecord): File {
        check(matches(record)) { "Restore the recorded voice and inference settings first" }
        val text = requireNotNull(record.text)
        val selected = backend
        val profile = requireNotNull(profiles.active())
        val settings = settingsFor(profile)
        val mode = modeFor(selected)
        val id = navigationIdentity(selected, profile, Locale.JAPAN, record.speed, settings, mode)
        check(NavigationClipStore.referenceIdentity(id.referenceId, id.toString()) == record.scope)
        val exact = existingOrExact(selected, profile, text, Locale.JAPAN, record.speed, settings, mode)
        val ordinary = cache.path(profile.id, *cacheFields(selected, profile, text, Locale.JAPAN, record.speed, settings, mode))
        val pcm = when {
            navigationCache.contains(exact) -> exact.readBytes()
            else -> navigationClips.read(NavigationLearning.key(id, text, profile.settings.toString()))
                ?: ordinary.takeIf { cache.contains(it) && it.length() <= NavigationClipStore.MAX_CLIP_BYTES }?.readBytes()
        }
        checkNotNull(pcm) { "No complete recording in this configuration. Prepare the instruction first." }
        return previewWave(pcm, selected.sampleRate)
    }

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

    private fun existingOrExact(
        selected: BackendId, profile: VoiceProfile, text: String, locale: Locale, speed: Int,
        settings: GenerationSettings, mode: ComputeMode
    ): File {
        fun path(value: String) = preparedPhrase(selected, profile, value, locale, speed, settings, mode)
        val exact = path(text)
        if (navigationCache.contains(exact) || !prefs.hybridNavigation || locale != Locale.JAPAN ||
            selected !in setOf(BackendId.FISH, BackendId.QWEN)) return exact
        val normalized = NavigationText.parse(text)?.text ?: return exact
        return if (normalized == text) exact else path(normalized).takeIf(navigationCache::contains) ?: exact
    }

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

    fun navigationPreparationScope(speed: Int, locale: Locale = Locale.JAPAN, standard: Boolean = false): String {
        val selected = backend
        val profile = requireNotNull(profiles.active()) { "Create and activate a voice profile first" }
        val identity = navigationIdentity(selected, profile, locale, speed, settingsFor(profile),
            if (standard) ComputeMode() else modeFor(selected))
        return NavigationClipStore.referenceIdentity(identity.referenceId, identity.toString())
    }

    fun prepareNavigationPack(
        job: Job, requested: List<NavigationPreparationItem>, speed: Int, expectedScope: String? = null,
        locale: Locale = Locale.JAPAN,
        exactOnly: Boolean = false,
        fresh: Boolean = false,
        progress: (NavigationPreparationProgress) -> Unit
    ): Int {
        check(!prefs.navigationOnly) { "Switch to Studio to prepare speech" }
        val phrases = requested.distinctBy { Triple(it.text, it.context, it.rate ?: speed) }
        require(phrases.size in 1..600) { "Choose between 1 and 600 phrases" }
        require(phrases.all { it.text.isNotBlank() && it.text.length <= TextToSpeech.getMaxSpeechInputLength() }) {
            "A phrase is empty or too long for Android TTS"
        }
        require(speed in 25..400) { "Unsupported speaking rate" }
        val selected = backend
        require(supports(locale, selected) && (locale == Locale.JAPAN || phrases.all { it.context == null })) {
            "The selected language does not support these navigation clips"
        }
        // An indexed library only holds standard output, whatever acceleration the user picked for live speech.
        val mode = if (fresh) ComputeMode() else modeFor(selected)
        val pack = model(selected)
        check(pack.ready) { "Install ${selected.label} first" }
        val profile = requireNotNull(profiles.active()) { "Create and activate a voice profile first" }
        val settings = settingsFor(profile)
        val identity = navigationIdentity(selected, profile, locale, speed, settings, mode)
        val scope = if (exactOnly) predictiveScope(speed, locale)
            else NavigationClipStore.referenceIdentity(identity.referenceId, identity.toString())
        check(expectedScope == null || scope == expectedScope) { "Select the original voice, engine and settings to resume" }
        val work = Callable {
            synchronized(this) { owner = job }
            val cancelled = job.inferenceStopped::get
            fun checkActive() {
                val current = if (exactOnly) predictiveScope(speed, locale)
                    else navigationPreparationScope(speed, locale, fresh)
                if (cancelled() || current != scope) {
                    throw CancellationException("Navigation preparation stopped")
                }
            }
            try {
                checkActive()
                navigationCache.discardPartialWrites()
                val model by lazy { open(selected, mode = mode) }
                val voice by lazy { model.prepare(profile, profiles, cancelled) }
                var preparation = NavigationPreparationProgress(total = phrases.size)
                val preparedKind = NavigationClipStore.Kind.PREPARED
                progress(preparation)
                for (phrase in phrases) {
                    checkActive()
                    val rate = phrase.rate ?: speed
                    require(rate in 25..400 && (phrase.context == null || rate == speed))
                    val remaining = preparedSpace(context.noBackupFilesDir)
                    val reading = if (locale == Locale.JAPAN && selected == BackendId.FISH)
                        NavigationReading.forFish(phrase.text) else phrase.text
                    val start = SystemClock.elapsedRealtime()
                    val deadline = start + phrase.timeoutMs()
                    val timedOut = { SystemClock.elapsedRealtime() >= deadline }
                    val stopClip = { cancelled() || timedOut() }
                    var written = 0L
                    var skipped = false
                    try {
                        if (phrase.context == null) {
                            // Imported, verified PC audio wins. Checking it must not consume a take.
                            if (locale == Locale.JAPAN && rate == 100 && selected == BackendId.FISH &&
                                prefs.dialogueProfile == "kaoruko") {
                                val expected = bankIdentity(profile)
                                if (banks.hasVerified(phrase.text, expected)) {
                                    preparation = preparation.checked()
                                    progress(preparation)
                                    continue
                                }
                            }
                            val path = if (exactOnly || fresh) {
                                preparedPhrase(selected, profile, phrase.text, locale, rate, settings, mode)
                            } else {
                                existingOrExact(selected, profile, phrase.text, locale, rate, settings, mode)
                            }
                            if (!navigationCache.contains(path)) {
                                check(remaining > 0) { "Prepared navigation storage is full" }
                                navigationCache.generate(path, remaining, {}, evict = false) { output ->
                                    var bytes = 0L
                                    val learned = if (fresh || reading != phrase.text) null else navigationClips.read(NavigationLearning.key(identity.copy(speed = rate), phrase.text, profile.settings.toString()))
                                    val ordinary = cache.path(profile.id, *cacheFields(selected, profile, phrase.text, locale, rate, settings, mode))
                                    val max = selected.sampleRate * 2L * 30
                                    if (learned != null) output(learned)
                                    else if (!fresh && reading == phrase.text && ordinary.length() in 1..max && cache.contains(ordinary)) {
                                        check(cache.replay(ordinary) { checkActive(); output(it) })
                                    } else synthesizePcm(model, reading, voice, settings, rate, stopClip) { pcm ->
                                        bytes += pcm.size
                                        if (bytes > selected.sampleRate * 2L * 30) throw NavigationClipLimit()
                                        output(pcm)
                                    }
                                    checkActive()
                                    if (timedOut()) throw NavigationClipLimit()
                                }
                                check(navigationCache.contains(path)) { "Could not save prepared speech within the storage limit" }
                                written = path.length()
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
                                synthesizePcm(model, reading, voice, settings, speed, stopClip, it)
                            } ?: throw NavigationClipLimit()
                            checkActive()
                            if (timedOut()) throw NavigationClipLimit()
                            check(navigationClips.put(key, preparedKind, pcm, remaining + navigationClips.stats().preparedBytes,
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
                    preparation = preparation.checked(if (written > 0) SystemClock.elapsedRealtime() - start else 0, written, skipped, skipped && timedOut())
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
        if (source.startsWith("Prepared navigation") || source.startsWith("Navigation ")) {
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
        val report = job.report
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
                check(job.playbackOnly || model(selected).ready) { "The voice model is missing or incomplete" }
                val settings = overrideSettings ?: settingsFor(profile)
                val fields = cacheFields(selected, profile, text, locale, speed, settings, mode)
                val path = if (pitch == 100) cache.path(profile.id, *fields)
                    else cache.path(profile.id, *fields, "pitch=$pitch")
                val identity by lazy { navigationIdentity(selected, profile, locale, speed, settings, mode) }
                val learnedKey by lazy { NavigationLearning.key(identity, text, profile.settings.toString()) }
                val parsed by lazy { if (locale == Locale.JAPAN) NavigationText.parse(text) else null }
                val compatible = pitch == 100 && speed in 25..400
                val modular = compatible && prefs.hybridNavigation && (selected == BackendId.FISH || selected == BackendId.QWEN)
                report?.apply {
                    voice = profile.id
                    config = selected.synthesisCacheKey(mode)
                    if (compatible && overrideSettings == null && !job.bypassCache) {
                        scope = NavigationClipStore.referenceIdentity(identity.referenceId, identity.toString())
                    }
                    parser = when {
                        locale != Locale.JAPAN -> "other language"
                        parsed != null -> "recognized"
                        else -> "unsupported"
                    }
                    reason = when {
                        job.bypassCache -> "cache bypass requested"
                        !compatible -> "incompatible pitch or rate"
                        locale != Locale.JAPAN -> "no exact match for language"
                        parsed == null -> "unsupported navigation grammar"
                        !modular -> "no exact match, modular playback off or unsupported"
                        else -> "missing complete recording"
                    }
                }
                val prepared = navigationCache.path(profile.id, model(selected).revision, *fields)
                val limit = if (job.bypassCache || job.skipWholeNavigation) 0L else prefs.cacheMb * MIB
                fun emitHit(source: String, bytes: ByteArray) {
                    if (bytes.isEmpty()) return
                    report?.apply { this.source = source; hit = true; reason = "matched" }
                    push(Event.Audio(bytes, true))
                }
                fun replay(store: AudioCache, file: File, source: String): Boolean {
                    if (!store.replay(file) { emitHit(source, it) }) return false
                    push(Event.End(source))
                    return true
                }
                val cancelled = job.inferenceStopped::get
                trace?.worker("cache-lookup")
                val sourceText = job.kaorukoSource
                if (sourceText != null && !job.bypassCache && !job.skipWholeNavigation &&
                    pitch == 100 && speed == 100 && locale == Locale.JAPAN && selected == BackendId.FISH &&
                    overrideSettings == null && prefs.dialogueProfile == "kaoruko") {
                    val hit = try {
                        banks.lookup(sourceText, bankIdentity(profile)) {
                            cancelled() || job.stopped.get()
                        }
                    } catch (_: Exception) {
                        null // Damaged or stale bank. Continue through the normal prepared lookup.
                    }
                    if (hit != null) {
                        report?.text = hit.first
                        val source = "Prepared navigation library"
                        var offset = 0
                        while (offset < hit.second.size) {
                            val end = minOf(offset + 8192, hit.second.size)
                            emitHit(source, hit.second.copyOfRange(offset, end))
                            offset = end
                        }
                        push(Event.End(source))
                        return@Runnable
                    }
                }
                if (!job.bypassCache && !job.skipWholeNavigation && pitch == 100 &&
                    replay(navigationCache, prepared, "Prepared navigation")) return@Runnable
                if (job.requirePrepared) {
                    fail(IllegalStateException("Prepared dialogue audio unavailable"))
                    return@Runnable
                }
                if (!job.bypassCache && !job.skipWholeNavigation) {
                    if (compatible && locale == Locale.JAPAN && prefs.learnedNavigationMb > 0 && prefs.autoLearn) {
                        val pcm = navigationClips.read(learnedKey)
                        if (pcm != null) {
                            emitHit("Navigation learned instruction", pcm)
                            push(Event.End("Navigation learned instruction"))
                            return@Runnable
                        }
                    }
                    if (limit > 0 && replay(cache, path, "Audio cache")) return@Runnable
                }

                val instruction = if (!job.bypassCache && modular) parsed else null
                val model by lazy {
                    trace?.worker("opening-model")
                    if (cancelled()) throw CancellationException()
                    val before = SystemClock.elapsedRealtime()
                    open(selected, mode = mode).also { report?.modelMs = SystemClock.elapsedRealtime() - before }
                }
                val reference by lazy {
                    trace?.worker("conditioning")
                    val before = SystemClock.elapsedRealtime()
                    model.prepare(profile, profiles, cancelled).also { report?.referenceMs = SystemClock.elapsedRealtime() - before }
                }
                fun generate(input: String, output: (ByteArray) -> Unit, stopped: () -> Boolean = cancelled) {
                    val activeModel = model
                    val tracedFish = trace?.let { activeTrace ->
                        (activeModel as? FishBackend)?.apply { observeNativeStage(activeTrace::native) }
                    }
                    try {
                        val voice = reference
                        trace?.worker("generating")
                        val reading = if (selected == BackendId.FISH && locale == Locale.JAPAN &&
                            (sourceText != null || job.navigationPreview || parsed != null))
                            NavigationReading.forFish(input) else input
                        synthesizePcm(activeModel, reading, voice, settings, speed, stopped, output)
                        trace?.worker("finalizing-audio")
                    } finally { tracedFish?.observeNativeStage(null) }
                }
                if (instruction != null) {
                    if (!job.skipWholeNavigation && instruction.text != text && replay(navigationCache,
                        preparedPhrase(selected, profile, instruction.text, locale, speed, settings, mode),
                        "Navigation prepared template")) return@Runnable
                    val grouped = instruction.preferPreparedTail { suffix ->
                        navigationCache.contains(preparedPhrase(selected, profile, suffix, locale, speed, settings, mode))
                    }
                    if (grouped.segments.size > 1) report?.reason = "incompatible audio boundary"
                    val learnedLimit = prefs.learnedNavigationMb * MIB
                    val assembled = NavigationSynthesis.assemble(grouped, selected.sampleRate,
                        !job.playbackOnly && job.navigationPreview && prefs.generateNavigationClips,
                        cancelled, lookup = { segment ->
                            val key = navigationKey(identity, segment)
                            val clip = navigationClips.read(key, requireReviewed = segment is NavigationSegment.Dynamic && !job.navigationPreview)
                                ?: if (segment is NavigationSegment.Fixed) {
                                val exact = preparedPhrase(selected, profile, segment.text, locale, speed, settings, mode)
                                try {
                                    if (navigationCache.contains(exact) &&
                                        exact.length() <= selected.sampleRate * 2L * NavigationSynthesis.MAX_CLIP_SECONDS) {
                                        exact.readBytes()
                                    } else null
                                } catch (_: IOException) { null }
                            } else null
                            if (clip == null && report != null) {
                                val pending = segment is NavigationSegment.Dynamic && navigationClips.read(key) != null
                                val reason = navigationMiss(segment, pending)
                                report.reason = if (report.reason == "incompatible audio boundary") reason else
                                    (report.reason.split(", ") + reason).distinct().joinToString(", ")
                            }
                            clip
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
                        val source = when {
                            assembled.generated > 0 -> "Navigation generated name"
                            instruction.segments.any { it is NavigationSegment.Dynamic } -> "Navigation cached name"
                            else -> "Navigation cached clips"
                        }
                        for (offset in assembled.pcm.indices step 8192) {
                            if (cancelled()) throw CancellationException()
                            emitHit(source, assembled.pcm.copyOfRange(offset, minOf(offset + 8192, assembled.pcm.size)))
                        }
                        push(Event.End(source))
                        return@Runnable
                    }
                }
                check(!job.playbackOnly && !prefs.navigationOnly) { "Prepared navigation audio unavailable" }
                report?.apply {
                    source = "Full inference"
                    if (scope.isNotEmpty()) {
                        val previous = history.all().firstNotNullOfOrNull { RequestHistory.mismatch(it, this) }
                        if (speed != 100 && navigationCache.contains(preparedPhrase(selected, profile, text, locale, 100, settings, mode)))
                            reason += ", different speech speed"
                        else if (previous != null) reason += ", prior request had $previous"
                        if (this.text != null && locale == Locale.JAPAN && language == "ja-JP" && prefs.autoLearn && !job.skipWholeNavigation) {
                            job.learning = NavigationLearning(learnedKey)
                        }
                    }
                }
                cache.generate(path, limit, { if (it.isNotEmpty()) push(Event.Audio(it, false)) }) { generate(text, it) }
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
            if (!job.playbackOnly && !model(selected).ready) {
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
        val playback = PlaybackBuffer(job.playback, selected.sampleRate, job.stopped::get,
            { SystemClock.elapsedRealtime() }, context.cacheDir) {
            deliver(Format(selected.sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1), it)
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
                        if (!event.cached) job.learning?.offer(event.data)
                        playback.offer(event.data, event.cached)
                    }
                    is Event.End -> {
                        if (window.remaining(SystemClock.elapsedRealtime()) == 0L) break
                        playback.finish()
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
                playback.close()
                job.learning = null
                trace?.consumer("fallback")
                cancelInference(job)
                report?.source = "Offline fallback"
                report?.hit = false
                OfflineFallback.synthesize(context, requireNotNull(target), locale, job.fallbackText ?: text,
                    speed, job.stopped::get, ::deliver)
                source = "Offline fallback"
            }
            report?.source = source
            trace?.completed(source)
            record(source, requireNotNull(window.firstMs), SystemClock.elapsedRealtime() - start)
        } finally {
            trace?.consumer("cleaning-worker")
            cancelInference(job)
            task?.cancel(false)
            playback.close()
            report?.deficitMs = playback.deficitMs
            report?.bufferedMs = playback.bufferedMs
        }
    }
}
