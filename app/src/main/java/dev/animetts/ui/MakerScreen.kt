package dev.animetts.ui

import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import dev.animetts.tts.MakerCue
import dev.animetts.tts.NavigationMaker
import dev.animetts.tts.NavigationPreparationItem
import dev.animetts.tts.Runtime
import java.util.Locale
import java.util.concurrent.Executors

/** Studio: make a navigation library on this phone. Choose a voice, record, listen, install. */
internal class MakerScreen(private val ui: MainActivity, private val rt: Runtime) {
    companion object { const val NAME = "Make a voice" }

    private val loader = Executors.newSingleThreadExecutor()
    private var cues: List<MakerCue>? = null
    private var loadedFor: String? = null
    private var heard: String? = null // Digest of the take that was played to the end
    private var skipped = setOf<String>()
    private var progressText: android.widget.TextView? = null
    private var progressBar: ProgressBar? = null
    private var shownChecked = 0
    private var steps = 0
    private var installing = false

    fun close() = loader.shutdownNow()
    fun pause() = ui.handler.removeCallbacks(update)

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(ui, bytes.coerceAtLeast(0))
    private fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"
    private fun duration(ms: Long): String {
        val minutes = (ms + 59_999) / 60_000
        return if (minutes < 90) "$minutes min" else "${(minutes + 30) / 60} hours"
    }

    private val complete get() = rt.prefs.data.getBoolean("makerComplete", false)
    private fun texts(all: Boolean = complete) = rt.makerInstructions.let { sets ->
        if (all) sets.values.flatten() else sets.values.first()
    }

    fun load() {
        if (loader.isShutdown) return
        if (rt.makerNeeds() != null) { cues = null; return }
        val wanted = "${rt.profiles.active()?.id}:$complete"
        val list = texts()
        loader.execute {
            val next = runCatching { rt.makerCues(list) }
            ui.runOnUiThread {
                if (ui.isDestroyed) return@runOnUiThread
                next.onSuccess { cues = it; loadedFor = wanted }
                    .onFailure { android.util.Log.w("AniTTS", "Could not read recordings", it) }
                // A redraw would cut off the take that is playing.
                if (ui.screen == NAME && !ui.playing) ui.render()
            }
        }
    }

    fun render() {
        progressText = null
        progressBar = null
        steps = 0
        ui.label(ui.page, "Create recordings locally with Fish S1 Mini. Noncommercial use only unless separately authorized.", 16)
        ui.label(ui.page, ui.getString(dev.animetts.R.string.speech_notice), color = ui.warning)
        val needs = rt.makerNeeds()
        voice(needs)
        if (needs != null) return
        val now = cues?.takeIf { loadedFor == "${rt.profiles.active()?.id}:$complete" }
        record(now)
        if (now != null) {
            listen(now)
            install(now)
        }
    }

    private fun step(title: String) = ui.block().also {
        ui.label(it, "${++steps}. $title", 20, ui.ink, true).isAccessibilityHeading = true
    }

    private fun voice(needs: Runtime.MakerNeeds?) {
        val box = step("Voice")
        rt.profiles.active()?.let { ui.label(box, it.name, 17, ui.ink) }
        if (needs == null) { ui.button(box, "Choose another voice", !NavigationPreparationService.state.running) { ui.navigate("Voices") }; return }
        ui.label(box, needs.text, color = ui.warning)
        when (needs) {
            Runtime.MakerNeeds.VOICE -> ui.button(box, "Open voices") { ui.navigate("Voices") }
            Runtime.MakerNeeds.MODEL -> ui.button(box, "Open models") { ui.navigate("Models") }
            Runtime.MakerNeeds.STUDIO -> ui.button(box, "Switch to Studio") { ui.changeMode(false) }
            else -> ui.button(box, "Open settings") { ui.navigate("Settings") }
        }
    }

    private fun record(now: List<MakerCue>?) {
        val box = step("Record")
        val state = NavigationPreparationService.state
        val pending = NavigationPreparationService.hasPlan(ui)
        for (all in listOf(false, true)) {
            val list = texts(all)
            box.addView(RadioButton(ui).apply {
                text = (if (all) "Everything" else "Common directions") + " · ${list.size} instructions\nAbout " +
                    size(NavigationMaker.estimatedBytes(list)) + " in total"
                isChecked = all == complete
                isEnabled = !state.running && !pending && !ui.busy
                setTextColor(ui.ink)
                setPadding(ui.dp(8), ui.dp(10), 0, ui.dp(10))
                setOnClickListener {
                    rt.prefs.data.edit().putBoolean("makerComplete", all).apply()
                    ui.stopSample(); ui.render(); load()
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        if (now == null) { ui.label(box, "Reading your recordings…"); return }
        val missing = now.filter { it.missing }.map { it.text }
        ui.label(box, "${now.count { it.installed }} installed · ${now.count { it.digest != null }} recorded · ${missing.size} to go")
        if (state.running || pending) { job(box, state); return }
        if (state.message.isNotEmpty()) ui.label(box, state.message, color = ui.accent)
        if (missing.isEmpty()) { ui.label(box, "✓  Every instruction is recorded.", color = ui.accent); return }
        val bytes = NavigationMaker.estimatedBytes(missing)
        val time = NavigationMaker.estimatedMs(missing, rt.makerRate)
        ui.label(box, "Needs about ${size(bytes)}" + (time?.let { " and ${duration(it)}, going by earlier recordings on this phone." }
            ?: ". Expect one to a few minutes for each recording. An estimate appears after the first one."))
        val room = rt.navigationSpace()
        if (bytes > room) ui.label(box, "Only ${size(room)} is available. Free some space first.", color = ui.warning)
        ui.label(box, "Keep the phone on its charger. You can leave the app, pause, or restart the phone. Finished recordings are kept.")
        ui.button(box, "Make ${count(missing.size, "recording")}", !ui.busy && bytes <= room) {
            NavigationPreparationService.start(ui, missing.map { NavigationPreparationItem(it) }, 100, Locale.JAPAN, fresh = true)
            ui.render()
        }
    }

    private fun job(box: LinearLayout, state: NavigationPreparationService.Companion.State) {
        progressText = ui.label(box, message(state), color = ui.accent).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if (state.running) {
            progressBar = ProgressBar(ui, null, android.R.attr.progressBarStyleHorizontal).apply {
                contentDescription = "Recording progress"
                box.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
            shownChecked = state.progress.checked
            ui.button(box, "Pause") { NavigationPreparationService.pause(ui) }
            tick(state)
            ui.handler.removeCallbacks(update)
            ui.handler.postDelayed(update, 750)
        } else {
            ui.button(box, "Resume", !ui.busy) { NavigationPreparationService.resume(ui); ui.render() }
            ui.button(box, "Cancel the rest") { NavigationPreparationService.discard(ui); ui.render(); load() }
        }
    }

    private fun message(state: NavigationPreparationService.Companion.State): String {
        val progress = state.progress
        if (progress.total == 0) return state.message.ifEmpty { "Recording is paused. Finished recordings are kept." }
        if (state.running && progress.generated == 0) {
            return "Loading the voice model. The first recording takes a few minutes.\n${progress.checked} of ${progress.total} done"
        }
        val left = progress.remainingMs?.takeIf { state.running && progress.checked < progress.total }
        return (if (state.running) "Recording" else state.message) + "\n${progress.checked} of ${progress.total} done" + (left?.let { " · about ${duration(it)} left" } ?: "")
    }

    private fun tick(state: NavigationPreparationService.Companion.State) {
        val text = message(state)
        if (progressText?.text?.toString() != text) progressText?.text = text
        progressBar?.apply { isIndeterminate = state.progress.total == 0; max = state.progress.total; progress = state.progress.checked }
    }

    private val update = object : Runnable {
        override fun run() {
            if (ui.isDestroyed || ui.screen != NAME) return
            val state = NavigationPreparationService.state
            if (!state.running) { load(); if (!ui.playing) ui.render(); return }
            tick(state)
            if (state.progress.checked != shownChecked) { shownChecked = state.progress.checked; load() }
            ui.handler.postDelayed(this, 750)
        }
    }

    private fun listen(now: List<MakerCue>) {
        val waiting = now.filter { it.waiting }
        val approved = now.count { it.ready }
        if (waiting.isEmpty() && approved == 0) return
        val box = step("Listen")
        ui.label(box, "${waiting.size} to check · $approved approved")
        val cue = waiting.firstOrNull { it.digest !in skipped } ?: waiting.firstOrNull()
        if (cue == null) { ui.label(box, "✓  You approved every recording made so far.", color = ui.accent); return }
        ui.label(box, cue.text, 22, ui.ink, true).textLocale = Locale.JAPAN
        if (cue.oddLength) ui.label(box, "This one has an unusual length. Listen for missing or extra words.", color = ui.warning)
        val complete = heard == cue.digest
        ui.label(box, "Check the direction, the distance and the pronunciation." +
            if (complete) "" else " You can approve it after listening to the end.")
        ui.button(box, if (ui.playing) "Stop" else if (complete) "Play again" else "Play", !ui.busy) {
            if (ui.playing) { ui.stopSample(); ui.render() } else play(cue)
        }
        ui.button(box, "Sounds right", complete && !ui.busy) {
            rt.makerApprove(cue)
            ui.stopSample()
            replace(cue, cue.copy(approved = true))
            cues.orEmpty().firstOrNull { it.waiting && it.digest !in skipped }?.let(::play) ?: ui.render()
        }
        ui.button(box, "Discard and record again", !ui.busy) {
            ui.stopSample()
            rt.makerReject(cue)
            replace(cue, MakerCue(cue.text, cue.file, false))
            ui.render()
        }
        if (waiting.size > 1) ui.button(box, "Decide later", !ui.busy) {
            ui.stopSample()
            skipped = if (waiting.all { it === cue || it.digest in skipped }) emptySet() else skipped + requireNotNull(cue.digest)
            ui.render()
        }
    }

    private fun play(cue: MakerCue) {
        ui.playSample(rt.makerListen(cue), temporary = true, onStop = { if (ui.screen == NAME) ui.render() }) {
            heard = cue.digest
            if (ui.screen == NAME) ui.render()
        }
        ui.render()
    }

    private fun replace(old: MakerCue, new: MakerCue) { cues = cues?.map { if (it.text == old.text) new else it } }

    private fun install(now: List<MakerCue>) {
        val ready = now.filter { it.ready }
        val installed = now.count { it.installed }
        if (ready.isEmpty() && installed == 0) return
        val box = step("Install")
        if (ready.isNotEmpty()) {
            ui.label(box, "${count(ready.size, "approved recording")} · ${size(ready.sumOf { it.bytes })}. You can add more later.")
            ui.button(box, "Install ${count(ready.size, "recording")}", !ui.busy && !NavigationPreparationService.state.running) {
                ui.stopSample()
                val list = texts()
                installing = true
                ui.background("Installing recordings…", { try { rt.makerInstall(list) } finally { installing = false } }, { load() })
            }
            if (installing) ui.label(box, "Installing… The first time can take a minute, because your library is prepared for new recordings.")
            if (NavigationPreparationService.state.running) ui.label(box, "Pause recording to install the approved ones now.")
        }
        if (installed > 0) {
            ui.label(box, "✓  $installed of these instructions are in your navigation library.", color = ui.accent)
            ui.button(box, "Use this voice in Navigation", !ui.busy && !NavigationPreparationService.state.running) {
                val id = requireNotNull(rt.profiles.active()).id
                rt.voices.select(id)
                ui.changeMode(true)
            }
        }
    }
}
