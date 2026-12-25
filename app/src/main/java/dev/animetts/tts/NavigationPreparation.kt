package dev.animetts.tts

/** The installed bank must remain intact while its replacement is staged. */
internal fun preparedSpace(directory: java.io.File): Long =
    (directory.usableSpace - 64L * 1024 * 1024).coerceAtLeast(0L)

internal fun NavigationPreparationItem.timeoutMs(): Long =
    if (context != null) 45_000L else (90_000L + text.length * 5_000L).coerceAtMost(300_000L)

internal data class NavigationPreparationItem(
    val text: String,
    val context: String? = null,
    val category: String = "speech",
    val label: String = text,
    val rate: Int? = null
)

internal data class NavigationPreparationProgress(
    val checked: Int = 0, val total: Int = 0,
    val generated: Int = 0, val generationMs: Long = 0, val generatedBytes: Long = 0, val skipped: Int = 0,
    val timeouts: Int = 0
) {
    val remainingMs get() = if (generated == 0) null else generationMs / generated * (total - checked)
    val remainingBytes get() = if (generated == 0) null else generatedBytes / generated * (total - checked)

    fun checked(ms: Long = 0, bytes: Long = 0, wasSkipped: Boolean = false, timedOut: Boolean = false) = copy(
        checked = checked + 1, generated = generated + if (bytes > 0) 1 else 0,
        generationMs = generationMs + ms, generatedBytes = generatedBytes + bytes,
        skipped = skipped + if (wasSkipped) 1 else 0,
        timeouts = timeouts + if (timedOut) 1 else 0
    )
}
