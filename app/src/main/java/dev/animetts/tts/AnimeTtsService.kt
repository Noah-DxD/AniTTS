package dev.animetts.tts

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import dev.animetts.engine.BackendId
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference

internal val languages = listOf(Locale.JAPAN, Locale.US, Locale.forLanguageTag("nl-NL"))
internal fun language(code: String?) = languages.firstOrNull {
    it.language.equals(code, true) || it.isO3Language.equals(code, true)
}
internal fun voiceId(id: String?, locale: Locale) = "${id ?: "active"}:${locale.toLanguageTag()}"

class AnimeTtsService : TextToSpeechService() {
    private val rt by lazy { Runtime.get(this) }
    private val current = AtomicReference<Job?>(null)
    @Volatile private var loaded = Locale.JAPAN

    override fun onCreate() {
        super.onCreate()
        if (rt.prefs.preload && rt.models.ready) rt.preload()
    }
    override fun onGetLanguage() = (loaded.takeIf { rt.supports(it) } ?: Locale.JAPAN).let {
        arrayOf(it.isO3Language, it.isO3Country, "")
    }
    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        val locale = language(lang) ?: return TextToSpeech.LANG_NOT_SUPPORTED
        if (!rt.supports(locale)) return TextToSpeech.LANG_NOT_SUPPORTED
        if (!rt.models.ready || rt.profiles.active() == null) return TextToSpeech.LANG_MISSING_DATA
        return if (!country.isNullOrEmpty() && (locale.country.equals(country, true) || locale.isO3Country.equals(country, true)))
            TextToSpeech.LANG_COUNTRY_AVAILABLE else TextToSpeech.LANG_AVAILABLE
    }
    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        val result = onIsLanguageAvailable(lang, country, variant)
        if (result >= 0) loaded = requireNotNull(language(lang))
        return result
    }
    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? =
        language(lang)?.takeIf { rt.supports(it) }?.let { voiceId(null, it) }
    override fun onGetVoices(): List<Voice> {
        if (!rt.models.ready) return emptyList()
        val ids = rt.profiles.list().map { it.id }
        if (ids.isEmpty()) return emptyList()
        return (listOf("active") + ids).flatMap { id ->
            languages.filter { rt.supports(it) }.map { locale ->
                Voice(voiceId(id, locale), locale, Voice.QUALITY_HIGH, Voice.LATENCY_HIGH, false,
                    setOf(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS))
            }
        }
    }
    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (onGetVoices().any { it.name == voiceName }) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    override fun onLoadVoice(voiceName: String?): Int {
        val result = onIsValidVoiceName(voiceName)
        if (result == TextToSpeech.SUCCESS) loaded = Locale.forLanguageTag(voiceName!!.substringAfter(':'))
        return result
    }
    override fun onGetFeaturesForLanguage(lang: String?, country: String?, variant: String?): Set<String> =
        if (language(lang)?.let { rt.supports(it) } != true) emptySet()
        else setOf(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS)

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val debug = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val trace = if (debug && request.params.getBoolean("dev.animetts.trace") && rt.backend == BackendId.FISH) {
            LiveSynthesisTrace(rt.prefs.statefulFish)
        } else null
        val ownRequest = request.callerUid == applicationInfo.uid
        val navigationPreview = ownRequest && request.params.getBoolean("dev.animetts.navigationPreview")
        val job = Job(trace,
            bypassCache = (ownRequest && request.params.getBoolean("dev.animetts.fullSynthesis")) ||
                (debug && request.params.getBoolean("dev.animetts.bypassCache")),
            skipWholeNavigation = navigationPreview || (debug && request.params.getBoolean("dev.animetts.modularOnly")),
            navigationPreview = navigationPreview)
        current.set(job)
        try {
            require(!request.params.getBoolean(OfflineFallback.MARKER, false))
            val name = request.voiceName?.takeIf { it.isNotBlank() }
            val profileId = name?.substringBefore(':')?.takeUnless { it == "active" }
            val locale = if (name != null) {
                require(name.contains(':'))
                requireNotNull(languages.firstOrNull { it.toLanguageTag() == name.substringAfter(':') })
            } else requireNotNull(language(request.language ?: loaded.takeIf { rt.supports(it) }?.language ?: "ja"))
            val text = request.charSequenceText.toString()
            require(text.isNotBlank())
            var format: Format? = null
            val options = if (request.params.containsKey("dev.animetts.temperature")) dev.animetts.engine.GenerationSettings(
                temperature = request.params.getFloat("dev.animetts.temperature", 0.8f).coerceIn(0.1f, 1.5f),
                topP = request.params.getFloat("dev.animetts.topP", 0.8f).coerceIn(0.1f, 1f)) else null
            rt.run(job, text, profileId, locale, request.speechRate,
                !request.params.getBoolean("dev.animetts.fishOnly"), options, request.pitch) { audio, bytes ->
                if (job.stopped.get()) throw CancellationException()
                if (format == null) {
                    trace?.consumer("callback-start")
                    if (callback.start(audio.rate, audio.encoding, audio.channels) != TextToSpeech.SUCCESS) throw CancellationException()
                    format = audio
                }
                check(format == audio)
                val frameBytes = audio.channels * when (audio.encoding) {
                    android.media.AudioFormat.ENCODING_PCM_8BIT -> 1
                    android.media.AudioFormat.ENCODING_PCM_FLOAT -> 4
                    else -> 2
                }
                val max = callback.maxBufferSize / frameBytes * frameBytes
                check(max > 0)
                var offset = 0
                while (offset < bytes.size) {
                    val count = minOf(max, bytes.size - offset)
                    trace?.consumer("callback-audio")
                    if (job.stopped.get() || callback.audioAvailable(bytes, offset, count) != TextToSpeech.SUCCESS)
                        throw CancellationException()
                    trace?.accepted(count)
                    offset += count
                }
            }
        } catch (_: CancellationException) {
            if (!job.stopped.get()) {
                trace?.consumer("callback-error")
                callback.error(TextToSpeech.ERROR_OUTPUT)
            }
        } catch (_: IllegalArgumentException) {
            trace?.consumer("callback-error")
            callback.error(TextToSpeech.ERROR_INVALID_REQUEST)
        } catch (_: Exception) {
            trace?.consumer("callback-error")
            callback.error(if (rt.models.ready) TextToSpeech.ERROR_SYNTHESIS else TextToSpeech.ERROR_NOT_INSTALLED_YET)
        } finally {
            current.compareAndSet(job, null)
            try {
                trace?.consumer("cleaning-request")
                rt.cancel(job)
                trace?.consumer("callback-done")
                callback.done()
            } finally {
                trace?.finish()
            }
        }
    }
    override fun onStop() {
        current.get()?.let { job ->
            job.trace?.requestStop()
            rt.cancel(job)
        }
    }
    override fun onDestroy() { onStop(); rt.release(); super.onDestroy() }
}

class VoiceDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val result = Intent()
        if (intent.action == TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT) {
            val locale = language(intent.getStringExtra("language") ?: "jpn")
            result.putExtra(TextToSpeech.Engine.EXTRA_SAMPLE_TEXT, when (locale?.language) {
                "en" -> "Turn right at the next intersection."
                "nl" -> "Sla rechtsaf bij het volgende kruispunt."
                else -> "次の交差点を右折してください。"
            })
            setResult(if (locale != null && Runtime.get(this).supports(locale)) TextToSpeech.LANG_AVAILABLE
                else TextToSpeech.LANG_NOT_SUPPORTED, result)
        } else {
            val rt = Runtime.get(this)
            val ready = rt.models.ready && rt.profiles.active() != null
            val names = ArrayList(languages.filter { rt.supports(it) }.map { "${it.isO3Language}-${it.isO3Country}" })
            result.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, if (ready) names else arrayListOf())
            result.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, if (ready) arrayListOf() else names)
            setResult(if (ready) TextToSpeech.Engine.CHECK_VOICE_DATA_PASS else TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL, result)
        }
        finish()
    }
}
