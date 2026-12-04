package dev.animetts.engine

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/** Split DAC for the pinned S1-mini graph. A stream owns the state of one text segment. */
internal class FishStatefulDac(
    private val environment: OrtEnvironment,
    private val session: (String) -> OrtSession,
    private val run: (
        String, OrtSession, Map<String, OnnxTensor>, () -> Boolean, Map<String, OnnxTensor>
    ) -> OrtSession.Result,
    private val checkCancelled: (() -> Boolean) -> Unit,
    private val graphTiming: ((String, Boolean, Long) -> Unit)?
) : Closeable {
    companion object {
        const val ATTENTION = "head-kv"
        const val VOCODER = "vocoder-state"
        private const val WINDOW = 128
        private const val LATENTS = "transpose_43"
        private const val WAVEFORM = "tanh"
        private val attentionNames = (0 until 8).flatMap { listOf("past_key_$it", "past_value_$it") }
    }

    private val indices = Scratch()
    private val positions = Scratch()
    private val mask = Scratch()
    private val waveform = Scratch()
    private val zeroAttention = mutableMapOf<String, OnnxTensor>()
    private val zeroVocoder = mutableMapOf<String, OnnxTensor>()
    private var initialized = false

    fun preload(cancelled: () -> Boolean) {
        checkCancelled(cancelled)
        if (initialized) return
        val head = session(ATTENTION)
        checkCancelled(cancelled)
        val vocoder = session(VOCODER)
        checkCancelled(cancelled)
        check(head.inputNames == attentionNames.toSet() + setOf("indices", "positions", "causal_window"))
        check(head.outputNames == attentionNames.map(::presentName).toSet() + LATENTS)
        val vocoderNames = vocoder.inputNames - LATENTS
        check(LATENTS in vocoder.inputNames && vocoderNames.size == 20 && vocoderNames.all { it.startsWith("past_") })
        check(vocoder.outputNames == vocoderNames.map(::presentName).toSet() + WAVEFORM)

        try {
            for (name in attentionNames) {
                val shape = if (name.startsWith("past_key_")) longArrayOf(1, 16, 64, 0) else longArrayOf(1, 16, 0, 64)
                zeroAttention[name] = zeroTensor(shape)
            }
            val inputs = vocoder.inputInfo
            for (name in vocoderNames) {
                val info = inputs.getValue(name).info as TensorInfo
                val shape = info.shape
                check(info.type == OnnxJavaType.FLOAT && shape.size == 3 && shape[0] == 1L)
                check(shape[1] in 1..1024 && shape[2] in 1..128) { "Unexpected vocoder history shape" }
                zeroVocoder[name] = zeroTensor(shape)
            }
            initialized = true
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun zeroTensor(shape: LongArray): OnnxTensor {
        val bytes = shape.fold(Float.SIZE_BYTES.toLong()) { n, dimension -> n * dimension }.toInt()
        val zero = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).asFloatBuffer()
        return OnnxTensor.createTensor(environment, zero, shape)
    }

    private fun presentName(past: String) = "present_" + past.removePrefix("past_")

    private fun stateInputs(initial: Map<String, OnnxTensor>, previous: OrtSession.Result?): HashMap<String, OnnxTensor> {
        if (previous == null) return HashMap(initial)
        return HashMap<String, OnnxTensor>(initial.size + 4).apply {
            initial.keys.forEach { put(it, previous.tensor(presentName(it))) }
        }
    }

    inner class Stream : Closeable {
        private var attention: OrtSession.Result? = null
        private var vocoder: OrtSession.Result? = null
        private var emitted = 0

        fun decode(frames: List<LongArray>, cancelled: () -> Boolean, pcm: (ShortArray) -> Unit) {
            preload(cancelled)
            val count = frames.size
            check(count > 0 && emitted + count <= CONTEXT)
            val keys = minOf(WINDOW, emitted) + count
            val firstKey = emitted - (keys - count)
            val started = if (graphTiming == null) 0L else System.nanoTime()
            val codeBuffer = indices.view(BOOKS * count * Long.SIZE_BYTES).asLongBuffer()
            for (book in 1..BOOKS) for (frame in frames) codeBuffer.put(frame[book])
            codeBuffer.flip()
            val positionBuffer = positions.view(count * Long.SIZE_BYTES).asLongBuffer()
            for (i in 0 until count) positionBuffer.put((emitted + i).toLong())
            positionBuffer.flip()
            val maskBuffer = mask.view(count * keys)
            for (query in emitted until emitted + count) {
                for (key in firstKey until firstKey + keys) {
                    maskBuffer.put(if (key <= query && query - key < WINDOW) 1.toByte() else 0.toByte())
                }
            }
            maskBuffer.flip()
            graphTiming?.invoke("dac_tensor_setup_total", false, System.nanoTime() - started)

            val prevAttention = attention
            val headInputs = stateInputs(zeroAttention, prevAttention)
            val newFrames = count.toLong()
            OnnxTensor.createTensor(environment, codeBuffer, longArrayOf(1, BOOKS.toLong(), newFrames)).use { codes ->
                OnnxTensor.createTensor(environment, positionBuffer, longArrayOf(newFrames)).use { position ->
                    OnnxTensor.createTensor(environment, maskBuffer, longArrayOf(1, 1, newFrames, keys.toLong()), OnnxJavaType.BOOL).use { causal ->
                        headInputs["indices"] = codes
                        headInputs["positions"] = position
                        headInputs["causal_window"] = causal
                        attention = run(ATTENTION, session(ATTENTION), headInputs, cancelled, emptyMap())
                    }
                }
            }
            prevAttention?.close()

            val prevVocoder = vocoder
            val vocoderInputs = stateInputs(zeroVocoder, prevVocoder).apply {
                put(LATENTS, requireNotNull(attention).tensor(LATENTS))
            }
            val samples = count * SAMPLES_PER_FRAME
            val output = waveform.view(samples * Float.SIZE_BYTES).asFloatBuffer()
            OnnxTensor.createTensor(environment, output, longArrayOf(1, 1, samples.toLong())).use { audio ->
                vocoder = run(VOCODER, session(VOCODER), vocoderInputs, cancelled, mapOf(WAVEFORM to audio))
            }
            prevVocoder?.close()
            checkCancelled(cancelled)
            val block = profileFish(graphTiming, "dac_pcm_convert_total") { pcm16Block(output) }
            checkCancelled(cancelled)
            emitted += count
            profileFish(graphTiming, "pcm_delivery_total") { pcm(block) }
        }

        override fun close() {
            attention?.close()
            vocoder?.close()
            attention = null
            vocoder = null
        }
    }

    override fun close() {
        zeroAttention.values.forEach { it.close() }
        zeroVocoder.values.forEach { it.close() }
        zeroAttention.clear()
        zeroVocoder.clear()
        initialized = false
    }

    private class Scratch {
        private var buffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())

        fun view(bytes: Int): ByteBuffer {
            if (buffer.capacity() < bytes) {
                buffer = ByteBuffer.allocateDirect(maxOf(bytes, buffer.capacity() * 2)).order(ByteOrder.nativeOrder())
            }
            buffer.clear()
            buffer.limit(bytes)
            return buffer
        }
    }
}

internal fun OrtSession.Result.tensor(name: String): OnnxTensor = get(name).get() as OnnxTensor

internal fun pcm16Block(wave: FloatBuffer): ShortArray = ShortArray(wave.remaining()) {
    val value = wave.get()
    check(value.isFinite()) { "DAC returned a non-finite sample" }
    (value.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
}

/** Timing labels ending in _total are envelopes and can include named ONNX runs. */
internal inline fun <T> profileFish(
    noinline timing: ((String, Boolean, Long) -> Unit)?, phase: String, operation: () -> T
): T {
    if (timing == null) return operation()
    val start = System.nanoTime()
    return try {
        operation()
    } finally {
        timing(phase, false, System.nanoTime() - start)
    }
}
