package dev.animetts.test

import android.os.Bundle
import dev.animetts.tts.Runtime
import java.io.File
import java.util.concurrent.ExecutionException

/** Lab-only smoke test. Never replace a user's library, start preload or select a voice. */
internal fun exerciseIndexedPack(rt: Runtime, input: File, result: Bundle) {
    val prefs = rt.prefs
    val id = requireNotNull(rt.profiles.active()).id
    check(rt.bankBytes(null) == 0L && !prefs.navigationOnly && !prefs.preload)
    val modeSet = prefs.data.contains("navigationOnly")
    val limitSet = prefs.data.contains("packLimitMiB")
    val limit = prefs.packLimitMiB
    val opus = File(input, "review.anv")
    val pcm = File(input, "comparison.anv")
    val mib = 1024L * 1024
    check(opus.length() > mib && pcm.length() > opus.length() + mib)
    fun install(file: File) = file.inputStream().use {
        rt.importPreparedNavigation(it, 100, libraryProfile = id)
    }
    fun reject(action: () -> Unit) {
        try {
            action()
            error("Expected rejection")
        } catch (e: ExecutionException) {
            check(e.cause is IllegalArgumentException) { "Unexpected failure: ${e.cause}" }
        }
    }
    try {
        rt.setNavigationOnly(true)
        check(prefs.navigationOnly && !prefs.preload)
        rt.setPackLimit(((pcm.length() + mib - 1) / mib).toInt())
        val count = install(pcm)
        check(!rt.bankDetails(id).compressed)
        val options = opus.inputStream().use { rt.importOptions(id, it) }
        val sources = File(input, "coverage-cues.txt").takeIf { it.isFile }?.readLines()
        val summary = mutableListOf<String>()
        for (choice in options) {
            val installed = opus.inputStream().use {
                rt.importPreparedNavigation(it, 100, libraryProfile = id, choice = choice)
            }
            val current = rt.bankDetails(id)
            check(current.instructions == choice.instructions && current.recordings == choice.recordings)
            check(installed == choice.recordings && rt.bankBytes(id) == choice.bytes)
            if (sources != null) {
                check(sources.size == current.instructions && sources.toSet().size == sources.size)
                val scope = requireNotNull(rt.libraryScope(100))
                for (raw in sources) {
                    val offer = requireNotNull(rt.preloadLibrary(raw, 100, scope))
                    check(offer.pcm.isNotEmpty())
                }
                check(rt.preloadLibrary(sources.first() + "?", 100, scope) == null)
            }
            summary.add("${choice.edition}=$installed/${choice.bytes}")
        }
        result.putString("editions", summary.joinToString())
        result.putInt("verified_keys_per_edition", sources?.size ?: 0)
        check(rt.bankDetails(id).recordings == count)
        val details = rt.bankDetails(id)
        check(details.compressed && rt.bankBytes(id) == opus.length())
        val scope = requireNotNull(rt.libraryScope(100))
        rt.setPackLimit(((opus.length() + mib - 1) / mib).toInt())
        reject { rt.setPackLimit(1) }
        reject { install(pcm) }
        check(rt.libraryScope(100) == scope && rt.bankBytes(id) == opus.length())
        val text = details.sample
        val preview = rt.bankPreview(id, text)
        try {
            val first = requireNotNull(rt.preloadLibrary(text, 100, scope))
            val wav = preview.readBytes()
            check(wav.size > 44 && wav.copyOfRange(0, 4).decodeToString() == "RIFF")
            val nextPreview = rt.bankPreview(id, text)
            try { check(wav.contentEquals(nextPreview.readBytes())) } finally { nextPreview.delete() }
            check(rt.preloadLibrary(text + "?", 100, scope) == null)
            check(rt.libraryScope(99) == null)
            val again = requireNotNull(rt.preloadLibrary(text, 100, scope))
            check(again.pcm.contentEquals(first.pcm))
            val other = rt.profiles.list().firstOrNull { it.id != id }
            if (other != null) {
                try {
                    rt.profiles.select(other.id)
                    check(rt.libraryScope(100) == null)
                    check(rt.preloadLibrary(text, 100, scope) == null)
                    check(!rt.confirmLibraryPlayback(text, 100, scope, again.token))
                    check(runCatching { rt.predictiveScopeId(100) }.isFailure)
                    result.putBoolean("other_voice_blocked", true)
                } finally { rt.profiles.select(id) }
                check(rt.libraryScope(100) == scope)
            }
            check(rt.confirmLibraryPlayback(text, 100, scope, again.token))
            check(!rt.confirmLibraryPlayback(text, 100, scope, again.token))
        } finally { preview.delete() }
        result.putInt("recordings", count)
        result.putBoolean("model_installed", rt.models.ready)
        result.putBoolean("budget_preserved", true)
    } finally {
        try {
            rt.removeBank(id)
        } finally {
            rt.setNavigationOnly(false)
            rt.setPackLimit(limit)
            val editor = prefs.data.edit()
            if (!modeSet) editor.remove("navigationOnly")
            if (!limitSet) editor.remove("packLimitMiB")
            check(editor.commit())
        }
    }
    check(!prefs.navigationOnly && rt.bankBytes(null) == 0L && rt.profiles.active()?.id == id)
    result.putBoolean("studio_restored", true)
}

/** Explicit, reversible stationary run. Refuse an occupied installation or a different bank. */
internal fun packSession(rt: Runtime, input: File, result: Bundle, start: Boolean) {
    val id = requireNotNull(rt.profiles.active()).id
    val marker = File(input, "session-scope")
    val prefs = rt.prefs
    if (start) {
        check(!prefs.data.contains("navigationOnly") && !prefs.preload)
        check(rt.bankBytes(null) == 0L && !marker.exists())
        val bank = File(input, "session.anv")
        check(bank.isFile && marker.createNewFile())
        try {
            rt.setNavigationOnly(true)
            val n = bank.inputStream().use { rt.importPreparedNavigation(it, 100, libraryProfile = id) }
            marker.writeText(requireNotNull(rt.libraryScope(100)))
            result.putInt("recordings", n)
            result.putBoolean("model_installed", rt.models.ready)
        } catch (e: Exception) {
            rt.removeBank(id)
            rt.setNavigationOnly(false)
            check(prefs.data.edit().remove("navigationOnly").commit())
            marker.delete()
            throw e
        }
    } else {
        check(prefs.navigationOnly && marker.isFile && marker.readText() == rt.libraryScope(100))
        rt.removeBank(id)
        rt.setNavigationOnly(false)
        check(prefs.data.edit().remove("navigationOnly").commit())
        check(marker.delete())
    }
    check(prefs.navigationOnly == start)
    result.putBoolean("navigation", prefs.navigationOnly)
}
