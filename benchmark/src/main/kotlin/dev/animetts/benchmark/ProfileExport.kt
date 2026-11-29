package dev.animetts.benchmark

import dev.animetts.engine.FishEngine
import dev.animetts.storage.ModelPack
import dev.animetts.storage.ProfileBundle
import dev.animetts.storage.ReferenceSignal
import dev.animetts.storage.ReferenceTokens
import dev.animetts.storage.digestFile
import dev.animetts.storage.publish
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

/** Build two local test profiles from paired audio and transcript files. */
fun main(args: Array<String>) {
    require(args.size in 3..4) { "Usage: ProfileExportKt MODEL_DIR REFERENCES_DIR OUTPUT_DIR [FFMPEG]" }
    val (model, references, destination) = args.take(3).map(::File)
    val ffmpeg = args.getOrNull(3) ?: "ffmpeg"
    val pack = ModelPack(File("app/src/main/assets/model-int8.json").readText())
    check(pack.verify(model) {}) { "Model files do not match the pinned INT8 manifest" }
    check(destination.isDirectory || destination.mkdirs())
    FishEngine(model, 4).use { engine ->
        for ((stem, name) in mapOf("reference_02" to "Navigation test", "reference_03" to "Expressive test")) {
            val audio = File(references, "$stem.mp3")
            val transcript = File(references, "$stem.txt").readText(Charsets.UTF_8)
            val audioHash = digestFile(audio)
            val settings = JSONObject().put("temperature", 0.8).put("topP", 0.8)
            val meta = JSONObject().put("format", 1).put("name", name).put("transcript", transcript)
                .put("audioHash", audioHash).put("sourceName", audio.name).put("settings", settings)
            val codes = engine.encode(ReferenceSignal.normalize(decodeReference(ffmpeg, audio)))
            val work = Files.createTempDirectory(destination.toPath(), ".export-").toFile()
            try {
                val tokens = File(work, "tokens")
                ReferenceTokens.write(tokens, pack.revision, audioHash, codes)
                val archive = File(work, "profile.zip")
                archive.outputStream().use { ProfileBundle.pack(it, meta, audio, null, tokens) }
                val restored = archive.inputStream().use { ProfileBundle.unpack(it, work) }
                check(restored.getString("name") == name && restored.getString("transcript") == transcript)
                check(restored.getString("sourceName") == audio.name && restored.getString("audioHash") == audioHash)
                check(restored.getJSONObject("settings").similar(settings))
                check(codes.contentDeepEquals(ReferenceTokens.read(File(work, "conditioning.bin"), pack.revision, audioHash)))
                val out = File(destination, "$stem.zip")
                publish(archive, out)
                println("${out.name} · $name · ${codes.size} × ${codes[0].size} codes · SHA-256 ${digestFile(out)}")
            } finally {
                work.deleteRecursively()
            }
        }
    }
}
