package dev.animetts.benchmark

import dev.animetts.engine.FishEngine
import dev.animetts.engine.GenerationSettings
import dev.animetts.engine.Reference
import dev.animetts.storage.ReferenceSignal
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Measure the same target with and without a prepared reference KV state, then a new target. */
fun main(args: Array<String>) {
    require(args.size == 4) { "Usage: PrefixBenchmarkKt MODEL_DIR REFERENCES_DIR OUTPUT_DIR FFMPEG" }
    val (model, references, output) = args.take(3).map(::File)
    check(output.mkdirs() || output.isDirectory)
    val process = ProcessBuilder(args[3], "-nostdin", "-v", "error", "-i",
        File(references, "reference_02.mp3").absolutePath, "-ac", "1", "-ar", "44100",
        "-f", "f32le", "pipe:1").redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val decoded = process.inputStream.use { it.readBytes() }
    check(process.waitFor() == 0)
    val floats = ByteBuffer.wrap(decoded).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    val signal = FloatArray(floats.remaining()).also { floats.get(it) }
    ReferenceSignal.normalize(signal)
    val csv = File(output, "prefix.csv")
    csv.writeText("case,text,first_pcm_ms,total_ms,samples\n")
    val right = "右折してください。"
    fun elapsed(start: Long) = (System.nanoTime() - start) / 1_000_000
    FishEngine(model, 4).use { engine ->
        val ref = listOf(Reference(File(references, "reference_02.txt").readText().removePrefix("\uFEFF").trim(), engine.encode(signal)))
        engine.preload()
        fun test(label: String, text: String) {
            val pcm = ByteArrayOutputStream()
            val start = System.nanoTime()
            var first = -1L
            engine.synthesize(text, ref, GenerationSettings(seed = 42), { false }) { block ->
                if (first < 0) first = elapsed(start)
                val bytes = ByteBuffer.allocate(block.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                bytes.asShortBuffer().put(block)
                pcm.write(bytes.array())
            }
            val total = elapsed(start)
            val size = pcm.size()
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray()).putInt(16)
            header.putShort(1).putShort(1).putInt(44100).putInt(88200).putShort(2).putShort(16)
            header.put("data".toByteArray()).putInt(size)
            File(output, "$label.wav").outputStream().use { it.write(header.array()); pcm.writeTo(it) }
            val row = "$label,$text,$first,$total,${size / 2}"
            csv.appendText(row + "\n")
            println(row)
        }
        test("full-prefill", right)
        val start = System.nanoTime()
        engine.prepareVoice(ref)
        println("reference-only prefill: ${elapsed(start)} ms")
        test("cached-prefix", right)
        test("cached-new-target", "左折してください。")
    }
}
