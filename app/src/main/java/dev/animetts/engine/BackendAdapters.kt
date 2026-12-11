package dev.animetts.engine

import dev.animetts.engine.pocket.PocketEngine
import dev.animetts.storage.ModelManager
import dev.animetts.storage.ProfileStore
import dev.animetts.storage.VoiceProfile
import dev.animetts.storage.allocateFishKvMemory
import java.io.File

internal fun createBackend(
    id: BackendId, model: ModelManager, threads: Int, mode: ComputeMode,
    graphTiming: ((String, Boolean, Long) -> Unit)? = null
): InferenceBackend = when (id) {
    BackendId.FISH -> FishBackend(model.modelDir, threads,
        if (mode.statefulFish) model.prepareStatefulFishDecoder() else null,
        if (mode.sharedFish) model.prepareSharedFishSlowCache() else null, mode.statefulFishArena, graphTiming)
    BackendId.POCKET -> GgufBackend(id, model, threads, "pocket-tts-ja-q8_0.gguf", "codec-q8_0-lm-q8_0.gguf")
    BackendId.POCKET_BF16 -> GgufBackend(id, model, threads, "pocket-tts-ja-bf16.gguf", "codec-bf16.gguf")
    BackendId.POCKET_MIXED -> GgufBackend(id, model, threads, "pocket-tts-ja-q8_0.gguf", "codec-bf16.gguf")
    BackendId.QWEN -> GgufBackend(id, model, threads, "qwen3-tts-0.6b-q4_0.gguf", "codec-q8_0-lm-q4_k_m.gguf", mode.causalQwen)
}

private data class FishVoice(val reference: Reference) : VoiceCondition

internal class FishBackend(
    dir: File, threads: Int, statefulDecoder: File?, sharedSlowDecode: File?, vocoderArena: Boolean,
    graphTiming: ((String, Boolean, Long) -> Unit)?
) : InferenceBackend {
    override val id = BackendId.FISH
    override val provider = "ONNX Runtime CPU · $threads threads" +
        (if (statefulDecoder != null) " · Stateful DAC" else "") +
        (if (sharedSlowDecode != null) " · Shared slow KV" else "") +
        (if (vocoderArena) " · Vocoder CPU arena" else "")
    private val engine = FishEngine(dir, threads, statefulDecoderDir = statefulDecoder,
        sharedSlowDecode = sharedSlowDecode, vocoderArena = vocoderArena, graphTiming = graphTiming).also {
        if (sharedSlowDecode != null) it.allocateSharedSlowCache = ::allocateFishKvMemory
    }

    fun observeNativeStage(observer: ((String?, Boolean) -> Unit)?) {
        engine.nativeStageObserver = observer
    }

    override fun preload(cancelled: () -> Boolean) = engine.preload(cancelled)
    override fun prepare(profile: VoiceProfile, store: ProfileStore, cancelled: () -> Boolean): VoiceCondition =
        FishVoice(Reference(profile.transcript, store.codes(profile) { engine.encode(it, cancelled) }))
    override fun warm(voice: VoiceCondition, cancelled: () -> Boolean) =
        engine.prepareVoice(listOf((voice as FishVoice).reference), cancelled)
    override fun synthesize(text: String, voice: VoiceCondition, settings: GenerationSettings,
                            cancelled: () -> Boolean, pcm: (ShortArray) -> Unit) =
        engine.synthesize(text, listOf((voice as FishVoice).reference), settings, cancelled, pcm)
    override fun cancel() = engine.cancel()
    override fun close() = engine.close()
}

private data class GgufVoice(val cache: File) : VoiceCondition

private class GgufBackend(
    override val id: BackendId, private val model: ModelManager, threads: Int, backbone: String, codec: String,
    qwenCausal: Boolean = false
) : InferenceBackend {
    private val engine = PocketEngine(
        File(model.modelDir, backbone), File(model.modelDir, codec), threads,
        qwen = id == BackendId.QWEN, buffered = id == BackendId.POCKET_BF16 || id == BackendId.POCKET_MIXED,
        qwenCausal = qwenCausal
    )
    override val provider = "codec.cpp CPU · ${engine.cpuThreads} threads" + if (qwenCausal) " · Causal stream" else ""

    override fun preload(cancelled: () -> Boolean) = Unit // Native construction loads the complete session.
    override fun prepare(profile: VoiceProfile, store: ProfileStore, cancelled: () -> Boolean): VoiceCondition =
        GgufVoice(store.ggufCondition(profile, id, model.revision, cancelled) { samples, output ->
            engine.prepare(samples, id.sampleRate, profile.transcript, output, cancelled)
        })
    override fun warm(voice: VoiceCondition, cancelled: () -> Boolean) = Unit
    override fun synthesize(text: String, voice: VoiceCondition, settings: GenerationSettings,
                            cancelled: () -> Boolean, pcm: (ShortArray) -> Unit) =
        engine.synthesize(text, (voice as GgufVoice).cache, settings, cancelled, pcm)
    override fun cancel() = engine.cancel()
    override fun close() = engine.close()
}
