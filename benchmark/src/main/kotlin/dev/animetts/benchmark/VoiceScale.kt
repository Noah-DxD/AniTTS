package dev.animetts.benchmark

import dev.animetts.tts.NavigationPackArchive
import java.io.File
import java.nio.file.Files
import java.util.Random

/**
 * Reproducible I/O and index stress test without weights. These are deterministic
 * half-second noise fixtures with a deliberately unusable identity, never speech.
 */
fun main(args: Array<String>) {
    require(args.size == 3) { "VoiceScaleKt <scratch> <instruction-count> <workers>" }
    val root = File(args[0]).apply { mkdirs() }
    val count = args[1].toInt()
    require(count in 1..100000)
    val workers = args[2].toInt()
    val identity = NavigationPackArchive.Identity("synthetic", "0".repeat(64), "Signal test", "FISH",
        "fixture", "fixture", "ja-JP", 100, 100, 44100, .8f, .8f, "{}")
    val sources = (1..count).map { "${it}メートル先、右折してください。" }
    val scratch = Files.createTempDirectory(root.toPath(), "fixture-").toFile()
    try {
        val batch = VoiceBatch(scratch, identity, sources, 1, 1, "noise")
        val bank = File(scratch, "fixture.anv")
        val stats = batch.run(workers) {
            object : VoiceWorker {
                override fun render(text: String, seed: Long): ShortArray {
                    val random = Random(seed)
                    return ShortArray(22050) { (random.nextInt(16000) - 8000).toShort() }
                }
                override fun close() = Unit
            }
        }
        val resume = batch.run(workers) { error("Unexpected miss") }
        val before = System.nanoTime()
        batch.pack(bank)
        val packSeconds = (System.nanoTime() - before) / 1e9
        val metrics = lookupMetrics(bank, identity, sources, 10000)
            .put("fixture", "synthetic half-second PCM, no speech inference")
            .put("workers", workers).put("pcmBytes", count * 44100L)
            .put("fixtureWriteSeconds", stats.seconds).put("resumeSeconds", resume.seconds)
            .put("reused", resume.reused).put("packSeconds", packSeconds)
        println(metrics.toString(2))
    } finally {
        scratch.deleteRecursively()
    }
}
