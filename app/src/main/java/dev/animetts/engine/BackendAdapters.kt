package dev.animetts.engine

import dev.animetts.engine.pocket.PocketEngine
import dev.animetts.storage.ModelManager
import dev.animetts.storage.ProfileStore
import dev.animetts.storage.VoiceProfile
import java.io.File

internal fun createBackend(id: BackendId, model: ModelManager, threads: Int): InferenceBackend = when (id) {
    BackendId.FISH -> FishBackend(model.modelDir, threads)
    BackendId.POCKET, BackendId.QWEN -> GgufBackend(id, model.modelDir, model.revision, threads)
}

private data class FishVoice(val reference: Reference) : VoiceCondition

private class FishBackend(dir: File, threads: Int) : InferenceBackend {
    override val id = BackendId.FISH
    override val provider = "ONNX Runtime CPU · $threads threads"
    private val engine = FishEngine(dir, threads)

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

private class GgufBackend(override val id: BackendId, dir: File, private val revision: String, threads: Int) : InferenceBackend {
    private val engine = PocketEngine(dir, threads, qwen = id == BackendId.QWEN)
    override val provider = "codec.cpp CPU · ${engine.cpuThreads} threads"

    override fun preload(cancelled: () -> Boolean) = Unit // Native construction loads the complete session.
    override fun prepare(profile: VoiceProfile, store: ProfileStore, cancelled: () -> Boolean): VoiceCondition =
        GgufVoice(store.ggufCondition(profile, id, revision, cancelled) { samples, output ->
            engine.prepare(samples, id.sampleRate, profile.transcript, output, cancelled)
        })
    override fun warm(voice: VoiceCondition, cancelled: () -> Boolean) = Unit
    override fun synthesize(text: String, voice: VoiceCondition, settings: GenerationSettings,
                            cancelled: () -> Boolean, pcm: (ShortArray) -> Unit) =
        engine.synthesize(text, (voice as GgufVoice).cache, settings, cancelled, pcm)
    override fun cancel() = engine.cancel()
    override fun close() = engine.close()
}
