package dev.animetts.engine

enum class BackendId(
    val label: String,
    val sampleRate: Int,
    val cacheKey: String,
    val manifest: String,
    val modelFolder: String,
    val archiveFolder: String
) {
    FISH("Fish Audio S1-mini", FishEngine.SAMPLE_RATE, "s1mini-d4190d8-v1", "model-int8.json", "models", "int8"),
    POCKET("Pocket TTS Japanese Q8 (experimental)", 24000, "pocket-ja-91b310e-raw24k-v2",
        "model-pocket.json", "models-pocket", "pocket"),
    POCKET_BF16("Pocket TTS Japanese BF16 (experimental)", 24000, "pocket-ja-bf16-91b310e-raw24k-v2",
        "model-pocket-bf16.json", "models-pocket-bf16", "pocket-bf16"),
    POCKET_MIXED("Pocket Japanese Q8 + BF16 codec (experimental)", 24000, "pocket-ja-q8-bf16-91b310e-raw24k-v2",
        "model-pocket-mixed.json", "models-pocket-mixed", "pocket-mixed"),
    QWEN("Qwen3-TTS 0.6B (experimental)", 24000, "qwen3-tts-9e8a80c-raw24k-v1",
        "model-qwen.json", "models-qwen", "qwen");

    internal fun synthesisCacheKey(mode: ComputeMode): String = when (this) {
        FISH -> {
            val decoder = if (mode.statefulFish) "-stateful-dac-v1" else ""
            val transformer = if (mode.sharedFish) "-shared-slow-kv-v1" else ""
            val arena = if (mode.statefulFishArena) "-vocoder-arena-v1" else ""
            cacheKey + decoder + transformer + arena
        }
        QWEN -> if (mode.causalQwen) "$cacheKey-causal-stream-v1" else cacheKey
        else -> cacheKey
    }
}

internal data class ComputeMode(
    val statefulFish: Boolean = false, val sharedFish: Boolean = false, val causalQwen: Boolean = false,
    val arenaFish: Boolean = false
) {
    val statefulFishArena get() = statefulFish && arenaFish

    fun forBackend(id: BackendId): ComputeMode = when (id) {
        BackendId.FISH -> copy(causalQwen = false, arenaFish = statefulFishArena)
        BackendId.QWEN -> ComputeMode(causalQwen = causalQwen)
        else -> ComputeMode()
    }
}
