package dev.animetts.engine

import java.nio.FloatBuffer
import java.util.Random
import kotlin.math.exp

/** Nucleus selection is applied before temperature, matching S1's logits_to_probs. */
internal class Sampler(private val settings: GenerationSettings, private val random: Random) {
    private val scores = DoubleArray(4097)
    private val sorted = DoubleArray(4097)
    private val recent = Array(BOOKS + 1) { IntArray(16) { -1 } }
    private var cursor = 0

    fun sample(buffer: FloatBuffer, first: Int, count: Int, lane: Int, eos: Int = -1, logitOffset: Int = 0): Int {
        val size = count + if (eos >= 0) 1 else 0
        for (i in 0 until size) {
            val id = if (i == count) eos else first + i
            val score = buffer[id - logitOffset].toDouble()
            require(score.isFinite()) { "Invalid logit for token $id" }
            scores[i] = when {
                id !in recent[lane] -> score
                score < 0 -> score * 1.1
                else -> score / 1.1
            }
        }
        System.arraycopy(scores, 0, sorted, 0, size)
        java.util.Arrays.sort(sorted, 0, size)
        val peak = sorted[size - 1]
        var total = 0.0
        for (i in 0 until size) total += exp(sorted[i] - peak)
        var cutoff = peak
        var cumulative = exp(0.0)
        for (i in size - 2 downTo 0) {
            cumulative += exp(sorted[i] - peak)
            if (cumulative > total * settings.topP) break
            cutoff = sorted[i]
        }
        var mass = 0.0
        for (i in 0 until size) {
            scores[i] = if (scores[i] >= cutoff) exp((scores[i] - peak) / settings.temperature) else 0.0
            mass += scores[i]
        }
        var draw = random.nextDouble() * mass
        for (i in 0 until size) {
            draw -= scores[i]
            if (draw < 0) return if (i == count) eos else first + i
        }
        error("Empty sampling distribution")
    }

    fun remember(frame: LongArray) {
        frame.forEachIndexed { lane, token -> recent[lane][cursor] = token.toInt() }
        cursor = (cursor + 1) % 16
    }
}
