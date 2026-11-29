package dev.animetts.tts

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Binder
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal data class Format(val rate: Int, val encoding: Int, val channels: Int)
internal fun interface AudioSink { fun write(format: Format, bytes: ByteArray) }

internal object OfflineFallback {
    const val MARKER = "dev.animetts.fallback"
    private val providers = setOf("com.google.android.tts", "com.samsung.SMT")
    fun installed(context: Context): List<String> =
        context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
            .map { it.serviceInfo.packageName }.filter { it in providers && it != context.packageName }.distinct()

    fun synthesize(context: Context, pkg: String, locale: Locale, text: String, speed: Int,
                   stopped: () -> Boolean, sink: AudioSink) {
        check(pkg in installed(context)) { "Selected fallback engine is unavailable" }
        val expectedUid = context.packageManager.getApplicationInfo(pkg, 0).uid
        val init = CountDownLatch(1)
        var status = TextToSpeech.ERROR
        val tts = TextToSpeech(context, { status = it; init.countDown() }, pkg)
        val file = File.createTempFile("backup-speech-", ".wav", context.cacheDir)
        val identity = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var verified = false
        var success = false
        fun awaitResult(latch: CountDownLatch, timeoutMs: Long) {
            val until = SystemClock.elapsedRealtime() + timeoutMs
            while (!latch.await(25, TimeUnit.MILLISECONDS)) {
                if (stopped()) throw CancellationException()
                check(SystemClock.elapsedRealtime() < until) { "Fallback engine timed out" }
            }
            if (stopped()) throw CancellationException()
        }
        try {
            awaitResult(init, 5000)
            check(status == TextToSpeech.SUCCESS)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) = Unit
                override fun onDone(utteranceId: String) {
                    when (utteranceId) {
                        "identity" -> { verified = Binder.getCallingUid() == expectedUid; identity.countDown() }
                        "speech" -> { success = Binder.getCallingUid() == expectedUid; finished.countDown() }
                    }
                }
                @Deprecated("Android callback")
                override fun onError(utteranceId: String) {
                    if (utteranceId == "identity") identity.countDown() else finished.countDown()
                }
            })
            // Android may silently bind its default engine if an explicit package cannot bind.
            // Verify the callback's Binder identity before sending any private text.
            check(tts.playSilentUtterance(0, TextToSpeech.QUEUE_FLUSH, "identity") == TextToSpeech.SUCCESS)
            awaitResult(identity, 3000)
            check(verified) { "Android did not bind the selected fallback engine" }
            val voice = tts.voices.orEmpty().filter {
                it.locale.language == locale.language && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
            }.maxByOrNull { it.quality + if (it.locale.country == locale.country) 1000 else 0 }
                ?: error("Install an offline ${locale.displayLanguage} voice in the fallback engine")
            check(tts.setVoice(voice) == TextToSpeech.SUCCESS)
            check(tts.setSpeechRate(speed.coerceIn(25, 400) / 100f) == TextToSpeech.SUCCESS)
            val params = Bundle().apply {
                putBoolean(MARKER, true)
                putBoolean(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS, true)
                putBoolean(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, false)
            }
            check(tts.synthesizeToFile(text, params, file, "speech") == TextToSpeech.SUCCESS)
            awaitResult(finished, 30000)
            check(success) { "Offline fallback synthesis failed" }
            readWav(file, stopped, sink)
        } finally {
            tts.stop()
            tts.shutdown()
            file.delete()
        }
    }

    private fun readWav(file: File, stopped: () -> Boolean, sink: AudioSink) {
        RandomAccessFile(file, "r").use { r ->
            fun tag() = ByteArray(4).also { r.readFully(it) }.toString(Charsets.US_ASCII)
            fun uint() = Integer.reverseBytes(r.readInt()).toLong() and 0xffffffffL
            fun ushort() = java.lang.Short.reverseBytes(r.readShort()).toInt() and 0xffff
            require(tag() == "RIFF")
            uint()
            require(tag() == "WAVE")
            var format: Format? = null
            var block = 0
            while (r.filePointer + 8 <= r.length()) {
                val kind = tag()
                val size = uint()
                val end = r.filePointer + size
                require(end <= r.length())
                if (kind == "fmt ") {
                    require(size >= 16)
                    val type = ushort()
                    val channels = ushort()
                    val rate = uint().toInt()
                    uint()
                    block = ushort()
                    val bits = ushort()
                    val encoding = when {
                        type == 1 && bits == 16 -> AudioFormat.ENCODING_PCM_16BIT
                        type == 1 && bits == 8 -> AudioFormat.ENCODING_PCM_8BIT
                        type == 3 && bits == 32 -> AudioFormat.ENCODING_PCM_FLOAT
                        else -> error("Unsupported fallback PCM encoding")
                    }
                    require(channels in 1..2 && rate in 8000..192000 && block == channels * bits / 8)
                    format = Format(rate, encoding, channels)
                } else if (kind == "data") {
                    val audioFormat = requireNotNull(format)
                    require(size > 0 && size % block == 0L)
                    while (r.filePointer < end) {
                        if (stopped()) throw CancellationException()
                        val bytes = ByteArray(minOf(8192L, end - r.filePointer).toInt())
                        r.readFully(bytes)
                        sink.write(audioFormat, bytes)
                    }
                    return
                }
                r.seek(end + (size and 1))
            }
            error("Fallback returned an empty WAV")
        }
    }
}
