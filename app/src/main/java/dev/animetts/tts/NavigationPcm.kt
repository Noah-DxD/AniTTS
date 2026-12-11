package dev.animetts.tts

import java.util.concurrent.CancellationException
import kotlin.math.abs

/** Joins complete navigation clauses at pauses. PCM is little-endian, signed 16-bit mono. */
internal object NavigationPcm {
    data class Clip(val pcm: ByteArray, val sampleRate: Int)

    private const val BYTES_PER_SAMPLE = 2
    private const val MAX_CLIPS = 8
    private const val MAX_SECONDS = 30
    private const val QUIET_PEAK = 128
    private const val RAMP_PEAK = 512
    private const val RAMP_POWER_RATIO = 64.0
    private const val ACTIVE_FLOOR = 256
    private const val MIN_QUIET_MS = 12
    private const val FADE_MS = 5
    private const val PAUSE_MS = 140
    private const val MAX_POWER_RATIO = 4.0

    /**
     * Returns null if a complete, safe join cannot be built. Cancellation propagates so callers
     * can distinguish it from a join rejection. Nothing is delivered until the result is ready.
     */
    fun compose(clips: List<Clip>, stopped: () -> Boolean = { false }): Clip? {
        checkStopped(stopped)
        if (clips.size !in 2..MAX_CLIPS) return null
        val rate = clips.first().sampleRate
        if (rate !in 8_000..96_000 || clips.any {
                it.sampleRate != rate || it.pcm.isEmpty() || it.pcm.size % BYTES_PER_SAMPLE != 0
            }
        ) return null
        val inputSamples = clips.sumOf { it.pcm.size.toLong() / BYTES_PER_SAMPLE }
        if (inputSamples > rate.toLong() * MAX_SECONDS) return null

        val edges = clips.map { analyse(it.pcm, rate, stopped) ?: return null }
        val minQuiet = milliseconds(rate, MIN_QUIET_MS)
        val fade = milliseconds(rate, FADE_MS)
        val pause = milliseconds(rate, PAUSE_MS)
        val start = IntArray(clips.size)
        val end = IntArray(clips.size) { clips[it].pcm.size / BYTES_PER_SAMPLE }
        val padding = IntArray(clips.lastIndex)
        val extendAfter = BooleanArray(clips.lastIndex)
        val extendBefore = BooleanArray(clips.lastIndex)
        for (i in padding.indices) {
            val left = edges[i]
            val right = edges[i + 1]
            extendAfter[i] = left.after < minQuiet
            extendBefore[i] = right.before < minQuiet
            if (maxOf(left.power, right.power) > minOf(left.power, right.power) * MAX_POWER_RATIO ||
                (extendAfter[i] && !canExtend(clips[i].pcm, end[i] - minQuiet, minQuiet, left.power)) ||
                (extendBefore[i] && !canExtend(clips[i + 1].pcm, 0, minQuiet, right.power))
            ) return null

            val keepAfter = if (extendAfter[i]) 0 else minOf(left.after, pause / 2)
            val keepBefore = if (extendBefore[i]) 0 else minOf(right.before, pause - pause / 2)
            if (!extendAfter[i]) end[i] -= left.after - keepAfter
            if (!extendBefore[i]) start[i + 1] = right.before - keepBefore
            padding[i] = pause - keepAfter - keepBefore
        }

        val outputSamples = clips.indices.sumOf { end[it] - start[it] } + padding.sum()
        if (outputSamples > rate * MAX_SECONDS) return null
        val output = ByteArray(outputSamples * BYTES_PER_SAMPLE)
        var cursor = 0
        for (i in clips.indices) {
            checkStopped(stopped)
            clips[i].pcm.copyInto(output, cursor * BYTES_PER_SAMPLE,
                start[i] * BYTES_PER_SAMPLE, end[i] * BYTES_PER_SAMPLE)
            if (i > 0 && !extendBefore[i - 1]) taper(output, cursor, fade, growing = true)
            cursor += end[i] - start[i]
            if (i < clips.lastIndex) {
                if (extendAfter[i]) {
                    taper(output, cursor, fade, growing = false, endpoint = sample(output, cursor - 1))
                } else {
                    taper(output, cursor - fade, fade, growing = false)
                }
                if (extendBefore[i]) taper(output, cursor + padding[i] - fade, fade, growing = true,
                    endpoint = sample(clips[i + 1].pcm, 0))
                cursor += padding[i]
            }
        }
        checkStopped(stopped)
        return Clip(output, rate)
    }

    private data class Edges(val before: Int, val after: Int, val power: Double)

    private fun analyse(pcm: ByteArray, rate: Int, stopped: () -> Boolean): Edges? {
        val samples = pcm.size / BYTES_PER_SAMPLE
        var firstActive = -1
        var lastActive = -1
        var power = 0L
        var activeSamples = 0
        var clippedRun = 0
        for (i in 0 until samples) {
            if (i % 4096 == 0) checkStopped(stopped)
            val amplitude = abs(sample(pcm, i))
            if (amplitude > QUIET_PEAK) {
                if (firstActive < 0) firstActive = i
                lastActive = i
            }
            if (amplitude >= ACTIVE_FLOOR) {
                power += amplitude.toLong() * amplitude
                activeSamples++
            }
            clippedRun = if (amplitude >= Short.MAX_VALUE) clippedRun + 1 else 0
            if (clippedRun >= 3) return null
        }
        if (activeSamples < milliseconds(rate, 20)) return null
        return Edges(firstActive, samples - lastActive - 1, power.toDouble() / activeSamples)
    }

    // A noisier but quiet endpoint contributes a short ramp in the added gap. Keep every input sample.
    private fun canExtend(pcm: ByteArray, start: Int, count: Int, activePower: Double): Boolean {
        var power = 0L
        for (i in start until start + count) {
            val amplitude = abs(sample(pcm, i))
            if (amplitude > RAMP_PEAK) return false
            power += amplitude.toLong() * amplitude
        }
        return power.toDouble() / count <= activePower / RAMP_POWER_RATIO
    }

    // Taper either an existing quiet margin or newly added samples at a checked endpoint.
    private fun taper(pcm: ByteArray, start: Int, count: Int, growing: Boolean, endpoint: Int? = null) {
        for (i in 0 until count) {
            val step = if (growing) i else count - 1 - i
            val value = (endpoint ?: sample(pcm, start + i)) * step / (count - 1)
            val offset = (start + i) * BYTES_PER_SAMPLE
            pcm[offset] = value.toByte()
            pcm[offset + 1] = (value shr 8).toByte()
        }
    }

    private fun sample(pcm: ByteArray, index: Int): Int {
        val offset = index * BYTES_PER_SAMPLE
        return (pcm[offset].toInt() and 0xff) or (pcm[offset + 1].toInt() shl 8)
    }

    private fun milliseconds(rate: Int, time: Int): Int = rate * time / 1_000

    private fun checkStopped(stopped: () -> Boolean) {
        if (stopped() || Thread.currentThread().isInterrupted) throw CancellationException()
    }
}
