package dev.animetts.engine

import dev.animetts.storage.ProfileStore
import dev.animetts.storage.VoiceProfile
import java.io.Closeable

interface VoiceCondition

interface InferenceBackend : Closeable {
    val id: BackendId
    val provider: String
    fun preload(cancelled: () -> Boolean)
    fun prepare(profile: VoiceProfile, store: ProfileStore, cancelled: () -> Boolean): VoiceCondition
    fun warm(voice: VoiceCondition, cancelled: () -> Boolean)
    fun synthesize(text: String, voice: VoiceCondition, settings: GenerationSettings,
                   cancelled: () -> Boolean, pcm: (ShortArray) -> Unit)
    fun cancel()
}
