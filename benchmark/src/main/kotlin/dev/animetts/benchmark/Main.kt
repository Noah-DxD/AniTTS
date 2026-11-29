package dev.animetts.benchmark

import dev.animetts.storage.ReferenceSignal
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun decodeReference(ffmpeg: String, file: File): FloatArray {
    val process = ProcessBuilder(ffmpeg, "-nostdin", "-v", "error", "-i", file.absolutePath,
        "-vn", "-ac", "1", "-ar", "44100", "-f", "f32le", "pipe:1")
        .redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val bytes = process.inputStream.use { it.readBytes() }
    check(process.waitFor() == 0 && bytes.isNotEmpty() && bytes.size % 4 == 0) { "FFmpeg could not decode ${file.name}" }
    val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    return FloatArray(floats.remaining()).also { floats.get(it) }
}

fun main(args: Array<String>) {
    require(args.size in 3..7) {
        "Usage: benchmark MODEL_DIR REFERENCES_DIR OUTPUT_DIR [threads=4] [ffmpeg] [comma-separated cases|all] [matrix.json]"
    }
    val threads = args.getOrNull(3)?.toInt() ?: 4
    val ffmpeg = args.getOrNull(4) ?: "ffmpeg"
    val cases = args.getOrNull(5)?.takeUnless { it == "all" }?.split(',')?.toSet().orEmpty()
    val references = File(args[1])
    val plan = args.getOrNull(6)?.let(::File) ?: references.resolve("matrix.json")
    runMatrix(File(args[0]), references, plan, File(args[2]), threads, cases,
        { decodeReference(ffmpeg, it) }, { ReferenceSignal.normalize(it) }, log = ::println)
}
