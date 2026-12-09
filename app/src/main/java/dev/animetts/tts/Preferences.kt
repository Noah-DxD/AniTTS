package dev.animetts.tts

import android.content.Context

class Preferences(context: Context) {
    val data = context.getSharedPreferences("engine_settings", Context.MODE_PRIVATE)
    val threads get() = data.getInt("threads", 4).coerceIn(1, 8)
    val cacheMb get() = data.getInt("cacheMb", 64).coerceIn(0, 1024)
    val preload get() = data.getBoolean("preload", false)
    val statefulFish get() = data.getBoolean("statefulFish", false)
    val sharedFish get() = data.getBoolean("sharedFish", false)
    val causalQwen get() = data.getBoolean("causalQwen", false)
    val logging get() = data.getBoolean("logging", false)
    val fallback get() = data.getString("fallback", "") ?: ""
    val thresholdMs get() = data.getInt("thresholdMs", 2000).coerceIn(250, 30000)
    val temperature get() = data.getFloat("temperature", 0.8f).coerceIn(0.1f, 1.5f)
    val topP get() = data.getFloat("topP", 0.8f).coerceIn(0.1f, 1f)
}
