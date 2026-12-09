package dev.animetts.engine.pocket

import dev.animetts.engine.GenerationSettings
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CancellationException

/** Native CPU session for the pinned Japanese Pocket and Qwen GGUF pairs, with UTF-8 inputs. */
class PocketEngine(
    backbone: File, codec: File, threads: Int, private val qwen: Boolean, buffered: Boolean,
    qwenCausal: Boolean = false
) : Closeable {
    private val lifetime = Any()
    val cpuThreads = nativeCpuThreads(threads.coerceAtLeast(1))
    private var handle = nativeOpenModel(
        backbone.absolutePath.encodeToByteArray(), codec.absolutePath.encodeToByteArray(),
        cpuThreads, qwen, buffered, qwenCausal
    )

    // The call gate protects the single native inference slot. Cancellation uses a separate
    // lock so Android can stop a running request while the synthesis thread owns this gate.
    private fun start(cancelled: () -> Boolean): Long = synchronized(lifetime) {
        check(handle != 0L) { "Pocket engine is closed" }
        nativeArm(handle)
        checkCancelled(cancelled)
        handle
    }

    @Synchronized
    fun prepare(samples: FloatArray, sampleRate: Int, transcript: String, path: File, cancelled: () -> Boolean) {
        require(samples.isNotEmpty() && sampleRate > 0)
        require(!qwen || transcript.isNotBlank()) { "Qwen voice conditioning needs the exact reference transcript" }
        val h = start(cancelled)
        val parent = requireNotNull(path.absoluteFile.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val staging = File.createTempFile("pocket-", ".gguf", parent)
        try {
            nativePrepare(h, samples, sampleRate, transcript.encodeToByteArray(), staging.absolutePath.encodeToByteArray())
            checkCancelled(cancelled)
            Files.move(staging.toPath(), path.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staging.delete()
        }
    }

    @Synchronized
    fun synthesize(text: String, condition: File, settings: GenerationSettings,
                   cancelled: () -> Boolean, pcm: (ShortArray) -> Unit) {
        val h = start(cancelled)
        val target = if (qwen) text else PocketText.normalize(text)
        require(target.isNotBlank()) { "Empty synthesis target" }
        nativeRun(h, target.encodeToByteArray(), condition.absolutePath.encodeToByteArray(),
            settings.seed ?: -1L, Sink(cancelled, pcm))
        checkCancelled(cancelled)
    }

    fun cancel() = synchronized(lifetime) { if (handle != 0L) nativeCancel(handle) }

    @Synchronized
    override fun close() = synchronized(lifetime) {
        if (handle != 0L) {
            nativeClose(handle)
            handle = 0L
        }
    }

    private fun checkCancelled(cancelled: () -> Boolean) {
        if (cancelled()) throw CancellationException("Pocket synthesis cancelled")
    }

    private class Sink(val cancelled: () -> Boolean, val pcm: (ShortArray) -> Unit) {
        @Suppress("unused") fun stopped(): Boolean = cancelled()
        @Suppress("unused") fun receive(samples: ShortArray) { if (!cancelled()) pcm(samples) }
    }

    private external fun nativeCpuThreads(requested: Int): Int
    private external fun nativeOpenModel(
        backbone: ByteArray, codec: ByteArray, threads: Int, qwen: Boolean, buffered: Boolean, qwenCausal: Boolean
    ): Long
    private external fun nativeArm(handle: Long)
    private external fun nativeCancel(handle: Long)
    private external fun nativeClose(handle: Long)
    private external fun nativePrepare(handle: Long, samples: FloatArray, rate: Int, transcript: ByteArray, path: ByteArray)
    private external fun nativeRun(handle: Long, text: ByteArray, path: ByteArray, seed: Long, sink: Sink)

    companion object {
        const val SAMPLE_RATE = 24000
        init { System.loadLibrary("animetts_pocket") }
    }
}
