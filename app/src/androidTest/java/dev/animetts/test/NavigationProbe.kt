package dev.animetts.test

import android.content.Context
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import dev.animetts.engine.BackendId
import dev.animetts.engine.GenerationSettings
import dev.animetts.tts.DeviceReading
import dev.animetts.tts.Job
import dev.animetts.tts.NavigationPreparationItem
import dev.animetts.tts.Runtime
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Private fixtures and WAV exports live in the debuggable app's private directories. */
internal fun runNavigationProbe(context: Context, input: File, output: File, arguments: Bundle, result: Bundle) {
    val name = arguments.getString("suite", "navigation").also { require(it.matches(Regex("[a-z0-9-]{1,60}"))) }
    val spec = JSONObject(File(input, "$name.json").readText())
    val rt = Runtime.get(context)
    val backend = BackendId.valueOf(spec.getString("backend"))
    val speed = spec.optInt("speed", 100)
    val previousEngine = rt.backend
    val prefs = rt.prefs.data
    val flags = listOf("statefulFish", "sharedFish", "causalQwen", "arenaFish", "hybridNavigation", "generateNavigationClips")
    val oldFlags = flags.associateWith { if (prefs.contains(it)) prefs.getBoolean(it, false) else null }
    val oldThreads = if (prefs.contains("threads")) prefs.getInt("threads", 4) else null
    val directory = File(output, name).apply { mkdirs() }
    val report = JSONObject().put("backend", backend.name).put("speed", speed)
    val device = DeviceReading.sample(context)
    report.put("deviceStart", device.json())
    try {
        rt.selectBackend(backend)
        val edits = prefs.edit()
        flags.forEach { edits.putBoolean(it, spec.optBoolean(it)) }
        edits.putInt("threads", spec.optInt("threads", rt.prefs.threads))
        check(edits.commit())
        val prepared = spec.optJSONArray("prepare")
        if (prepared != null && prepared.length() > 0) {
            val items = List(prepared.length()) { index ->
                val entry = prepared.getJSONObject(index)
                NavigationPreparationItem(entry.getString("text"), if (entry.isNull("context")) null else entry.getString("context"),
                    entry.optString("category", "fixture"), entry.optString("label", entry.getString("text")))
            }
            val start = SystemClock.elapsedRealtime()
            rt.prepareNavigationPack(Job(), items, speed) { progress ->
                report.put("preparation", JSONObject().put("checked", progress.checked).put("total", progress.total)
                    .put("generated", progress.generated).put("generationMs", progress.generationMs)
                    .put("skipped", progress.skipped).put("pcmBytes", progress.generatedBytes)
                    .put("elapsedMs", SystemClock.elapsedRealtime() - start))
                File(directory, "measurements.json").writeText(report.toString(2))
            }
        }
        val cases = spec.getJSONArray("cases")
        require(cases.length() in 1..70)
        val rows = JSONArray()
        report.put("runs", rows)
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val id = case.getString("id").also { require(it.matches(Regex("[a-z0-9-]{1,60}"))) }
            check(!File(directory, "$id.wav").isDirectory)
            if (case.optBoolean("cold")) rt.release()
            val job = Job(bypassCache = case.optBoolean("full"), skipWholeNavigation = case.optBoolean("modular"),
                navigationPreview = case.optBoolean("preview"))
            val stats = measureNavigation(context, rt, job, case, speed, File(directory, "$id.wav"))
            rows.put(stats.put("id", id))
            File(directory, "measurements.json").writeText(report.toString(2))
            case.optString("expected").takeIf(String::isNotEmpty)?.let { expected ->
                check(stats.getString("source") == expected) { "Unexpected source for $id: ${stats.getString("source")}" }
            }
        }
        report.put("deviceEnd", DeviceReading.sample(context).json())
        File(directory, "measurements.json").writeText(report.toString(2))
        result.putString("suite", name)
        result.putInt("cases", rows.length())
    } finally {
        val edits = prefs.edit()
        oldFlags.forEach { (key, value) -> if (value == null) edits.remove(key) else edits.putBoolean(key, value) }
        if (oldThreads == null) edits.remove("threads") else edits.putInt("threads", oldThreads)
        check(edits.commit())
        rt.selectBackend(previousEngine)
        rt.release()
    }
}

private fun measureNavigation(
    context: Context, rt: Runtime, job: Job, case: JSONObject, speed: Int, wave: File
): JSONObject {
    val rate = rt.backend.sampleRate
    val peak = AtomicLong(0)
    val samples = Executors.newSingleThreadScheduledExecutor()
    samples.scheduleWithFixedDelay({
        val memory = Debug.MemoryInfo()
        Debug.getMemoryInfo(memory)
        peak.accumulateAndGet(memory.totalPss.toLong(), ::maxOf)
    }, 0, 250, TimeUnit.MILLISECONDS)
    var first = -1L
    var count = 0L
    var lateness = 0L
    var cancelAt = -1L
    val stopAfter = case.optLong("cancelAfterBytes", Long.MAX_VALUE)
    val startCpu = Process.getElapsedCpuTime()
    val start = SystemClock.elapsedRealtime()
    var stopped = false
    val total = try {
        RandomAccessFile(wave, "rw").use { out ->
            out.setLength(0)
            out.seek(44)
            val settings = if (case.has("seed")) GenerationSettings(seed = case.getLong("seed")) else null
            try {
                rt.run(job, case.getString("text"), null, Locale.JAPAN, speed, false, settings) { format, pcm ->
                    check(format.rate == rate && format.channels == 1)
                    val now = SystemClock.elapsedRealtime() - start
                    if (first < 0) first = now
                    lateness = maxOf(lateness, now - first - 1000 * count / (rate * 2))
                    out.write(pcm)
                    count += pcm.size
                    if (count >= stopAfter && cancelAt < 0) {
                        cancelAt = SystemClock.elapsedRealtime()
                        rt.cancel(job)
                    }
                }
            } catch (e: CancellationException) {
                if (cancelAt < 0) throw e
                stopped = true
            }
            val elapsed = SystemClock.elapsedRealtime() - start
            check(count > 0 && count % 2 == 0L)
            out.seek(0)
            fun short(value: Int) = out.writeShort(java.lang.Short.reverseBytes(value.toShort()).toInt())
            fun long(value: Int) = out.writeInt(Integer.reverseBytes(value))
            out.writeBytes("RIFF"); long(count.toInt() + 36); out.writeBytes("WAVEfmt ")
            long(16); short(1); short(1); long(rate); long(rate * 2); short(2); short(16)
            out.writeBytes("data"); long(count.toInt())
            elapsed
        }
    } finally {
        samples.shutdownNow()
    }
    return JSONObject().put("source", if (stopped) "Cancelled" else rt.lastStats.substringBefore(" · "))
        .put("firstPcmMs", first).put("totalMs", total).put("pcmBytes", count)
        .put("audioMs", 1000.0 * count / (rate * 2)).put("realTimeFactor", total * rate * 2.0 / (1000 * count))
        .put("firstPcmToPlaybackDeficitMs", lateness)
        .put("dynamicMs", job.navigationDynamicMs).put("processCpuMs", Process.getElapsedCpuTime() - startCpu)
        .put("peakPssKiB", peak.get().takeIf { it > 0 } ?: JSONObject.NULL).put("provider", rt.provider).put("rate", rate)
        .put("cancelToExitMs", if (stopped) start + total - cancelAt else JSONObject.NULL)
        .put("device", DeviceReading.sample(context).json())
}
