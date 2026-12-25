package dev.animetts.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import java.util.concurrent.CancellationException

/**
 * S1-mini single-stream CPU engine. The caller may cancel from another thread.
 * Model copies, paths and phoneme dictionaries are never fetched during synthesis.
 */
class FishEngine(
    private val modelDir: File,
    private val threads: Int,
    private val spinMicros: Int = 0,
    private val statefulDecoderDir: File? = null,
    private val slowDecodeProfile: File? = null,
    private val compactSlowDecode: File? = null,
    private val sharedSlowDecode: File? = null,
    private var vocoderArena: Boolean = false,
    private val graphTiming: ((graph: String, sessionLoad: Boolean, elapsedNanos: Long) -> Unit)? = null
) : Closeable {
    private val environment = OrtEnvironment.getEnvironment()
    private val tokenizer = FishTokenizer(modelDir)
    private val sessions = mutableMapOf<String, OrtSession>()
    private val cancellationLock = Any()
    private var active: OrtSession.RunOptions? = null
    private var closed = false
    private var lastVoice: LongArray? = null
    private var cachedVoice: OrtSession.Result? = null
    private var vocoderProfile: File? = null
    internal var offlineDecode = false
    // Desktop workers can opt individual graphs into a provider before the session is opened.
    internal var configureSession: ((String, OrtSession.SessionOptions) -> Unit)? = null
    internal var nativeStageObserver: ((name: String?, opening: Boolean) -> Unit)? = null
    internal var acousticFrameObserver: ((LongArray) -> Unit)? = null
    internal var allocateSharedSlowCache: ((Int) -> FishKvAllocation)? = null
    private val statefulDac = statefulDecoderDir?.let {
        FishStatefulDac(environment, ::session, ::run, ::checkCancelled, graphTiming)
    }

    private fun createSession(name: String): OrtSession {
        check(!closed) { "Engine is closed" }
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(threads.coerceAtLeast(1))
            options.setInterOpNumThreads(1)
            options.addConfigEntry("session.intra_op.allow_spinning", if (spinMicros > 0) "1" else "0")
            if (spinMicros > 0) options.addConfigEntry("session.intra_op.spin_duration_us", spinMicros.toString())
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // Sequence shapes change every step. Only the opt-in stateful vocoder can retain an arena.
            options.setMemoryPatternOptimization(false)
            options.setCPUArenaAllocator(name == FishStatefulDac.VOCODER && vocoderArena)
            if (name == "slow_decode") slowDecodeProfile?.let { options.enableProfiling(it.absolutePath) }
            if (name == FishStatefulDac.VOCODER) vocoderProfile?.let { options.enableProfiling(it.absolutePath) }
            val started = if (graphTiming != null) System.nanoTime() else 0L
            val graph = when (name) {
                FishStatefulDac.ATTENTION, FishStatefulDac.VOCODER -> File(requireNotNull(statefulDecoderDir), "$name.onnx")
                "slow_decode" -> sharedSlowDecode ?: compactSlowDecode ?: File(modelDir, "$name.onnx")
                else -> File(modelDir, "$name.onnx")
            }
            observeNativeStage(name, opening = true) {
                configureSession?.invoke(name, options)
                environment.createSession(graph.absolutePath, options)
            }.also {
                graphTiming?.invoke(name, true, System.nanoTime() - started)
            }
        }
    }

    private fun session(name: String) = sessions.getOrPut(name) { createSession(name) }

    @Synchronized
    internal fun finishSlowDecodeProfile(): File {
        check(slowDecodeProfile != null)
        return File(sessions.getValue("slow_decode").endProfiling()).also { check(it.isFile) }
    }

    @Synchronized
    internal fun configureVocoderProbe(arena: Boolean, profile: File?) {
        check(statefulDac != null && FishStatefulDac.VOCODER !in sessions)
        vocoderArena = arena
        vocoderProfile = profile
    }

    @Synchronized
    internal fun finishVocoderProfile(): File {
        check(vocoderProfile != null)
        return File(sessions.getValue(FishStatefulDac.VOCODER).endProfiling()).also { check(it.isFile) }
    }

    @Synchronized
    fun preload(cancelled: () -> Boolean = { false }) {
        listOf("slow_prefill", "slow_decode", "fast_prefill", "fast_decode").forEach {
            checkCancelled(cancelled)
            session(it)
        }
        checkCancelled(cancelled)
        if (statefulDac != null) statefulDac.preload(cancelled) else session("dac_decoder")
    }

    fun cancel() {
        synchronized(cancellationLock) { active?.setTerminate(true) }
    }

    private fun checkCancelled(cancelled: () -> Boolean) {
        if (cancelled() || Thread.currentThread().isInterrupted) throw CancellationException("Speech cancelled")
    }

    private inline fun <T> observeNativeStage(name: String, opening: Boolean, action: () -> T): T {
        val observer = nativeStageObserver ?: return action()
        observer(name, opening)
        return try { action() } finally { observer(null, opening) }
    }

    private fun run(
        name: String,
        session: OrtSession,
        inputs: Map<String, OnnxTensor>,
        cancelled: () -> Boolean,
        pinnedOutputs: Map<String, OnnxTensor> = emptyMap()
    ): OrtSession.Result = OrtSession.RunOptions().use { options ->
        synchronized(cancellationLock) {
            checkCancelled(cancelled)
            active = options
        }
        val started = if (graphTiming != null) System.nanoTime() else 0L
        try {
            observeNativeStage(name, opening = false) {
                if (pinnedOutputs.isEmpty()) session.run(inputs, options)
                else session.run(inputs, session.outputNames - pinnedOutputs.keys, pinnedOutputs, options)
            }
        } finally {
            synchronized(cancellationLock) { active = null }
            graphTiming?.invoke(name, false, System.nanoTime() - started)
        }
    }

    private fun longTensor(data: LongArray, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(environment, LongBuffer.wrap(data), shape)

    private fun emptyCache(width: Long): OnnxTensor {
        val empty = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()).asFloatBuffer()
        return OnnxTensor.createTensor(environment, empty, longArrayOf(1, 8, 0, width))
    }

    private fun prefill(
        tokens: LongArray, past: OnnxTensor, cancelled: () -> Boolean, phase: String
    ): OrtSession.Result = profileFish(graphTiming, phase) {
        val length = tokens.size / (BOOKS + 1)
        longTensor(tokens, 1, BOOKS + 1L, length.toLong()).use { input ->
            ar("slow_prefill", input, LongArray(length) { it.toLong() }, null, past, cancelled)
        }
    }

    private fun selectVoice(prefix: LongArray): Boolean {
        if (lastVoice?.contentEquals(prefix) == true) return true
        cachedVoice?.close()
        cachedVoice = null
        lastVoice = prefix
        return false
    }

    /** Build a reusable reference-only attention state without processing a target utterance.
     * The cap bounds additional native KV storage to about 224 MiB at 1024 positions.
     */
    @Synchronized
    fun prepareVoice(references: List<Reference>, cancelled: () -> Boolean = { false }) {
        references.forEach(::referenceValid)
        val prefix = referencePrefix(tokenizer, references)
        selectVoice(prefix)
        if (cachedVoice == null && prefix.size / (BOOKS + 1) <= MAX_CACHED_PREFIX) {
            emptyCache(128).use { past -> cachedVoice = prefill(prefix, past, cancelled, "reference_prefill_total") }
        }
    }

    @Synchronized
    fun encode(samples: FloatArray, cancelled: () -> Boolean = { false }): Array<IntArray> {
        require(samples.isNotEmpty()) { "Empty reference recording" }
        checkCancelled(cancelled)
        return profileFish(graphTiming, "reference_encode_total") {
            // Owned only during reference creation. Drop encoder weights and large workspaces
            // before loading the autoregressive model for navigation.
            createSession("dac_encoder").use { encoder ->
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(samples), longArrayOf(1, 1, samples.size.toLong())).use { audio ->
                    run("dac_encoder", encoder, mapOf("audio" to audio), cancelled).use { result ->
                        checkCancelled(cancelled)
                        val indices = result.tensor("indices")
                        val frames = result.tensor("indices_lens").longBuffer.get(0).toInt()
                        val shape = indices.info.shape
                        require(shape.size == 3 && shape[1] == BOOKS.toLong() && frames in 1..shape[2].toInt())
                        val codes = indices.longBuffer
                        Array(BOOKS) { b -> IntArray(frames) { t -> codes[b * shape[2].toInt() + t].toInt() } }
                    }
                }
            }
        }
    }

    @Synchronized
    fun synthesize(
        text: String,
        references: List<Reference>,
        settings: GenerationSettings,
        cancelled: () -> Boolean,
        pcm: (ShortArray) -> Unit
    ) {
        require(text.isNotBlank()) { "Empty synthesis request" }
        require(references.isNotEmpty()) { "Select a reference voice" }
        references.forEach(::referenceValid)
        val prefix = referencePrefix(tokenizer, references)
        var recurring = selectVoice(prefix)
        val random = settings.seed?.let(::Random) ?: Random()
        for (segment in splitText(text)) {
            checkCancelled(cancelled)
            val ids = tokenizer.encode(segment)
            generate(prefix, ids, recurring, Sampler(settings, random), cancelled, pcm)
            recurring = true
        }
    }

    private fun generate(
        prefix: LongArray, ids: IntArray, recurring: Boolean, sampler: Sampler,
        cancelled: () -> Boolean, pcm: (ShortArray) -> Unit
    ) {
        val prefixLength = prefix.size / (BOOKS + 1)
        val length = prefixLength + ids.size
        require(length < CONTEXT - 1)
        val frames = ArrayList<LongArray>()
        val past = emptyCache(128)
        val stream = statefulDac?.Stream()
        val shared = sharedSlowDecode?.let { FishSharedSlowCache(environment, checkNotNull(allocateSharedSlowCache)) }
        var slow: OrtSession.Result? = null
        try {
            // S1's prefill only accepts empty KV inputs. For a short target we can append
            // its text IDs to the immutable reference cache with the single-step graph.
            // Longer targets use parallel prefill. Never cache activations computed with
            // target text: dynamic quantization can depend on the complete prefill input.
            val usePrefix = recurring && prefixLength in 1..MAX_CACHED_PREFIX && ids.size in 1..MAX_CACHED_TARGET
            if (usePrefix) {
                if (cachedVoice == null) cachedVoice = prefill(prefix, past, cancelled, "reference_prefill_total")
                profileFish(graphTiming, "cached_target_append_total") {
                    for ((index, id) in ids.withIndex()) {
                        val row = LongArray(BOOKS + 1)
                        row[0] = id.toLong()
                        val previous = slow
                        longTensor(row, 1, BOOKS + 1L, 1).use { input ->
                            slow = ar("slow_decode", input, longArrayOf((prefixLength + index).toLong()),
                                previous ?: cachedVoice, past, cancelled, shared)
                        }
                        previous?.close()
                    }
                }
            } else {
                slow = prefill(appendTarget(prefix, ids), past, cancelled, "reference_target_prefill_total")
            }
            var emitted = 0
            var generated = 0
            fun emit() {
                if (stream == null) decode(frames, emitted, cancelled, pcm)
                else {
                    stream.decode(frames, cancelled, pcm)
                    frames.clear()
                }
                emitted = generated
            }
            val firstBlock = if (usePrefix) 4 else 8
            // Batch jobs need only the final waveform. Skip repeated causal prefix decoding.
            var nextEmission = if (offlineDecode && stream == null) CONTEXT else firstBlock
            while (length + generated < CONTEXT) {
                checkCancelled(cancelled)
                val state = checkNotNull(slow)
                val logits = state.tensor("linear_140").floatBuffer
                val semantic = sampler.sample(logits, tokenizer.semanticStart, 4096, 0, tokenizer.end,
                    logitOffset = if (compactSlowDecode != null && logits.limit() == COMPACT_LOGITS) COMPACT_OFFSET else 0)
                if (semantic == tokenizer.end) {
                    check(generated > 0) { "The model returned an empty utterance" }
                    if (emitted < generated) emit()
                    return
                }
                val frame = profileFish(graphTiming, "acoustic_residuals_total") {
                    residuals(state.tensor("slice_58"), semantic, sampler, cancelled)
                }
                acousticFrameObserver?.invoke(frame)
                frames.add(frame)
                generated++
                sampler.remember(frame)
                if (generated == nextEmission) {
                    emit()
                    nextEmission += if (emitted == firstBlock) 20 else 40
                }
                longTensor(frame, 1, BOOKS + 1L, 1).use { input ->
                    slow = ar("slow_decode", input, longArrayOf((length + generated - 1).toLong()),
                        state, past, cancelled, shared)
                }
                state.close()
            }
            error("The model reached its context limit before ending the utterance")
        } finally {
            stream?.close()
            slow?.close()
            shared?.close()
            past.close()
        }
    }

    /** Feed identical acoustic-code fixtures through either configured decoder. */
    @Synchronized
    fun decodeAcousticCodes(
        codes: Array<IntArray>, chunkSizes: IntArray, cancelled: () -> Boolean = { false }, pcm: (ShortArray) -> Unit
    ) {
        val frameCount = codes.firstOrNull()?.size ?: 0
        require(codes.size == BOOKS && frameCount in 1..CONTEXT && codes.all { it.size == frameCount })
        require(chunkSizes.isNotEmpty() && chunkSizes.all { it in 1..frameCount } &&
            chunkSizes.sumOf(Int::toLong) == frameCount.toLong())
        codes.forEachIndexed { index, book ->
            require(book.all { it in 0 until (if (index == 0) 4096 else 1024) })
        }
        val frames = List(frameCount) { index ->
            LongArray(BOOKS + 1) { book -> if (book == 0) 0 else codes[book - 1][index].toLong() }
        }
        val stream = statefulDac?.Stream()
        try {
            var start = 0
            for (count in chunkSizes) {
                val end = start + count
                if (stream == null) decode(frames.subList(0, end), start, cancelled, pcm)
                else stream.decode(frames.subList(start, end), cancelled, pcm)
                start = end
            }
        } finally {
            stream?.close()
        }
    }

    private fun residuals(
        hidden: OnnxTensor, semantic: Int, sampler: Sampler, cancelled: () -> Boolean
    ): LongArray {
        val frame = LongArray(BOOKS + 1)
        frame[0] = semantic.toLong()
        frame[1] = (semantic - tokenizer.semanticStart).toLong()
        emptyCache(64).use { empty ->
            var state = ar("fast_prefill", hidden, longArrayOf(0), null, empty, cancelled)
            try {
                for (book in 1 until BOOKS) {
                    val previous = state
                    longTensor(longArrayOf(frame[book]), 1).use { input ->
                        state = ar("fast_decode", input, longArrayOf(book.toLong()), previous, empty, cancelled)
                    }
                    previous.close()
                    frame[book + 1] = sampler.sample(state.tensor("linear_20").floatBuffer, 0, 1024, book + 1).toLong()
                }
            } finally {
                state.close()
            }
        }
        return frame
    }

    private fun ar(
        name: String, input: OnnxTensor, positions: LongArray, previous: OrtSession.Result?,
        empty: OnnxTensor, cancelled: () -> Boolean, shared: FishSharedSlowCache? = null
    ): OrtSession.Result {
        checkCancelled(cancelled)
        val graph = session(name)
        val started = if (graphTiming == null) 0L else System.nanoTime()
        return longTensor(positions, positions.size.toLong()).use { position ->
            val inputs = hashMapOf("in_0" to input, "in_1" to position)
            if (shared != null) {
                return@use shared.append(positions.single().toInt(), previous, inputs, { checkCancelled(cancelled) }) { pinned ->
                    graphTiming?.invoke("ar_input_setup_total", false, System.nanoTime() - started)
                    run(name, graph, inputs, cancelled, pinned)
                }
            }
            for (i in 0 until if (name.startsWith("slow")) 56 else 8) {
                val outputName = if (i == 0) "cat" else "cat_$i"
                inputs["in_${i + 2}"] = previous?.tensor(outputName) ?: empty
            }
            graphTiming?.invoke("ar_input_setup_total", false, System.nanoTime() - started)
            run(name, graph, inputs, cancelled)
        }
    }

    private fun decode(frames: List<LongArray>, emitted: Int, cancelled: () -> Boolean, pcm: (ShortArray) -> Unit) {
        checkCancelled(cancelled)
        // The export has no decoder-state inputs. Re-decode the causal prefix, emit only its
        // new suffix. Sentence segmentation bounds the typical size of a navigation prefix.
        val count = frames.size
        val input = profileFish(graphTiming, "dac_tensor_setup_total") {
            val indices = LongArray(BOOKS * count) { i -> frames[i % count][1 + i / count] }
            longTensor(indices, 1, BOOKS.toLong(), count.toLong())
        }
        input.use { tensor ->
            run("dac_decoder", session("dac_decoder"), mapOf("indices" to tensor), cancelled).use { result ->
                val block = profileFish(graphTiming, "dac_pcm_convert_total") {
                    val wave = result.tensor("tanh").floatBuffer
                    check(wave.remaining() == count * SAMPLES_PER_FRAME) { "Unexpected DAC sample count" }
                    wave.position(emitted * SAMPLES_PER_FRAME)
                    pcm16Block(wave)
                }
                checkCancelled(cancelled)
                profileFish(graphTiming, "pcm_delivery_total") { pcm(block) }
            }
        }
    }

    @Synchronized
    override fun close() {
        statefulDac?.close()
        sessions.values.forEach { it.close() }
        sessions.clear()
        cachedVoice?.close()
        cachedVoice = null
        lastVoice = null
        closed = true
    }

    companion object {
        const val SAMPLE_RATE = 44100
        internal const val COMPACT_OFFSET = 151616
        internal const val COMPACT_LOGITS = 4160
        private const val MAX_CACHED_PREFIX = 1024
        private const val MAX_CACHED_TARGET = 8
    }
}

/** Split long input at existing boundaries, preserving every character and surrogate pair. */
internal fun splitText(text: String): List<String> {
    val chunks = ArrayList<String>()
    var start = 0
    while (text.length - start > 180) {
        val limit = start + 180
        val punctuation = (limit - 1 downTo start + 40).firstOrNull { text[it] in "。！？.!?\n" }
        val whitespace = (limit - 1 downTo start + 40).firstOrNull { text[it].isWhitespace() }
        var end = (punctuation ?: whitespace)?.plus(1) ?: limit
        if (text[end - 1].isHighSurrogate()) end--
        chunks.add(text.substring(start, end))
        start = end
    }
    if (start < text.length) chunks.add(text.substring(start))
    return chunks.filter { it.isNotBlank() }
}
