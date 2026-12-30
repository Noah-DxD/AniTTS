package dev.animetts.test

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.ScrollView
import android.widget.TextView
import dev.animetts.engine.BackendId
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.NavigationVariations
import dev.animetts.tts.Runtime
import dev.animetts.ui.MainActivity
import dev.animetts.voices.NavigationVoices.Health
import dev.animetts.voices.Tier
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

/**
 * Drives the real screens of an isolated test installation. The host serves fixtures over
 * loopback and changes faults between steps. Only this app's own window is drawn or clicked.
 */
internal class VoiceLibraryProbe(private val test: Instrumentation, private val rt: Runtime, private val output: File,
                                 private val result: Bundle) {
    private lateinit var activity: MainActivity

    private fun <T> main(action: () -> T): T {
        var value: Result<T>? = null
        test.runOnMainSync { value = runCatching(action) }
        return requireNotNull(value).getOrThrow()
    }

    private fun texts(view: View = activity.window.decorView): List<TextView> = when {
        !view.isShown -> emptyList()
        view is TextView -> listOf(view)
        view is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun wait(what: String, seconds: Int = 20, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1000
        while (!main(ready)) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out: $what. Screen shows: " + main { texts().joinToString(" | ") { it.text } }.take(900) }
            SystemClock.sleep(50)
        }
    }
    private fun see(text: String, seconds: Int = 20) = wait(text, seconds) { texts().any { text in it.text } }
    private fun click(text: String) {
        wait("button $text") { texts().any { it.text.startsWith(text) && it.isEnabled && it.hasOnClickListeners() } }
        main { texts().first { it.text.startsWith(text) && it.isEnabled && it.hasOnClickListeners() }.performClick() }
    }

    /** Dialogs live in their own window. */
    private fun dialog(button: String): TextView? = WindowInspector.getGlobalWindowViews()
        .filter { it !== activity.window.decorView && it.context.packageName == test.targetContext.packageName }
        .flatMap(::texts).firstOrNull { it.text.toString() == button && it.hasOnClickListeners() }

    private fun shot(name: String) {
        SystemClock.sleep(150)
        output.mkdirs()
        fun draw(suffix: String) {
            val bitmap = main {
                val view = activity.window.decorView
                Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            }
            File(output, "$name$suffix.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
            bitmap.recycle()
        }
        draw("")
        fun scroll(view: View): ScrollView? = view as? ScrollView ?: (view as? ViewGroup)?.let { group ->
            (0 until group.childCount).firstNotNullOfOrNull { scroll(group.getChildAt(it)) }
        }
        val moved = main { scroll(activity.window.decorView)?.run { val y = scrollY; scrollTo(0, 100_000); scrollY > y } } == true
        if (moved) { SystemClock.sleep(100); draw("-end"); main { scroll(activity.window.decorView)?.scrollTo(0, 0) } }
    }

    private fun launch() {
        activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
    }

    private fun modelFree() {
        check(BackendId.entries.all { rt.model(it).installedBytes == 0L }) { "Navigation must not install a model" }
        check(rt.prefs.navigationOnly && rt.profiles.list().isEmpty())
    }

    /** What the Maps provider uses. Every instruction must resolve and decode, and unknown text must miss. */
    private fun playable(tier: Tier, version: Int) {
        val entry = rt.voices.listing().entries.single { it.present }
        val installed = requireNotNull(entry.installed)
        check(entry.active && entry.health == Health.READY && installed.tier == tier && installed.release?.version == version) {
            "Installed ${installed.tier} v${installed.release?.version} active=${entry.active} ${entry.health}"
        }
        val scope = requireNotNull(rt.libraryScope(100))
        check(rt.predictiveScope(100).startsWith("indexed:"))
        val sources = File(output.parentFile, "benchmark-input/cues-$version.txt").readLines().filter { it.isNotBlank() }
        val start = SystemClock.elapsedRealtime()
        for (text in sources) check(requireNotNull(rt.preloadLibrary(text, 100, scope)) { "Miss" }.pcm.isNotEmpty())
        check(rt.preloadLibrary(sources.first() + "?", 100, scope) == null)
        result.putInt("instructions", sources.size)
        result.putInt("recordings", installed.recordings)
        result.putLong("bytes", rt.bankBytes(entry.id))
        result.putLong("all_lookups_ms", SystemClock.elapsedRealtime() - start)
        modelFree()
    }

    private fun openVoice() {
        launch()
        click("Voices")
        wait("voice list") { texts().any { (it.text.startsWith("View voice") || it.text.startsWith("Manage")) && it.isEnabled } }
        click(if (main { texts().any { it.text.startsWith("Manage") } }) "Manage" else "View voice")
        see("Library size")
    }

    private fun choose(tier: Tier) {
        wait("size ${tier.label}") { texts().any { it.text.startsWith(tier.label + " ·") && it.isEnabled } }
        main { texts().first { it.text.startsWith(tier.label + " ·") }.performClick() }
    }

    private fun tone(file: File, seconds: Int) {
        val rate = 44100
        val size = rate * seconds * 2
        val out = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
        repeat(size / 2) { out.putShort((8000 * sin(it * 0.03)).toInt().toShort()) }
        file.writeBytes(out.array())
    }

    fun run(step: String, source: String?) {
        try { check(step, source) } catch (e: Throwable) {
            result.putString("at", e.stackTrace.filter { "animetts" in it.className }.take(6).joinToString(" < ") { "${it.fileName}:${it.lineNumber}" })
            throw e
        }
    }

    private fun check(step: String, source: String?) {
        when (step) {
            "welcome" -> {
                check(rt.freshInstall)
                launch()
                see("Welcome to")
                shot("01-welcome")
                click("Set up Navigation")
                see("No voices yet")
                see("Add from a file")
                shot("02-no-source")
                modelFree()
                check(!rt.freshInstall && rt.libraryScope(100) == null)
                click("Home")
                see("Choose a voice")
                shot("03-dashboard-empty")
            }
            "install" -> {
                rt.voices.setSource(requireNotNull(source))
                launch()
                click("Voices")
                see("View voice")
                shot("04-voices-available")
                click("View voice")
                see("to download")
                shot("05-voice-details")
                click("Play a sample")
                wait("sample playback") { activity.playing }
                click("Stop")
                choose(Tier.ESSENTIAL)
                click("Download and install")
                see("Essential library installed", 60)
                see("installed and up to date")
                playable(Tier.ESSENTIAL, 1)
                shot("06-installed")
                click("Home")
                see("Ready for navigation")
                click("Play a sample")
                wait("installed playback") { activity.playing }
                shot("07-dashboard-ready")
            }
            // The host slows the server, so the screen can be drawn mid-transfer.
            "cancel" -> {
                openVoice()
                choose(Tier.COMPLETE)
                click("Change to Complete")
                see("Downloading")
                shot("08-downloading")
                click("Cancel")
                see("Cancelled.")
                playable(Tier.ESSENTIAL, 1)
                result.putLong("kept", rt.voices.stagedBytes())
                check(rt.voices.stagedBytes() > 0)
            }
            "resume" -> {
                openVoice()
                val before = rt.voices.stagedBytes()
                check(before > 0) { "Progress was lost across the restart" }
                choose(Tier.COMPLETE)
                click("Continue download")
                see("Complete library installed", 60)
                playable(Tier.COMPLETE, 1)
                check(rt.voices.stagedBytes() == 0L)
            }
            "bad-update" -> {
                val scope = rt.libraryScope(100)
                openVoice()
                see("Update available")
                shot("09-update")
                click("Update ·")
                see("damaged", 60)
                shot("10-damaged")
                check(rt.libraryScope(100) == scope)
                playable(Tier.COMPLETE, 1)
            }
            "update" -> {
                openVoice()
                click("Update ·")
                see("Complete library installed", 60)
                playable(Tier.COMPLETE, 2)
            }
            // The host has stopped the server.
            "offline" -> {
                openVoice()
                playable(Tier.COMPLETE, 2)
                choose(Tier.STANDARD)
                click("Change to Standard · no download")
                see("Standard library installed", 60)
                playable(Tier.STANDARD, 2)
                click("Voices")
                see("Can’t reach the voice server")
                shot("11-offline-list")
                click("Home")
                see("Ready for navigation")
                shot("12-dashboard-offline")
            }
            "limits" -> {
                rt.setPackLimit(4)
                val id = rt.voices.listing().entries.single().id
                val file = rt.bankBytes(id)
                openVoice()
                rt.prefs.data.edit().putInt("packLimitMiB", 1).commit()
                launch()
                click("Voices"); click("Manage"); see("Over your voice storage limit")
                shot("13-over-limit")
                check(rt.bankBytes(id) == file)
                rt.setPackLimit(512)
                click("Settings"); see("Storage"); shot("14-settings")
                click("Open advanced settings"); see("Download source"); shot("15-advanced")
            }
            "repair" -> {
                val id = rt.voices.listing().entries.single().id
                check(File(test.targetContext.noBackupFilesDir, "navigation-banks/$id.anv").delete())
                launch()
                see("files for this voice are missing")
                shot("16-missing")
                check(rt.libraryScope(100) == null)
                click("Repair this voice")
                click("Repair ·")
                see("library installed", 60)
                playable(Tier.STANDARD, 2)
            }
            "remove" -> {
                val id = rt.voices.listing().entries.single().id
                launch()
                click("Manage this voice")
                click("Remove voice")
                wait("confirmation") { dialog("Remove") != null }
                main { dialog("Remove")!!.performClick() }
                see("Available to download")
                check(rt.voices.listing().entries.single().id == id)
                check(rt.bankBytes(null) == 0L && rt.libraryScope(100) == null && rt.prefs.navigationVoice == null)
                check(File(test.targetContext.noBackupFilesDir, "navigation-voices").walk().none { it.isFile && id in it.name })
                click("Home")
                see("Choose a voice")
                click("Voices")
                see("View voice")
            }
            "studio" -> {
                launch()
                click("Settings")
                click("Switch to Studio")
                see("Models and downloads")
                check(!rt.prefs.navigationOnly && main { texts().any { it.text == "Packs" } })
                shot("17-studio")
                click("Home"); see("Setup required")
                click("Switch to Navigation")
                see("Choose a voice")
            }
            // A voice added from a file next to an older pack that belongs to a Studio profile.
            "compat" -> {
                val input = File(output.parentFile, "benchmark-input")
                val file = File(input, "voice.anv")
                val options = file.inputStream().buffered().use { NavigationLibrary.choices(null, it) }
                val added = rt.voices.importFile({ file.inputStream() }, "From a file", options.first { it.edition == NavigationLibrary.Edition.DOUBLE })
                check(added.recordings == 76 && added.release == null)

                val wave = File(input, "reference.wav")
                tone(wave, 6)
                val profile = rt.profiles.save("Studio voice", "これは参照音声のテストです。", Uri.fromFile(wave), null)
                rt.profiles.select(profile.id)
                val identity = ByteArrayOutputStream().also(rt::exportLibraryIdentity).toString("UTF-8")
                val text = "右折してください。"
                val pcm = File(input, "tone.pcm").apply { writeBytes(ByteArray(44100) { (it / 2 % 50).toByte() }) }
                val pack = File(input, "legacy.anv")
                NavigationLibrary.write(pack, NavigationPackArchive.identity(JSONObject(identity)),
                    listOf(NavigationLibrary.Recording(text, NavigationVariations.forText(text).first(), 1, pcm)))
                rt.importPreparedNavigation(pack.inputStream(), 100, libraryProfile = profile.id)

                fun plays(phrase: String) = rt.preloadLibrary(phrase, 100, requireNotNull(rt.libraryScope(100)))?.pcm?.isNotEmpty() == true
                val cue = File(input, "cues-2.txt").readLines().first { it.isNotBlank() && it != text }
                check(rt.voices.activeId() == added.id && plays(cue))
                launch()
                click("Voices")
                see("Studio voice")
                see("From a file")
                shot("18-two-voices")
                fun use(name: String) {
                    // Only the inactive card offers this.
                    click("Use this voice")
                    wait("$name active") { rt.voices.listing().entries.single { it.active }.name == name }
                    wait("cards settle") { !activity.busy && texts().count { it.text == "Use this voice" && it.isEnabled } == 1 }
                }
                use("Studio voice")
                check(plays(text) && !plays(cue))
                use("From a file")
                check(plays(cue))
                // Studio always follows its own profile. Removing the library voice falls back to it.
                rt.setNavigationOnly(false)
                check(rt.libraryScope(100) == null) // Studio only uses packs with Kaoruko dialogue selected.
                check(rt.prefs.data.edit().putString("dialogueProfile", "kaoruko").commit())
                check(plays(text) && !plays(cue))
                rt.setNavigationOnly(true)
                rt.voices.remove(added.id)
                check(rt.voices.activeId() == profile.id && plays(text))
                check(rt.voices.status().ready)
                rt.removeBank(profile.id)
                rt.profiles.delete(profile.id)
                check(rt.bankBytes(null) == 0L && rt.libraryScope(100) == null)
            }
            else -> error("Unknown step")
        }
        main { activity.finish() }
        result.putString("step", step)
    }
}
