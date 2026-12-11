package dev.animetts.tts

internal data class NavigationPreparationItem(
    val text: String,
    val context: String? = null,
    val category: String = "speech",
    val label: String = text
)

internal data class NavigationPreparationProgress(
    val checked: Int = 0, val total: Int = 0,
    val generated: Int = 0, val generationMs: Long = 0, val generatedBytes: Long = 0, val skipped: Int = 0
) {
    val remainingMs get() = if (generated == 0) null else generationMs / generated * (total - checked)
    val remainingBytes get() = if (generated == 0) null else generatedBytes / generated * (total - checked)

    fun checked(ms: Long = 0, bytes: Long = 0, wasSkipped: Boolean = false) = copy(
        checked = checked + 1, generated = generated + if (bytes > 0) 1 else 0,
        generationMs = generationMs + ms, generatedBytes = generatedBytes + bytes,
        skipped = skipped + if (wasSkipped) 1 else 0
    )
}
