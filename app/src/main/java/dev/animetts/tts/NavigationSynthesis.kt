package dev.animetts.tts

import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException

/** Evaluates one fully parsed instruction before handing any PCM to the Android callback. */
internal object NavigationSynthesis {
    const val FIXED_CONTEXT = "standalone-clause"
    const val MAX_CLIP_SECONDS = 12

    data class Result(val pcm: ByteArray, val generated: Int)

    fun assemble(
        instruction: NavigationInstruction,
        sampleRate: Int,
        allowGeneration: Boolean,
        stopped: () -> Boolean,
        lookup: (NavigationSegment) -> ByteArray?,
        generate: (NavigationSegment.Dynamic) -> ByteArray?,
        remember: (NavigationSegment.Dynamic, ByteArray) -> Unit
    ): Result? {
        val segments = instruction.segments
        if (segments.size !in 2..6) return null
        val unique = segments.distinct()
        val cached = unique.associateWith { segment ->
            if (stopped()) throw CancellationException()
            lookup(segment)
        }.toMutableMap()
        val missing = unique.filter { cached[it] == null }
        if (missing.any { it !is NavigationSegment.Dynamic } || (!allowGeneration && missing.isNotEmpty())) return null
        if (missing.size > 2 || cached.values.all { it == null }) return null
        val learned = mutableListOf<Pair<NavigationSegment.Dynamic, ByteArray>>()
        for (segment in missing.filterIsInstance<NavigationSegment.Dynamic>()) {
            if (stopped()) throw CancellationException()
            val pcm = generate(segment) ?: return null
            cached[segment] = pcm
            learned.add(segment to pcm)
        }
        val clips = segments.map { NavigationPcm.Clip(requireNotNull(cached[it]), sampleRate) }
        val audio = NavigationPcm.compose(clips, stopped = stopped) ?: return null
        for ((segment, pcm) in learned) {
            if (stopped()) throw CancellationException()
            remember(segment, pcm)
        }
        return Result(audio.pcm, learned.size)
    }

    fun capture(
        sampleRate: Int, stopped: () -> Boolean, producer: ((ByteArray) -> Unit) -> Unit
    ): ByteArray? {
        val cap = sampleRate * 2 * MAX_CLIP_SECONDS
        val output = ByteArrayOutputStream()
        try {
            producer { bytes ->
                if (stopped()) throw CancellationException()
                if (bytes.size % 2 != 0 || bytes.size > cap - output.size()) throw InvalidClip()
                output.write(bytes)
            }
        } catch (_: InvalidClip) {
            return null
        }
        if (stopped()) throw CancellationException()
        return output.toByteArray().takeIf { it.isNotEmpty() }
    }

    private class InvalidClip : RuntimeException()
}
