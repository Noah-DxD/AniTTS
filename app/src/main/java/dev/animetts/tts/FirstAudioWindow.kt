package dev.animetts.tts

/** Fallback can take ownership only until the first byte of audio is offered to Android. */
internal class FirstAudioWindow(private val start: Long, private val timeoutMs: Long?) {
    var firstMs: Long? = null
        private set
    val canFallback get() = firstMs == null && timeoutMs != null
    fun remaining(now: Long): Long =
        if (canFallback) (start + requireNotNull(timeoutMs) - now).coerceAtLeast(0L) else Long.MAX_VALUE
    fun accept(now: Long) { if (firstMs == null) firstMs = now - start }
}
