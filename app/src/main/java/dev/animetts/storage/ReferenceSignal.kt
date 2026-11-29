package dev.animetts.storage

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object ReferenceSignal {
    const val SAMPLE_RATE = 44100
    // Includes the preprocessing and serialized reference format. Bump on either change.
    const val VERSION = 1

    fun peak(samples: FloatArray): Float {
        var peak = 0f
        for (sample in samples) {
            require(sample.isFinite()) { "Non-finite reference samples" }
            peak = maxOf(peak, abs(sample))
        }
        require(peak > 0.000001f) { "The reference is empty or silent" }
        return peak
    }

    fun normalize(samples: FloatArray): FloatArray {
        val peak = peak(samples)
        val gain = 0.95f / peak
        for (i in samples.indices) samples[i] *= gain
        return samples
    }

    /** Windowed-sinc resampling with an anti-alias cutoff for downsampling. */
    fun resample(input: FloatArray, sourceRate: Int, targetRate: Int = SAMPLE_RATE): FloatArray {
        require(sourceRate in 8000..192000 && targetRate in 8000..192000 && input.isNotEmpty()) {
            "Unsupported reference sample rate or empty input"
        }
        if (sourceRate == targetRate) return input
        val ratio = sourceRate.toDouble() / targetRate
        val cutoff = min(1.0, 1.0 / ratio) * 0.97
        val radius = ceil(12 / cutoff).toInt()
        // Quantizing the fractional delay avoids computing trigonometric functions per sample.
        val phases = Array(512) { phase ->
            val w = DoubleArray(2 * radius) { tap ->
                val x = tap - radius + 1 - phase / 512.0
                val sinc = if (abs(x) < 1e-12) cutoff else sin(PI * x * cutoff) / (PI * x)
                sinc * (0.5 + 0.5 * cos(PI * x / radius))
            }
            val sum = w.sum()
            FloatArray(w.size) { (w[it] / sum).toFloat() }
        }
        return FloatArray((input.size / ratio).roundToInt()) { i ->
            val position = i * ratio
            val base = position.toInt()
            val kernel = phases[((position - base) * 512).toInt().coerceIn(0, 511)]
            var value = 0f
            for (tap in kernel.indices) value += input[(base - radius + 1 + tap).coerceIn(0, input.lastIndex)] * kernel[tap]
            value
        }
    }
}
