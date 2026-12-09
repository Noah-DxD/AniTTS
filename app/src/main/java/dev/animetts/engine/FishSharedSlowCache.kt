package dev.animetts.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

internal interface FishKvAllocation : Closeable {
    val buffer: ByteBuffer
}

/** Fixed-capacity BNSH state for the CPU GroupQueryAttention slow decoder. */
internal class FishSharedSlowCache(
    private val environment: OrtEnvironment, private val allocate: (Int) -> FishKvAllocation
) : Closeable {
    private data class State(val buffer: FloatBuffer, val tensor: OnnxTensor)

    private var states = emptyList<State>()
    private var memory: FishKvAllocation? = null
    private var pinned = emptyMap<String, OnnxTensor>()
    private var capacity = 0
    private var nextPosition: Int? = null
    private var failedOrClosed = false

    /** The caller owns [previous] and the returned session result. This cache owns the aliased tensors. */
    fun append(
        position: Int,
        previous: OrtSession.Result?,
        feeds: MutableMap<String, OnnxTensor>,
        checkCancelled: () -> Unit,
        execute: (Map<String, OnnxTensor>) -> OrtSession.Result
    ): OrtSession.Result {
        check(!failedOrClosed) { "Shared Fish KV cache is no longer usable" }
        require(position in 1 until CONTEXT) { "Fish decode position is outside the valid context" }
        check(nextPosition == null || nextPosition == position) { "Noncontiguous Fish decode position" }
        try {
            checkCancelled()
            if (position >= capacity) grow(position, previous, checkCancelled)
            states.forEachIndexed { index, state -> feeds[inputNames[index]] = state.tensor }
            return execute(pinned).also { nextPosition = position + 1 }
        } catch (error: Throwable) {
            // ORT may have updated only a subset of layers before cancellation or failure.
            failedOrClosed = true
            throw error
        }
    }

    private fun grow(position: Int, previous: OrtSession.Result?, checkCancelled: () -> Unit) {
        val newCapacity = ((position / BUCKET) + 1) * BUCKET
        val shape = longArrayOf(1, KV_HEADS.toLong(), newCapacity.toLong(), HEAD_SIZE.toLong())
        val planeBytes = KV_HEADS * newCapacity * HEAD_SIZE * Float.SIZE_BYTES
        val nextMemory = allocate(CACHE_COUNT * planeBytes)
        val next = ArrayList<State>(CACHE_COUNT)
        try {
            repeat(CACHE_COUNT) { index ->
                checkCancelled()
                val old = states.getOrNull(index)
                val source = if (old != null) old.buffer else {
                    val tensor = requireNotNull(previous) { "Fish slow decode requires a prefill result" }
                        .tensor(outputNames[index])
                    check(tensor.info.shape.contentEquals(longArrayOf(1, KV_HEADS.toLong(), position.toLong(), HEAD_SIZE.toLong()))) {
                        "Unexpected Fish prefill cache shape at position $position"
                    }
                    tensor.floatBuffer
                }
                val region = nextMemory.buffer.duplicate()
                region.position(index * planeBytes)
                region.limit((index + 1) * planeBytes)
                val buffer = region.slice().order(ByteOrder.nativeOrder()).asFloatBuffer()
                copyValidHeads(source, if (old != null) capacity else position, buffer, newCapacity, position)
                next.add(State(buffer, OnnxTensor.createTensor(environment, buffer, shape)))
            }
        } catch (error: Throwable) {
            next.forEach { it.tensor.close() }
            nextMemory.close()
            throw error
        }
        states.forEach { it.tensor.close() }
        memory?.close()
        states = next
        memory = nextMemory
        pinned = outputNames.zip(next.map { it.tensor }).toMap()
        capacity = newCapacity
    }

    override fun close() {
        failedOrClosed = true
        states.forEach { it.tensor.close() }
        states = emptyList()
        pinned = emptyMap()
        memory?.close()
        memory = null
    }

    companion object {
        private const val KV_HEADS = 8
        private const val HEAD_SIZE = 128
        private const val CACHE_COUNT = 56
        private const val BUCKET = 64
        private val inputNames = List(CACHE_COUNT) { "in_${it + 2}" }
        private val outputNames = List(CACHE_COUNT) { if (it == 0) "cat" else "cat_$it" }

        internal fun copyValidHeads(source: FloatBuffer, oldCapacity: Int, target: FloatBuffer, newCapacity: Int, valid: Int) {
            val input = source.duplicate()
            val output = target.duplicate()
            for (head in 0 until KV_HEADS) {
                input.limit(input.capacity())
                input.position(head * oldCapacity * HEAD_SIZE)
                input.limit(input.position() + valid * HEAD_SIZE)
                output.position(head * newCapacity * HEAD_SIZE)
                output.put(input)
            }
        }
    }
}
