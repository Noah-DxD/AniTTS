package dev.animetts.storage

import android.os.SharedMemory
import dev.animetts.engine.FishKvAllocation

/** ART direct byte buffers charge the managed heap. Map the large KV state outside it. */
internal fun allocateFishKvMemory(bytes: Int): FishKvAllocation {
    val memory = SharedMemory.create("AniTTS Fish KV", bytes)
    try {
        val mapping = memory.mapReadWrite()
        return object : FishKvAllocation {
            override val buffer = mapping

            override fun close() {
                try {
                    SharedMemory.unmap(mapping)
                } finally {
                    memory.close()
                }
            }
        }
    } catch (error: Throwable) {
        memory.close()
        throw error
    }
}
