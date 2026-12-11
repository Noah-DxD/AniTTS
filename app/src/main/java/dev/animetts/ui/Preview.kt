package dev.animetts.ui

import android.content.Context
import android.media.AudioFormat
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/** Playback goes through the same Android framework queue as navigation and Settings previews. */
internal class Preview(private val context: Context, private val update: (String) -> Unit) : Closeable {
    private var client: TextToSpeech? = null
    @Volatile private var initialized = false
    private val probeId = "engine-identity-" + UUID.randomUUID().toString()
    private var current: String? = null
    private var file: RandomAccessFile? = null
    private var partial: File? = null
    private var rate = 0
    private var channels = 1
    private var bits = 16
    private var firstMs = -1L
    private var start = 0L
    var last: File? = null
        private set

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(id: String) = Unit
        override fun onBeginSynthesis(id: String, sampleRate: Int, audioFormat: Int, channelCount: Int) = synchronized(this@Preview) {
            if (id != current) return@synchronized
            rate = sampleRate
            channels = channelCount
            bits = when (audioFormat) {
                AudioFormat.ENCODING_PCM_8BIT -> 8
                AudioFormat.ENCODING_PCM_FLOAT -> 32
                else -> 16
            }
        }
        override fun onAudioAvailable(id: String, audio: ByteArray) = synchronized(this@Preview) {
            if (id != current) return@synchronized
            if (firstMs < 0) {
                firstMs = SystemClock.elapsedRealtime() - start
                update("Playing · first PCM ${firstMs} ms")
            }
            try { file?.write(audio) } catch (_: java.io.IOException) { discardRecording() }
            Unit
        }
        override fun onDone(id: String) = synchronized(this@Preview) {
            if (id == probeId) {
                initialized = android.os.Binder.getCallingUid() == android.os.Process.myUid()
                return@synchronized
            }
            if (id != current) return@synchronized
            current = null
            try {
                val out = requireNotNull(file)
                val size = out.length() - 44
                check(size > 0 && rate > 0)
                out.seek(0)
                fun word(i: Int) = out.writeShort(java.lang.Short.reverseBytes(i.toShort()).toInt())
                fun dword(i: Int) = out.writeInt(Integer.reverseBytes(i))
                out.writeBytes("RIFF"); dword(size.toInt() + 36); out.writeBytes("WAVEfmt ")
                dword(16); word(if (bits == 32) 3 else 1); word(channels); dword(rate)
                dword(rate * channels * bits / 8); word(channels * bits / 8); word(bits)
                out.writeBytes("data"); dword(size.toInt())
                out.close()
                val newFile = requireNotNull(partial)
                last?.delete()
                last = newFile
                file = null; partial = null
                update("Finished · first PCM ${firstMs} ms · playback complete ${SystemClock.elapsedRealtime() - start} ms")
            } catch (_: Exception) {
                discardRecording()
                update("Playback finished. WAV capture unavailable.")
            }
        }
        @Deprecated("Android callback")
        override fun onError(id: String) = failed(id, "Synthesis failed. Check model integrity and the reference recording.")
        override fun onStop(id: String, interrupted: Boolean) = failed(id, "Stopped")
    }
    init {
        client = TextToSpeech(context, { result ->
            if (result == TextToSpeech.SUCCESS) android.os.Handler(android.os.Looper.getMainLooper()).post {
                client?.playSilentUtterance(0, TextToSpeech.QUEUE_ADD, probeId)
            }
        }, context.packageName)
        client?.setOnUtteranceProgressListener(listener)
    }
    fun play(
        text: String, voiceId: String, speed: Float, temperature: Float? = null, topP: Float? = null,
        fullSynthesis: Boolean = false, navigationPreview: Boolean = false
    ) {
        check(initialized) { "The Android TTS connection is starting. Try again shortly." }
        val tts = requireNotNull(client)
        val voice = requireNotNull(tts.voices?.firstOrNull { it.name == voiceId }) { "Install the model and create a voice first" }
        stop()
        require(tts.setVoice(voice) == TextToSpeech.SUCCESS)
        require(tts.setSpeechRate(speed) == TextToSpeech.SUCCESS)
        val id = UUID.randomUUID().toString()
        synchronized(this) {
            current = id
            rate = 0; firstMs = -1
            partial = File.createTempFile("voice-preview-", ".wav", context.cacheDir)
            file = RandomAccessFile(partial!!, "rw").apply { setLength(44); seek(44) }
            start = SystemClock.elapsedRealtime()
        }
        update("Generating speech…")
        val options = Bundle().apply {
            putBoolean("dev.animetts.fishOnly", true)
            if (fullSynthesis) putBoolean("dev.animetts.fullSynthesis", true)
            if (navigationPreview) putBoolean("dev.animetts.navigationPreview", true)
            if (temperature != null) putFloat("dev.animetts.temperature", temperature)
            if (topP != null) putFloat("dev.animetts.topP", topP)
        }
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, options, id) != TextToSpeech.SUCCESS) failed(id, "Android rejected the synthesis request")
    }
    @Synchronized private fun failed(id: String, message: String) {
        if (id != current) return
        current = null
        discardRecording()
        update(message)
    }
    private fun discardRecording() { runCatching { file?.close() }; file = null; partial?.delete(); partial = null }
    fun stop() {
        synchronized(this) { current = null; discardRecording() }
        client?.stop()
    }
    override fun close() { stop(); client?.shutdown(); client = null; last?.delete() }
}
