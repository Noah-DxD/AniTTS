package dev.animetts.storage

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Android's local extractor/codec stack accepts MP3, PCM WAV and other installed codecs. */
object ReferenceAudio {
    fun decode(file: File, sampleRate: Int = ReferenceSignal.SAMPLE_RATE, normalize: Boolean = true): FloatArray {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("The recording contains no supported audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            val samples = MonoBuffer()
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                val buffer = ByteBuffer.allocateDirect(1024 * 1024)
                while (extractor.sampleTime >= 0) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    buffer.position(0)
                    buffer.limit(size)
                    samples.append(buffer, format)
                    extractor.advance()
                }
            } else {
                val codec = MediaCodec.createDecoderByType(mime)
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                    decodeTrack(codec, extractor, samples)
                } finally {
                    codec.release()
                }
            }
            val signal = ReferenceSignal.resample(samples.data.copyOf(samples.size), samples.rate, sampleRate)
            if (normalize) return ReferenceSignal.normalize(signal)
            ReferenceSignal.peak(signal)
            return signal
        } finally {
            extractor.release()
        }
    }

    private fun decodeTrack(codec: MediaCodec, extractor: MediaExtractor, samples: MonoBuffer) {
        val info = MediaCodec.BufferInfo()
        var format: MediaFormat? = null
        var sentEnd = false
        var lastProgress = SystemClock.elapsedRealtime()
        while (true) {
            check(SystemClock.elapsedRealtime() - lastProgress < 30000) { "Audio decoder stopped responding" }
            if (!sentEnd) {
                val index = codec.dequeueInputBuffer(10000)
                if (index >= 0) {
                    val input = requireNotNull(codec.getInputBuffer(index))
                    input.clear()
                    val count = extractor.readSampleData(input, 0)
                    if (count < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sentEnd = true
                    } else {
                        codec.queueInputBuffer(index, 0, count, extractor.sampleTime.coerceAtLeast(0), 0)
                        extractor.advance()
                    }
                    lastProgress = SystemClock.elapsedRealtime()
                }
            }
            val index = codec.dequeueOutputBuffer(info, 10000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = codec.outputFormat
            if (index >= 0) {
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val pcm = requireNotNull(codec.getOutputBuffer(index))
                        pcm.position(info.offset)
                        pcm.limit(info.offset + info.size)
                        samples.append(pcm, format ?: codec.outputFormat)
                    }
                } finally {
                    codec.releaseOutputBuffer(index, false)
                }
                lastProgress = SystemClock.elapsedRealtime()
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        }
    }

    private class MonoBuffer {
        var rate = 0
        var size = 0
        var data = FloatArray(65536)

        fun append(input: ByteBuffer, format: MediaFormat) {
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            require(sampleRate in 8000..192000 && (rate == 0 || rate == sampleRate)) { "Invalid or changing sample rate" }
            rate = sampleRate
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            require(channels in 1..32) { "Unsupported channel count" }
            val encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            val width = when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> 1
                AudioFormat.ENCODING_PCM_16BIT -> 2
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
                else -> throw IllegalArgumentException("Unsupported PCM encoding $encoding")
            }
            input.order(ByteOrder.LITTLE_ENDIAN)
            val frames = input.remaining() / (channels * width)
            require(input.remaining() % (channels * width) == 0) { "Incomplete PCM frame" }
            require(size + frames <= 180 * rate) { "Use a reference recording of at most three minutes" }
            if (size + frames > data.size) data = data.copyOf(maxOf(size + frames, minOf(180 * rate, data.size * 2)))
            repeat(frames) {
                var sum = 0f
                repeat(channels) {
                    sum += when (encoding) {
                        AudioFormat.ENCODING_PCM_8BIT -> ((input.get().toInt() and 255) - 128) / 128f
                        AudioFormat.ENCODING_PCM_16BIT -> input.short / 32768f
                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                            val lo = input.get().toInt() and 255
                            val mid = input.get().toInt() and 255
                            (lo or (mid shl 8) or (input.get().toInt() shl 16)) / 8388608f
                        }
                        AudioFormat.ENCODING_PCM_32BIT -> input.int / 2147483648f
                        else -> input.float
                    }
                }
                data[size++] = sum / channels
            }
        }

    }
}
