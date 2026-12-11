package dev.animetts.test

import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import dev.animetts.engine.FishEngine
import dev.animetts.engine.FishStatefulDac
import dev.animetts.engine.SAMPLES_PER_FRAME
import dev.animetts.storage.ModelManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Replays private codes with a fresh stream per pass and unchanged graph weights. */
internal fun runFishVocoderProbe(
    args: Bundle, models: ModelManager, input: File, output: File, result: Bundle
) {
    val fixture = requireNotNull(args.getString("fixture")).also { require(it.matches(Regex("[a-zA-Z0-9_-]+"))) }
    val source = File(input, "$fixture.codes")
    val frames = (source.length() / (10 * Long.SIZE_BYTES)).toInt()
    require(frames in 1..4096 && frames.toLong() * 10 * Long.SIZE_BYTES == source.length())
    val parts = requireNotNull(args.getString("chunks")).split(',').map(String::toInt).toIntArray()
    require(parts.all { it in 1..frames } && parts.sumOf(Int::toLong) == frames.toLong())
    val codes = DataInputStream(source.inputStream().buffered()).use { stream ->
        Array(10) { IntArray(frames) { Math.toIntExact(stream.readLong()) } }
    }
    val threads = args.getString("threads", "8").toInt().also { require(it in 1..8) }
    val arena = args.getString("arena", "false").toBooleanStrict()
    val profileOps = args.getString("profileOps", "false").toBooleanStrict()
    val warmRepetitions = args.getString("warmRepetitions", if (profileOps) "0" else "3")
        .toInt().also { require(it in 0..5) }
    val root = models.prepareStatefulFishDecoder()
    check(output.isDirectory || output.mkdirs())
    val directory = Files.createTempDirectory(output.toPath(), "fish-vocoder-").toFile()
    val profile = File(directory, "ops").takeIf { profileOps }
    val baseline = ShortArray(frames * SAMPLES_PER_FRAME)
    val passes = JSONArray()
    val timings = linkedMapOf<String, LongArray>()
    FishEngine(models.modelDir, threads, statefulDecoderDir = root, graphTiming = { name, load, nanos ->
        val duration = timings.getOrPut(name) { LongArray(2) }
        duration[if (load) 0 else 1] += nanos
    }).use { engine ->
        engine.configureVocoderProbe(arena, profile)
        val memory = Executors.newSingleThreadScheduledExecutor()
        try {
            for (pass in 0..warmRepetitions) {
                var offset = 0
                var first = -1L
                val idle = Debug.getPss()
                val peak = AtomicLong(idle)
                val sampler = memory.scheduleWithFixedDelay({
                    peak.accumulateAndGet(Debug.getPss(), ::maxOf)
                }, 250, 250, TimeUnit.MILLISECONDS)
                timings.clear()
                val cpu = Process.getElapsedCpuTime()
                val start = SystemClock.elapsedRealtimeNanos()
                try {
                    engine.decodeAcousticCodes(codes, parts) { pcm ->
                        if (first < 0) first = SystemClock.elapsedRealtimeNanos() - start
                        if (pass == 0) pcm.copyInto(baseline, offset)
                        else for (i in pcm.indices) {
                            check(pcm[i] == baseline[offset + i]) { "PCM changed after resetting stream state" }
                        }
                        offset += pcm.size
                    }
                } finally {
                    sampler.cancel(false)
                }
                val total = SystemClock.elapsedRealtimeNanos() - start
                val usedCpu = Process.getElapsedCpuTime() - cpu
                check(offset == baseline.size && first >= 0)
                val stages = JSONObject()
                for ((name, value) in timings) {
                    stages.put(name, JSONObject().put("loadMs", value[0] / 1e6).put("runMs", value[1] / 1e6))
                }
                passes.put(JSONObject().put("pass", pass).put("firstPcmMs", first / 1e6).put("totalMs", total / 1e6)
                    .put("idlePssKiB", idle).put("peakPssKiB", maxOf(Debug.getPss(), peak.get()))
                    .put("processCpuMs", usedCpu).put("stages", stages))
            }
        } finally {
            memory.shutdownNow()
        }
        if (profile != null) {
            result.putString("operator_profile", engine.finishVocoderProfile().absolutePath)
        }
    }
    val wav = File(directory, "replay.wav")
    val report = File(directory, "report.json")
    saveVocoderWave(wav, baseline)
    report.writeText(JSONObject().put("arena", arena).put("profileOps", profileOps).put("threads", threads)
        .put("provider", "ONNX Runtime CPU").put("frames", frames).put("samples", baseline.size)
        .put("vocGraph", FishStatefulDac.VOCODER).put("chunks", JSONArray(parts.toList())).put("passes", passes).toString())
    result.putString("report", report.absolutePath)
    result.putString("waveform", wav.absolutePath)
}

private fun saveVocoderWave(file: File, pcm: ShortArray) {
    val rate = FishEngine.SAMPLE_RATE
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + pcm.size * 2)
    header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16).putShort(1).putShort(1)
    header.putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
    header.put("data".toByteArray(Charsets.US_ASCII)).putInt(pcm.size * 2)
    file.outputStream().buffered().use { output ->
        output.write(header.array())
        val block = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in pcm) {
            block.putShort(sample)
            if (!block.hasRemaining()) {
                output.write(block.array())
                block.clear()
            }
        }
        output.write(block.array(), 0, block.position())
    }
}
