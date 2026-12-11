package dev.animetts.tts

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.roundToInt

internal fun writePcm16Wave(file: File, pcm: ByteArray, rate: Int) {
    require(pcm.size % 2 == 0 && rate > 0)
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt(pcm.size + 36)
        put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
        putInt(16)
        putShort(1)
        putShort(1)
        putInt(rate)
        putInt(rate * 2)
        putShort(2)
        putShort(16)
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(pcm.size)
    }
    file.outputStream().buffered().use { output ->
        output.write(header.array())
        output.write(pcm)
    }
}

/** Resamples to implement the requested playback speed at the codec's native output rate. */
internal class RateConverter(ratePercent: Int) {
    private val step = ratePercent.coerceIn(25, 400) / 100.0
    private var offset = 0.0
    private var previous: Short? = null

    fun convert(input: ShortArray): ByteArray {
        if (input.isEmpty()) return ByteArray(0)
        if (step == 1.0) {
            val buffer = ByteBuffer.allocate(input.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            buffer.asShortBuffer().put(input)
            return buffer.array()
        }
        val prepend = if (previous != null) 1 else 0
        val length = input.size + prepend
        val buffer = ByteBuffer.allocate((ceil(length / step).toInt() + 1) * 2).order(ByteOrder.LITTLE_ENDIAN)
        fun sample(i: Int) = if (i == 0 && prepend == 1) previous!!.toInt() else input[i - prepend].toInt()
        while (offset < length - 1) {
            val i = offset.toInt()
            val value = sample(i) + (sample(i + 1) - sample(i)) * (offset - i)
            buffer.putShort(value.roundToInt().toShort())
            offset += step
        }
        offset -= length - 1
        previous = input.last()
        return buffer.array().copyOf(buffer.position())
    }

    fun finish(): ByteArray {
        val value = previous ?: return ByteArray(0)
        previous = null
        val buffer = ByteBuffer.allocate((ceil(1 / step).toInt() + 1) * 2).order(ByteOrder.LITTLE_ENDIAN)
        while (offset < 1.0) {
            buffer.putShort(value)
            offset += step
        }
        return buffer.array().copyOf(buffer.position())
    }
}
