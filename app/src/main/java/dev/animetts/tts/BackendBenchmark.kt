package dev.animetts.tts

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import dev.animetts.engine.BackendId
import dev.animetts.engine.GenerationSettings
import dev.animetts.engine.InferenceBackend
import dev.animetts.engine.VoiceCondition
import dev.animetts.storage.ProfileStore
import dev.animetts.storage.VoiceProfile
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Called on Runtime's inference worker. Measurements bypass generated-speech cache and fallback. */
internal object BackendBenchmark {
    const val DEFAULT_SENTENCE = "三百二十メートル先、次の信号を右折してください。"
    const val EXPRESSIVE_SENTENCE = "わあ、夕焼けがきれいですね！明日も一緒に散歩しましょう。"
    val presets = listOf(
        "Short left turn" to "左折してください。",
        "Navigation with a distance" to DEFAULT_SENTENCE,
        "Long navigation with place names" to "この先、試験甲通りを四百五十メートル進み、例示甲交差点で左折して、次の信号を右折してください。",
        "Conversation" to "今日は少し早く帰れそうです。帰りに駅の近くでパンを買っていきますね。",
        "Expressive" to EXPRESSIVE_SENTENCE
    )

    data class Target(val id: BackendId, val modelBytes: Long, val revision: String, val cacheKey: String = id.cacheKey)
    data class GraphTiming(val graph: String, val loadNanos: Long, val runNanos: Long, val calls: Long)

    data class Pass(
        val firstPcmMs: Long,
        val totalMs: Long,
        val preparationMs: Long,
        val synthesisMs: Long,
        val durationSeconds: Double,
        val peakPssKiB: Long,
        val output: File,
        val deviceBefore: DeviceReading? = null,
        val deviceAfter: DeviceReading? = null,
        val modelLoadMs: Long = 0,
        val referenceConditioningMs: Long = 0,
        val pcmCallbacks: Int = 0,
        val maxPlaybackGapMs: Long = 0,
        val graphTimings: List<GraphTiming> = emptyList(),
        val processCpuMs: Long = 0
    ) {
        val realTimeFactor: Double get() = synthesisMs / 1000.0 / durationSeconds
    }

    data class Measurement(
        val backendId: BackendId,
        val provider: String,
        val modelBytes: Long,
        val cold: Pass,
        val warm: Pass
    )

    data class Failure(val backendId: BackendId, val message: String)

    data class State(
        val running: Boolean = false,
        val message: String = "Ready",
        val results: List<Measurement> = emptyList(),
        val sentence: String = DEFAULT_SENTENCE,
        val voiceName: String = "",
        val failures: List<Failure> = emptyList(),
        val comparisonId: String? = null
    )

    fun run(
        text: String,
        profile: VoiceProfile,
        store: ProfileStore,
        backends: List<Target>,
        outputDir: File,
        settings: GenerationSettings,
        load: (BackendId) -> InferenceBackend,
        unload: () -> Unit,
        cancelled: () -> Boolean,
        deviceReading: () -> DeviceReading?,
        warmRepetitions: Int,
        onPass: (Target, String, String, Pass) -> Unit,
        onState: (State) -> Unit
    ): State {
        val measurements = mutableListOf<Measurement>()
        val failures = mutableListOf<Failure>()
        fun publish(running: Boolean, message: String) =
            State(running, message, measurements.toList(), text, profile.name, failures.toList()).also(onState)

        try {
            require(text.isNotBlank()) { "Enter a benchmark sentence" }
            require(backends.isNotEmpty()) { "Install a speech backend first" }
            check(outputDir.isDirectory || outputDir.mkdirs()) { "Cannot create benchmark output directory" }
            checkActive(cancelled)
            unload()
            for (target in backends) {
                checkActive(cancelled)
                val id = target.id
                try {
                    lateinit var backend: InferenceBackend
                    lateinit var voice: VoiceCondition
                    var modelLoadMs = 0L
                    var referenceConditioningMs = 0L
                    val name = id.name.lowercase(Locale.ROOT)
                    publish(true, "${id.label} · Cold synthesis")
                    val cold = measure(
                        File(outputDir, "$name-cold.wav"), id.sampleRate, includePreparation = true, cancelled = cancelled,
                        deviceReading = deviceReading,
                        prepare = {
                            val openedAt = SystemClock.elapsedRealtime()
                            backend = load(id)
                            check(backend.id == id) { "Loaded the wrong speech backend" }
                            val conditioningAt = SystemClock.elapsedRealtime()
                            voice = backend.prepare(profile, store, cancelled)
                            val preloadingAt = SystemClock.elapsedRealtime()
                            backend.preload(cancelled)
                            modelLoadMs = conditioningAt - openedAt + (SystemClock.elapsedRealtime() - preloadingAt)
                            referenceConditioningMs = preloadingAt - conditioningAt
                        },
                        synthesize = { backend.synthesize(text, voice, settings, cancelled, it) }
                    ).copy(modelLoadMs = modelLoadMs, referenceConditioningMs = referenceConditioningMs)
                    onPass(target, backend.provider, "cold", cold)
                    val warm = (1..warmRepetitions).map { run ->
                        val passName = if (run == 1) "warm" else "warm-$run"
                        publish(true, "${id.label} · Warm synthesis $run/$warmRepetitions")
                        measure(
                            File(outputDir, "$name-$passName.wav"), id.sampleRate, includePreparation = false,
                            cancelled = cancelled, deviceReading = deviceReading,
                            prepare = { backend.warm(voice, cancelled) },
                            synthesize = { backend.synthesize(text, voice, settings, cancelled, it) }
                        ).also { onPass(target, backend.provider, passName, it) }
                    }
                    measurements.add(Measurement(id, backend.provider, target.modelBytes, cold, warm.first()))
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    checkActive(cancelled)
                    failures.add(Failure(id, error.message ?: error.javaClass.simpleName))
                } catch (_: OutOfMemoryError) {
                    failures.add(Failure(id, "Insufficient memory for this backend"))
                } catch (_: LinkageError) {
                    failures.add(Failure(id, "Could not load this inference runtime"))
                } finally {
                    unload()
                }
                publish(true, "${id.label} · Finished")
            }
            checkActive(cancelled)
            val summary = when {
                failures.isEmpty() -> "Benchmark complete"
                measurements.isEmpty() -> "All benchmark runs failed"
                else -> "Benchmark complete with errors"
            }
            return publish(false, summary)
        } catch (_: CancellationException) {
            return publish(false, "Benchmark cancelled")
        } catch (error: Exception) {
            return publish(false, error.message ?: "Benchmark stopped")
        }
    }

    private fun measure(
        output: File,
        sampleRate: Int,
        includePreparation: Boolean,
        cancelled: () -> Boolean,
        deviceReading: () -> DeviceReading?,
        prepare: () -> Unit,
        synthesize: ((ShortArray) -> Unit) -> Unit
    ): Pass = PeakPss().use { pss ->
        val before = deviceReading()
        val temp = File.createTempFile(output.nameWithoutExtension, ".partial", output.parentFile)
        try {
            val converter = RateConverter(100)
            var firstAt: Long? = null
            var sampleCount = 0L
            var pcmCallbacks = 0
            var maxPlaybackGapMs = 0L
            val firstPcmMs: Long
            val prepareMs: Long
            val synthesisMs: Long
            val processCpuMs: Long
            RandomAccessFile(temp, "rw").use { wav ->
                wav.seek(44)
                val started = SystemClock.elapsedRealtime()
                val cpuStarted = Process.getElapsedCpuTime()
                prepare()
                checkActive(cancelled)
                val synthesisStart = SystemClock.elapsedRealtime()
                val cpuSynthesisStart = Process.getElapsedCpuTime()
                prepareMs = synthesisStart - started
                val timedFrom = if (includePreparation) started else synthesisStart
                synthesize { pcm ->
                    checkActive(cancelled)
                    if (pcm.isNotEmpty()) {
                        val arrived = SystemClock.elapsedRealtime()
                        val playbackStart = firstAt ?: arrived.also { firstAt = it }
                        // Model an immediate start and continuous consumption of available PCM.
                        val expected = playbackStart + sampleCount * 1000 / sampleRate
                        maxPlaybackGapMs = maxOf(maxPlaybackGapMs, arrived - expected)
                        pcmCallbacks++
                        wav.write(converter.convert(pcm))
                        sampleCount += pcm.size
                    }
                }
                synthesisMs = SystemClock.elapsedRealtime() - synthesisStart
                processCpuMs = Process.getElapsedCpuTime() - if (includePreparation) cpuStarted else cpuSynthesisStart
                checkActive(cancelled)
                check(sampleCount > 0L) { "The backend returned no PCM" }
                firstPcmMs = checkNotNull(firstAt) - timedFrom
                writeHeader(wav, sampleRate, sampleCount)
            }
            checkActive(cancelled)
            Files.move(temp.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            val totalMs = if (includePreparation) prepareMs + synthesisMs else synthesisMs
            Pass(firstPcmMs, totalMs, prepareMs, synthesisMs, sampleCount.toDouble() / sampleRate,
                pss.readPeak(), output, before, deviceReading(), pcmCallbacks = pcmCallbacks,
                maxPlaybackGapMs = maxPlaybackGapMs, processCpuMs = processCpuMs)
        } finally {
            temp.delete()
        }
    }

    private fun writeHeader(wav: RandomAccessFile, sampleRate: Int, sampleCount: Long) {
        val pcmBytes = sampleCount * 2
        require(pcmBytes <= Int.MAX_VALUE - 36L) { "Benchmark WAV exceeds the supported RIFF size" }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + pcmBytes.toInt())
        header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16).putShort(1).putShort(1)
        header.putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII)).putInt(pcmBytes.toInt())
        wav.seek(0)
        wav.write(header.array())
    }

    private fun checkActive(cancelled: () -> Boolean) {
        if (cancelled() || Thread.currentThread().isInterrupted) {
            throw CancellationException("Benchmark cancelled")
        }
    }

    /** Samples whole-process proportional set size during load, conditioning and synthesis. */
    private class PeakPss : Closeable {
        private val peak = AtomicLong(Debug.getPss())
        private val sampler = Executors.newSingleThreadScheduledExecutor()

        init {
            sampler.scheduleWithFixedDelay({ sample() }, 250, 250, TimeUnit.MILLISECONDS)
        }

        private fun sample() {
            peak.accumulateAndGet(Debug.getPss(), ::maxOf)
        }

        fun readPeak(): Long {
            sample()
            return peak.get()
        }

        override fun close() {
            sampler.shutdownNow()
        }
    }
}
