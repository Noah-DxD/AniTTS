package dev.animetts.benchmark

import dev.animetts.engine.FishEngine
import dev.animetts.engine.GenerationSettings
import dev.animetts.engine.Reference
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.roundToInt

private const val RATE = 44100
private fun nowMs() = System.nanoTime() / 1_000_000
private data class Clip(val stem: String, val end: Double, val prefixCharacters: Int, val sha: String)
private class GraphTiming {
    var loadNanos = 0L
    var runNanos = 0L
    var runs = 0
}

/** Both desktop and Galaxy harnesses compile this file. Each output is an uncached synthesis. */
fun runMatrix(model: File, input: File, plan: File, output: File, threads: Int, only: Set<String>,
              decode: (File) -> FloatArray, normalize: (FloatArray) -> Unit, spinMicros: Int = 0,
              log: (String) -> Unit) {
    val config = JSONObject(plan.readText())
    val clips = config.getJSONArray("clips").let { list ->
        (0 until list.length()).map { list.getJSONObject(it) }.map {
            Clip(it.getString("stem"), it.getDouble("clipEnd"), it.getInt("prefixCharacters"), it.getString("sha256"))
        }
    }
    val cases = clips.map { it.stem } + clips.map { it.stem + "-short" } + "combined"
    require(only.all { it in cases }) { "Unknown case. Choose from ${cases.joinToString()}" }
    check(output.mkdirs() || output.isDirectory)
    val csv = File(output, "timings.csv")
    csv.writeText("case,threads,seed,reference_seconds,codec_frames,prepare_ms,first_pcm_ms,total_synthesis_ms,output_seconds,pcm_callbacks\n")
    val refs = mutableMapOf<String, Reference>()
    val lengths = mutableMapOf<String, Double>()
    val timings = linkedMapOf<String, GraphTiming>()
    val graphCsv = File(output, "graph-timings.csv")
    graphCsv.writeText("case,graph,session_load_ms,run_ms,runs\n")
    val cold = nowMs()
    FishEngine(model, threads, spinMicros) { graph, load, elapsed ->
        val timing = timings.getOrPut(graph) { GraphTiming() }
        if (load) timing.loadNanos += elapsed else {
            timing.runNanos += elapsed
            timing.runs++
        }
    }.use { engine ->
        log("Engine constructor: ${nowMs() - cold} ms; lazy sessions may load during first use; intra-op spin: ${spinMicros} us")
        for (case in cases.filter { only.isEmpty() || it in only }) {
            timings.clear()
            val preparing = nowMs()
            val combined = case == "combined"
            val isShort = case.endsWith("-short")
            val clipsForCase = if (combined) clips.sortedBy { it.stem } else clips.filter { it.stem == case.removeSuffix("-short") }
            val keys = clipsForCase.map { if (isShort) it.stem + "-short" else it.stem }
            val references = clipsForCase.zip(keys).map { (clip, key) ->
                refs.getOrPut(key) {
                    val file = File(input, clip.stem + ".mp3")
                    val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                    check(digest.joinToString("") { "%02x".format(it) } == clip.sha) { "Reference differs: ${clip.stem}" }
                    val exact = File(input, clip.stem + ".txt").readText().removePrefix("\uFEFF").trim()
                    require(exact.length >= clip.prefixCharacters) { "Clip transcript mismatch: ${clip.stem}" }
                    val decoded = decode(file)
                    val samples = if (isShort) decoded.copyOfRange(0, (clip.end * RATE).roundToInt()) else decoded
                    normalize(samples)
                    lengths[key] = samples.size.toDouble() / RATE
                    val codes = engine.encode(samples)
                    log("$key: encoded ${samples.size} samples to ${codes.size} x ${codes.first().size}")
                    Reference(if (isShort) exact.take(clip.prefixCharacters) else exact, codes)
                }
            }
            val preparation = nowMs() - preparing
            val prompt = config.getString(if (case.startsWith("reference_03")) "expressive" else "navigation")
            val started = nowMs()
            var first: Long? = null
            var samples = 0
            var calls = 0
            var peak = 0
            val partial = File(output, "$case.partial")
            try {
                RandomAccessFile(partial, "rw").use { wav ->
                    wav.setLength(0)
                    wav.write(ByteArray(44))
                    engine.synthesize(prompt, references, GenerationSettings(seed = 42L), { false }) { block ->
                        if (block.isNotEmpty()) {
                            if (first == null) first = nowMs() - started
                            val bytes = ByteBuffer.allocate(block.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                            bytes.asShortBuffer().put(block)
                            wav.write(bytes.array())
                            peak = maxOf(peak, block.maxOf { kotlin.math.abs(it.toInt()) })
                            samples += block.size
                            calls++
                        }
                    }
                    check(samples > RATE / 10 && peak > 32) { "Empty or silent output" }
                    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                    header.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray())
                    header.putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2)
                    header.putShort(2).putShort(16).put("data".toByteArray()).putInt(samples * 2)
                    wav.seek(0)
                    wav.write(header.array())
                }
                val total = nowMs() - started
                val out = File(output, "$case.wav")
                java.nio.file.Files.move(partial.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                val row = listOf(case, threads, 42, keys.sumOf { lengths.getValue(it) },
                    references.sumOf { it.codes.first().size }, preparation, first, total, samples.toDouble() / RATE, calls).joinToString(",")
                csv.appendText(row + "\n")
                graphCsv.appendText(timings.entries.joinToString("") { (graph, timing) ->
                    "$case,$graph,${timing.loadNanos / 1_000_000},${timing.runNanos / 1_000_000},${timing.runs}\n"
                })
                log(row)
            } finally {
                partial.delete()
            }
        }
    }
}
