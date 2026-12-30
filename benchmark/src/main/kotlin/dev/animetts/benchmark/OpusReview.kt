package dev.animetts.benchmark

import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.OpusDecoder
import dev.animetts.tts.lowercaseHex
import dev.animetts.tts.voiceDigest
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Verify the actual packaged streams, independently of the pre-compression WAV review. */
object OpusReview {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 3) { "Pass voice-settings.json, pack.anv and a new private review directory" }
        val json = JSONObject(File(args[0]).readText().removePrefix("\uFEFF"))
        val id = NavigationPackArchive.identity(json.optJSONObject("identity") ?: json)
        val library = NavigationLibrary.open(File(args[1]), id, verifyAll = true)
        val output = File(args[2])
        require(library.compressed && output.mkdirs()) { "Expected ANV3 and a new output directory" }
        val decoder = OpusDecoder { encoded, bytes ->
            val source = File.createTempFile("temp-", ".opus", output)
            val result = File(output, source.nameWithoutExtension + ".pcm")
            try {
                source.writeBytes(encoded)
                val p = ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", "-xerror", "-f", "ogg",
                    "-i", source.absolutePath, "-ar", "44100", "-ac", "1", "-f", "s16le", result.absolutePath)
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start()
                try {
                    check(p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0) { "Opus decode failed" }
                } finally { if (p.isAlive) p.destroyForcibly() }
                require(result.length() in bytes.toLong()..bytes+4L) { "Unexpected decoded duration" }
                result.readBytes().copyOf(bytes)
            } finally { source.delete(); result.delete() }
        }
        val takes = library.sources.flatMap { source -> library.candidates(source).map { source to it } }.distinctBy { it.second.sha256 }
        // One ffmpeg at a time per worker. The list keeps the order of the pack.
        val pool = Executors.newFixedThreadPool((Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 8))
        val rows = try {
            pool.invokeAll(takes.map { (source, take) ->
                Callable {
                    val pcm = library.read(take, decoder)
                    File(output, "${take.sha256}.wav").writeBytes(NavigationPackArchive.pcm16Wave(pcm, id.sampleRate))
                    JSONObject().put("key", take.sha256).put("sentence", take.wording.text)
                        .put("source", source).put("take", take.number).put("style", take.wording.style.name)
                        .put("sha256", pcm.voiceDigest().lowercaseHex()).toString()
                }
            }).map { it.get() }
        } finally { pool.shutdownNow() }
        File(output, "decoded.jsonl").writeText(rows.joinToString("") { it + "\n" })
        check(rows.size == library.recordings)
        println("Decoded ${rows.size} recordings for ${library.instructions} instructions")
    }
}
