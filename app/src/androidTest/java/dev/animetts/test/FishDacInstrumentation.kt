package dev.animetts.test

import android.os.Debug
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import dev.animetts.benchmark.FishDacValidation
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Runs the same synthetic-code comparison as the desktop probe without replacing installed models. */
internal fun runFishDacValidation(
    models: File,
    staged: File,
    output: File,
    threads: Int,
    progress: (String) -> Unit
): Pair<String, String> {
    require(staged.isDirectory) { "Stage head.onnx and tail.onnx in benchmark-input/fish-dac" }
    check(output.isDirectory || output.mkdirs()) { "Cannot create the benchmark output directory" }
    val files = listOf("head.onnx", "tail.onnx", "dac_decoder.onnx.data")
    val temporary = Files.createTempDirectory(staged.toPath(), "fish-dac-").toFile()
    val rows = mutableListOf<String>()
    val phases = mutableListOf("arm,first_pcm_ms,total_ms,peak_pss_kib")
    var arm: DacArm? = null
    try {
        for (name in files.take(2)) File(staged, name).copyTo(File(temporary, name))
        val weights = File(models, files.last())
        val localWeights = File(temporary, weights.name)
        try {
            Os.link(weights.absolutePath, localWeights.absolutePath)
        } catch (error: ErrnoException) {
            if (error.errno !in setOf(OsConstants.EACCES, OsConstants.EPERM, OsConstants.EXDEV)) throw error
            check(temporary.usableSpace > weights.length()) { "Insufficient space for the temporary DAC sidecar" }
            Files.copy(weights.toPath(), localWeights.toPath())
        }
        FishDacValidation.validate(models.toPath(), temporary.toPath(), 0, threads, { line ->
            rows.add(line)
            if (line.startsWith("original,8,") || line.startsWith("split_tail_10_history,8,")) arm?.firstPcm()
            progress(line)
        }, { name ->
            arm?.let { phases.add(it.finish()); it.close() }
            arm = if (name.isEmpty()) null else DacArm(name)
        })
        val timingCsv = rows.joinToString("\n", postfix = "\n")
        val phaseCsv = phases.joinToString("\n", postfix = "\n")
        File(output, "fish-dac-timings.csv").writeText(timingCsv)
        File(output, "fish-dac-phases.csv").writeText(phaseCsv)
        val pieces = rows.filter { it.startsWith("split_tail_10_history,") }.map { it.split(',') }
        check(pieces.size == 4 && pieces.sumOf { it[4].toInt() } == 188_416) { "Unexpected split DAC duration" }
        check(pieces.all { it[6].toInt() <= 2 }) { "Split DAC exceeded a two-PCM-unit parity tolerance" }
        return timingCsv to phaseCsv
    } finally {
        arm?.close()
        for (name in files) File(temporary, name).delete()
        temporary.delete()
    }
}

private class DacArm(private val name: String) : Closeable {
    private val startNanos = SystemClock.elapsedRealtimeNanos()
    private var firstMs: Double? = null
    private val peak = AtomicLong(Debug.getPss())
    private val sampler = Executors.newSingleThreadScheduledExecutor()

    init {
        sampler.scheduleWithFixedDelay({ sample() }, 250, 250, TimeUnit.MILLISECONDS)
    }

    private fun sample() {
        peak.accumulateAndGet(Debug.getPss(), ::maxOf)
    }

    private fun elapsedMs() = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000.0

    fun firstPcm() {
        if (firstMs == null) firstMs = elapsedMs()
    }

    fun finish(): String {
        val totalMs = elapsedMs()
        sample()
        return String.format(Locale.ROOT, "%s,%.3f,%.3f,%d", name, requireNotNull(firstMs), totalMs, peak.get())
    }

    override fun close() {
        sampler.shutdownNow()
    }
}
