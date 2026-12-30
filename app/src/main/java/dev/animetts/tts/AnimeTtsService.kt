package dev.animetts.tts

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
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
        if (rt.prefs.navigationOnly || !rt.models.ready || rt.profiles.active() == null) return TextToSpeech.LANG_MISSING_DATA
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
        if (rt.prefs.navigationOnly || !rt.models.ready) return emptyList()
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
        // Maps uses the dedicated prepared-audio provider, independent of system TTS.
        if (rt.prefs.navigationOnly) {
            callback.error(TextToSpeech.ERROR_SERVICE)
            return
        }
        val debug = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val trace = if (debug && request.params.getBoolean("dev.animetts.trace") && rt.backend == BackendId.FISH) {
            LiveSynthesisTrace(rt.prefs.statefulFish)
        } else null
        val ownRequest = request.callerUid == applicationInfo.uid
        val start = SystemClock.elapsedRealtime()
        val epoch = rt.history.epoch
        val details = !ownRequest && rt.prefs.diagnostics
        val policy = rt.prefs.playbackPolicy
        val incoming = request.charSequenceText.toString()
        val caller = runCatching { packageManager.getPackagesForUid(request.callerUid)?.singleOrNull() }.getOrNull()
        val report = if (!ownRequest && (details || rt.prefs.history)) {
            val detailed = rt.prefs.history && NavigationCallers.accepted(caller, debug)
            if (details || detailed) {
                val locale = language(request.language)?.toLanguageTag() ?: "unknown"
                val selection = when {
                    request.voiceName.isNullOrBlank() -> "implicit"
                    request.voiceName.startsWith("active:") -> "active"
                    else -> "specific"
                }
                RequestRecord(request.callerUid, caller, locale, selection, rt.backend.name,
                    request.speechRate, request.pitch, policy.name, incoming.takeIf { detailed })
            } else null
        } else null
        fun event(phase: String) {
            if (details && report != null && rt.prefs.diagnostics)
                Log.i("AniTTS", "id=${report.id} event=$phase elapsedMs=${SystemClock.elapsedRealtime() - start}")
        }
        event("start uid=${request.callerUid} package=${report?.caller} language=${report?.language} voice=${report?.requestedVoice} policy=$policy")
        val navigationPreview = ownRequest && request.params.getBoolean("dev.animetts.navigationPreview")
        val job = Job(trace,
            bypassCache = (ownRequest && request.params.getBoolean("dev.animetts.fullSynthesis")) ||
                (debug && request.params.getBoolean("dev.animetts.bypassCache")),
            skipWholeNavigation = navigationPreview || (debug && request.params.getBoolean("dev.animetts.modularOnly")),
            navigationPreview = navigationPreview, playback = policy, report = report, epoch = epoch,
            playbackOnly = caller == PredictiveNavigationProvider.MAPS_PACKAGE)
        current.set(job)
        try {
            require(!request.params.getBoolean(OfflineFallback.MARKER, false))
            val name = request.voiceName?.takeIf { it.isNotBlank() }
            val profileId = name?.substringBefore(':')?.takeUnless { it == "active" }
            val locale = if (name != null) {
                require(name.contains(':'))
                requireNotNull(languages.firstOrNull { it.toLanguageTag() == name.substringAfter(':') })
            } else requireNotNull(language(request.language ?: loaded.takeIf { rt.supports(it) }?.language ?: "ja"))
            if (report != null) report.availability = onIsLanguageAvailable(locale.language, locale.country, request.variant)
            var text = incoming
            if (!ownRequest && request.pitch == 100 && locale == Locale.JAPAN &&
                NavigationCallers.accepted(caller, debug) && rt.prefs.dialogueProfile != "original") {
                val selectedProfile = rt.prefs.dialogueProfile
                val indexed = selectedProfile == "kaoruko" && rt.hasBankFor(profileId)
                if (indexed) job.kaorukoSource = incoming
                // The worker needs the exact original for both indexed lookup and fallback.
                val result = if (indexed) NavigationDialogue.Result(incoming, incoming, selectedProfile,
                    reason = "indexed lookup") else runCatching { NavigationDialogue.transform(incoming, selectedProfile) }.getOrElse {
                    NavigationDialogue.Result(incoming, incoming, selectedProfile, reason = "transform error")
                }
                if (result.changed && rt.exactPreparedFor(result.text, request.speechRate, profileId)) {
                    text = result.text
                    job.requirePrepared = true
                    job.fallbackText = incoming
                    report?.text = text
                    if (details) Log.i("AniTTS", "event=dialogue profile=${result.profile} kind=${result.kind} prepared=true")
                } else if (details) {
                    Log.i("AniTTS", "event=dialogue profile=${result.profile} kind=${result.kind} changed=${result.changed} reason=${result.reason}")
                }
            }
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
                    if (callback.start(audio.rate, audio.encoding, audio.channels) != TextToSpeech.SUCCESS) {
                        report?.error = "callback start failed"
                        throw CancellationException()
                    }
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
                    if (job.stopped.get()) throw CancellationException()
                    if (callback.audioAvailable(bytes, offset, count) != TextToSpeech.SUCCESS) {
                        report?.error = "PCM callback failed"
                        throw CancellationException()
                    }
                    if (report != null && report.firstMs < 0) {
                        report.firstMs = SystemClock.elapsedRealtime() - start
                        event("first-pcm source=${report.source} reason=${report.reason} parser=${report.parser}")
                    }
                    trace?.accepted(count)
                    offset += count
                }
            }
        } catch (_: CancellationException) {
            if (!job.stopped.get()) {
                if (report?.error.isNullOrEmpty()) report?.error = "output interrupted"
                trace?.consumer("callback-error")
                callback.error(TextToSpeech.ERROR_OUTPUT)
            }
        } catch (_: IllegalArgumentException) {
            report?.error = "invalid request"
            trace?.consumer("callback-error")
            callback.error(TextToSpeech.ERROR_INVALID_REQUEST)
        } catch (e: Exception) {
            report?.error = e.javaClass.simpleName
            trace?.consumer("callback-error")
            callback.error(if (rt.models.ready) TextToSpeech.ERROR_SYNTHESIS else TextToSpeech.ERROR_NOT_INSTALLED_YET)
        } finally {
            current.compareAndSet(job, null)
            report?.cancelled = job.stopped.get()
            try {
                trace?.consumer("cleaning-request")
                rt.cancel(job)
                trace?.consumer("callback-done")
                if (callback.done() != TextToSpeech.SUCCESS && report != null && !report.cancelled && report.error.isEmpty())
                    report.error = "completion callback failed"
            } finally {
                trace?.finish()
                if (report != null) {
                    report.totalMs = SystemClock.elapsedRealtime() - start
                    if (details && rt.prefs.diagnostics) Log.i("AniTTS", "event=finish ${report.json()}")
                    rt.completeRequest(job)
                }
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
