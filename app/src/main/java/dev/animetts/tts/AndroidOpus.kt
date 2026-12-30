package dev.animetts.tts

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/** Optional decoder for the desktop packer's fixed-rate packets. Android still demuxes Ogg. */
internal object OpusPackets {
    val available = try {
        System.loadLibrary("anitts_opus")
        true
    } catch (_: UnsatisfiedLinkError) { false }
    val decoded = AtomicLong()
    private external fun unpack(data: ByteBuffer, packets: Int): ShortArray?

    fun read(input: MediaExtractor, expected: Int, skip: Int): ShortArray? {
        val max = (expected + skip + 960) / 960
        val data = ByteBuffer.allocateDirect(max * 240)
        var count = 0
        while (input.sampleSize >= 0) {
            if (count >= max || input.sampleSize != 240L) return null
            data.clear()
            if (input.readSampleData(data, count * 240) != 240) return null
            count++
            if (!input.advance()) break
        }
        if (count * 960 - skip !in expected - 1..expected + 960) return null
        return unpack(data, count)?.also { decoded.incrementAndGet() }
    }
}

/** Decode one verified ANV3 payload on the lookup worker. No files or network sources. */
internal object AndroidOpus : OpusDecoder {
    // Lookup and pipe-open both verify the stored bytes. Reuse the decode between them.
    private val cache = object : android.util.LruCache<String, ByteArray>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    fun clear() = cache.evictAll()

    private class Bytes(private val data: ByteArray) : MediaDataSource() {
        override fun getSize() = data.size.toLong()
        override fun close() = Unit
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (position < 0 || position >= data.size) return -1
            val start = position.toInt()
            val n = minOf(size, data.size - start)
            data.copyInto(buffer, offset, start, start + n)
            return n
        }
    }

    override fun decode(encoded: ByteArray, pcmBytes: Int): ByteArray {
        require(pcmBytes in 2..2_646_000 && pcmBytes % 2 == 0)
        val key = "${encoded.voiceDigest().lowercaseHex()}:$pcmBytes"
        cache.get(key)?.let { return it }
        val fast = OpusPackets.available && encoded.size >= 47 &&
            encoded[36].toInt() == 1 && encoded[44].toInt() == 0 && encoded[45].toInt() == 0
        val decoded = if (fast) extract(encoded, pcmBytes / 2, true) else null
        return (decoded ?: checkNotNull(extract(encoded, pcmBytes / 2, false))).also { cache.put(key, it) }
    }

    private fun extract(encoded: ByteArray, frames: Int, fast: Boolean): ByteArray? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(Bytes(encoded))
            require(extractor.trackCount == 1)
            val format = extractor.getTrackFormat(0)
            require(format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_OPUS &&
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
            extractor.selectTrack(0)
            if (fast) {
                val skip = (encoded[38].toInt() and 255) or ((encoded[39].toInt() and 255) shl 8)
                if (skip > 960) return null
                val samples = OpusPackets.read(extractor, (frames * 160 + 146) / 147, skip) ?: return null
                return resample(samples, skip, samples.size - skip, frames)
            }
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                return pump(extractor, codec, frames)
            } finally { codec.release() }
        } finally { extractor.release() }
    }

    private fun pump(input: MediaExtractor, codec: MediaCodec, frames: Int): ByteArray {
        val info = MediaCodec.BufferInfo()
        val expected = (frames * 160 + 146) / 147
        // At most one extra 20 ms frame of end padding. Never expand unbounded input.
        val samples = ShortArray(expected + 960)
        var count = 0
        var channels = 1
        var ended = false
        val deadline = SystemClock.elapsedRealtime() + 3000
        while (true) {
            check(SystemClock.elapsedRealtime() < deadline) { "Opus decoding timed out" }
            // Fill the available slots before waiting for output. Waiting for each
            // 20 ms packet individually starves codecs that buffer several packets.
            var queued = 0
            while (!ended && queued < 8) {
                val slot = codec.dequeueInputBuffer(0)
                if (slot < 0) break
                queued++
                val bytes = input.readSampleData(requireNotNull(codec.getInputBuffer(slot)), 0)
                if (bytes < 0) {
                    codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    ended = true
                } else {
                    codec.queueInputBuffer(slot, 0, bytes, input.sampleTime, 0)
                    input.advance()
                }
            }
            val slot = codec.dequeueOutputBuffer(info, if (queued > 0) 0L else 1000L)
            if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                require(channels in 1..2 && format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == 48000)
                require(!format.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
            }
            if (slot < 0) continue
            try {
                if (info.size > 0) {
                    val data = requireNotNull(codec.getOutputBuffer(slot)).order(ByteOrder.LITTLE_ENDIAN)
                    data.position(info.offset)
                    data.limit(info.offset + info.size)
                    val n = info.size / (2 * channels)
                    require(n * 2 * channels == info.size && count + n <= samples.size)
                    if (channels == 1) {
                        data.asShortBuffer().get(samples, count, n)
                        count += n
                    } else repeat(n) {
                        samples[count++] = data.short
                        data.short // dual mono
                    }
                }
            } finally { codec.releaseOutputBuffer(slot, false) }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        // Opus is 48 kHz. Keep the existing 44.1 kHz PCM contract and exact duration.
        require(count >= expected - 1 && count > 0) { "Truncated Opus recording" }
        return resample(samples, 0, count, frames)
    }

    private fun resample(samples: ShortArray, skip: Int, count: Int, frames: Int): ByteArray {
        require(count > 0)
        val output = ByteArray(frames * 2)
        repeat(frames) { i ->
            val scaled = i * 160
            val j = minOf(scaled / 147, count - 1)
            val part = scaled % 147
            val a = samples[skip + j].toInt()
            val b = samples[skip + minOf(j + 1, count - 1)].toInt()
            val value = a + (b - a) * part / 147
            output[2 * i] = value.toByte()
            output[2 * i + 1] = (value shr 8).toByte()
        }
        return output
    }
}
