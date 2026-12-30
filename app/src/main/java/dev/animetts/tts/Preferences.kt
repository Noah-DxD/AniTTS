package dev.animetts.tts

import android.content.Context

class Preferences(context: Context) {
    val data = context.getSharedPreferences("engine_settings", Context.MODE_PRIVATE)
    val threads get() = data.getInt("threads", 4).coerceIn(1, 8)
    val cacheMb get() = data.getInt("cacheMb", 64).coerceIn(0, 1024)
    val navigationOnly get() = data.getBoolean("navigationOnly", false)
    val welcomed get() = data.getBoolean("welcomed", false)
    val navigationVoice get() = data.getString("navigationVoice", null)
    val voiceSource get() = data.getString("voiceSource", null)
    internal val variety get() = NavigationVariations.Variety.entries.firstOrNull {
        it.name == data.getString("variety", null)
    } ?: NavigationVariations.Variety.VARIED
    val packLimitMiB get() = data.getInt("packLimitMiB", 512).coerceIn(1, 32768)
    val preload get() = !navigationOnly && data.getBoolean("preload", false)
    val statefulFish get() = data.getBoolean("statefulFish", false)
    val sharedFish get() = data.getBoolean("sharedFish", false)
    val arenaFish get() = data.getBoolean("arenaFish", false)
    val causalQwen get() = data.getBoolean("causalQwen", false)
    val hybridNavigation get() = data.getBoolean("hybridNavigation", false)
    val navigationProfile get() = NavigationCatalog.Profile.entries.firstOrNull {
        it.name == data.getString("navigationProfile", null)
    } ?: NavigationCatalog.Profile.GENERIC
    internal val playbackPolicy get() = PlaybackPolicy.entries.firstOrNull {
        it.name == data.getString("playback", null)
    } ?: PlaybackPolicy.PROGRESSIVE
    val diagnostics get() = data.getBoolean("diagnostics", false)
    val dialogueProfile get() = if (navigationOnly) "kaoruko" else
        NavigationDialogue.normalizeProfile(data.getString("dialogueProfile", null))
    val history get() = data.getBoolean("navigationHistory", false)
    val autoLearn get() = !navigationOnly && history && data.getBoolean("autoLearn", false) && learnedNavigationMb > 0
    val generateNavigationClips get() = data.getBoolean("generateNavigationClips", false)
    val learnedNavigationMb get() = data.getInt("learnedNavigationMb", 32).coerceIn(0, 256)
    val logging get() = data.getBoolean("logging", false)
    val fallback get() = data.getString("fallback", "") ?: ""
    val thresholdMs get() = data.getInt("thresholdMs", 2000).coerceIn(250, 30000)
    val temperature get() = data.getFloat("temperature", 0.8f).coerceIn(0.1f, 1.5f)
    val topP get() = data.getFloat("topP", 0.8f).coerceIn(0.1f, 1f)
}
