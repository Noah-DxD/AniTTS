package dev.animetts.test

import android.os.Bundle
import android.os.SystemClock
import dev.animetts.engine.FishEngine
import dev.animetts.engine.GenerationSettings
import dev.animetts.engine.Reference
import dev.animetts.storage.ModelManager
import dev.animetts.storage.ProfileStore
import dev.animetts.storage.allocateFishKvMemory
import dev.animetts.tts.BackendBenchmark
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

internal fun runFishTransformerProbe(
    args: Bundle, models: ModelManager, profiles: ProfileStore, output: File, report: Bundle
) {
    check(models.ready) { "Install the pinned Fish INT8 model first" }
    val hash = args.getString("referenceSha256")
    val profile = requireNotNull(if (hash == null) profiles.active() else profiles.list().firstOrNull {
        it.audioHash.equals(hash, ignoreCase = true)
    }) { "Choose an installed reference profile" }
    val threads = args.getString("threads", "8").toInt().also { require(it in 1..8) }
    val compact = args.getString("compact") == "true"
    val shared = args.getString("shared") == "true"
    require(!compact || !shared) { "Select one slow-transformer experiment" }
    val profiling = args.getString("profileOps") == "true"
    val modes = File(output, "fish-transformer-${UUID.randomUUID()}")
    check(modes.mkdirs())
    val stageMs = linkedMapOf<String, Long>()
    val materializeStart = SystemClock.elapsedRealtime()
    val stateful = models.prepareStatefulFishDecoder()
    val projection = if (compact) models.prepareCompactFishProjection() else null
    val sharedGraph = if (shared) models.prepareSharedFishSlowCache() else null
    report.putLong("prepare_assets_ms", SystemClock.elapsedRealtime() - materializeStart)
    FishEngine(models.modelDir, threads, statefulDecoderDir = stateful,
        compactSlowDecode = projection, sharedSlowDecode = sharedGraph,
        slowDecodeProfile = if (profiling) File(modes, "slow-decode") else null
    ) { graph, load, nanos ->
        val name = if (load) "$graph-load" else graph
        stageMs[name] = (stageMs[name] ?: 0) + nanos
    }.use { engine ->
        if (shared) engine.allocateSharedSlowCache = ::allocateFishKvMemory
        val reference = Reference(profile.transcript, profiles.codes(profile) { engine.encode(it) })
        engine.preload()
        val synthesisStart = SystemClock.elapsedRealtime()
        val codes = MessageDigest.getInstance("SHA-256")
        val store = ByteBuffer.allocate(88).order(ByteOrder.BIG_ENDIAN)
        var frames = 0
        engine.acousticFrameObserver = { frame ->
            store.clear()
            frame.forEach { store.putLong(it) }
            codes.update(store.array())
            frames++
        }
        var samples = 0
        val wav = File(modes, "speech.wav")
        RandomAccessFile(wav, "rw").use { file ->
            file.seek(44)
            engine.synthesize(args.getString("text", BackendBenchmark.DEFAULT_SENTENCE), listOf(reference),
                GenerationSettings(seed = 42L), { false }) { block ->
                if (samples == 0) report.putLong("first_pcm_ms", SystemClock.elapsedRealtime() - synthesisStart)
                val pcm = ByteBuffer.allocate(block.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                pcm.asShortBuffer().put(block)
                file.write(pcm.array())
                samples += block.size
            }
            report.putLong("synthesis_ms", SystemClock.elapsedRealtime() - synthesisStart)
            check(samples == frames * 2048 && frames > 0) { "Unexpected number of generated samples" }
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt(samples * 2 + 36).put("WAVEfmt ".toByteArray())
            header.putInt(16).putShort(1).putShort(1).putInt(FishEngine.SAMPLE_RATE).putInt(FishEngine.SAMPLE_RATE * 2)
            header.putShort(2).putShort(16).put("data".toByteArray()).putInt(samples * 2)
            file.seek(0)
            file.write(header.array())
        }
        engine.acousticFrameObserver = null
        if (profiling) report.putString("operator_profile", engine.finishSlowDecodeProfile().absolutePath)
        report.putString("waveform", wav.absolutePath)
        report.putInt("acoustic_frames", frames)
        report.putString("code_digest", codes.digest().joinToString("") { "%02x".format(it) })
        report.putString("stage_ns", stageMs.entries.joinToString(",") { "${it.key}=${it.value}" })
    }
}
