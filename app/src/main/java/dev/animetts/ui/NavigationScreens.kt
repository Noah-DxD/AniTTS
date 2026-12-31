package dev.animetts.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.text.InputType
import android.text.SpannableString
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.app.AlertDialog
import android.widget.*
import dev.animetts.R
import dev.animetts.tts.AndroidOpus
import dev.animetts.tts.NavigationAccess
import dev.animetts.tts.NavigationVariations.Variety
import dev.animetts.tts.Runtime
import dev.animetts.voices.NavigationVoices
import dev.animetts.voices.NavigationVoices.Entry
import dev.animetts.voices.NavigationVoices.Health
import dev.animetts.voices.Tier
import dev.animetts.voices.VoiceInstaller
import dev.animetts.voices.VoiceRelease
import dev.animetts.voices.describe
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Navigation mode for people who only want a voice in Maps. Model and generator settings stay in Studio. */
internal class NavigationScreens(private val ui: MainActivity, private val rt: Runtime) {
    companion object {
        val names = setOf("Welcome", "Home", "Library", "Voice", "Settings", "Advanced")
        val tabs = listOf("Home" to "Home", "Library" to "Voices", "Settings" to "Settings")
        fun tab(screen: String) = when (screen) {
            "Voice" -> "Library"
            "Advanced", "Packs", "Voices" -> "Settings"
            else -> screen
        }
    }

    var target: String? = null
    var tier: Tier? = null
    private val loader = Executors.newSingleThreadExecutor()
    private var listing: NavigationVoices.Listing? = null
    private var status: NavigationVoices.Status? = null
    private var plans = emptyMap<Tier, VoiceInstaller.Plan>()
    private var staged = 0L
    private var notice: String? = null // Belongs to the loader thread
    private var refreshed = false
    private var refreshing = false
    private var turn = 0
    private var varied = 0
    private var sample: Sample? = null
    private var progress: ProgressBar? = null
    private var progressText: TextView? = null

    fun close() = loader.shutdownNow()

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(ui, bytes.coerceAtLeast(0))

    /** The app's text is English on every phone, so the system's localized phrases don't fit in it. */
    private fun ago(time: Long): String {
        val minutes = (System.currentTimeMillis() - time) / 60_000
        fun count(value: Long, unit: String) = "$value $unit${if (value == 1L) "" else "s"} ago"
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> count(minutes, "minute")
            minutes < 48 * 60 -> count(minutes / 60, "hour")
            else -> count(minutes / (24 * 60), "day")
        }
    }

    /** Reads packs off the main thread, then redraws the current screen once. */
    fun load(refresh: Boolean = false) {
        if (loader.isShutdown) return
        val voices = rt.voices
        val online = (refresh || !refreshed) && voices.source != null && ui.screen in setOf("Library", "Voice")
        if (online) { refreshed = true; refreshing = true }
        val id = target
        loader.execute {
            fun publish(next: NavigationVoices.Listing) {
                val current = voices.status()
                val release = next.entries.firstOrNull { it.id == id }?.release
                val costs = release?.takeIf(voices::supported)?.let { r -> r.sizes.associate { it.tier to voices.plan(r, it) } }.orEmpty()
                val unfinished = voices.stagedBytes()
                ui.runOnUiThread {
                    listing = next; status = current; plans = costs; staged = unfinished
                    if (!ui.isDestroyed && ui.screen in names) ui.render()
                }
            }
            try {
                publish(voices.listing(notice))
                if (online) {
                    val next = voices.refresh()
                    notice = next.notice
                    ui.runOnUiThread { refreshing = false }
                    publish(next)
                }
            } catch (e: Exception) {
                android.util.Log.w("AniTTS", "Could not read voice libraries", e)
                ui.runOnUiThread {
                    refreshing = false
                    if (!ui.isDestroyed && ui.screen in names) ui.alert(describe(e))
                }
            }
        }
    }

    /** Show the result of a change right away, so an outdated card can't be tapped. */
    private fun change(label: String, action: () -> Unit, done: () -> Unit = {}) {
        val notice = listing?.notice
        lateinit var next: Pair<NavigationVoices.Listing, NavigationVoices.Status>
        ui.background(label, {
            action()
            next = rt.voices.listing(notice) to rt.voices.status()
        }, {
            listing = next.first
            status = next.second
            done()
            load()
        })
    }

    fun render(screen: String) {
        progress = null
        progressText = null
        when (screen) {
            "Welcome" -> welcome()
            "Home" -> home()
            "Library" -> library()
            "Voice" -> voice()
            "Settings" -> settings()
            "Advanced" -> advanced()
        }
    }

    // Building blocks on top of the shared cards and buttons

    private fun heading(parent: LinearLayout, text: String, size: Int = 20) =
        ui.label(parent, text, size, ui.ink, true).apply { isAccessibilityHeading = true }

    private fun primary(parent: LinearLayout, text: String, enabled: Boolean = true, run: () -> Unit) =
        ui.button(parent, text, enabled, run).apply {
            if (enabled) {
                backgroundTintList = ColorStateList.valueOf(ui.accent)
                setTextColor(ui.bg)
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }

    private fun wide(parent: LinearLayout, text: String, enabled: Boolean = true, run: () -> Unit) =
        ui.button(parent, text, enabled, run).apply { layoutParams = LinearLayout.LayoutParams(-1, -2) }

    private fun chips(parent: LinearLayout, items: List<Pair<String, Boolean>>) {
        if (items.isEmpty()) return
        val line = ui.row()
        parent.addView(line)
        for ((text, strong) in items) line.addView(TextView(ui).apply {
            this.text = text
            textSize = 12f
            setTextColor(if (strong) ui.bg else ui.accent)
            background = ui.shape(if (strong) ui.accent else ui.bg)
            setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4))
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = ui.dp(8); topMargin = ui.dp(2); bottomMargin = ui.dp(6) })
    }

    private fun language(tag: String): String = java.util.Locale.forLanguageTag(tag).let { it.getDisplayLanguage(java.util.Locale.ENGLISH).ifEmpty { tag } }

    // First launch

    private fun welcome() {
        ui.label(ui.page, "How would you like to use this app? You can switch later in Settings.", 16)
        val navigation = ui.block()
        heading(navigation, "Navigation", 22)
        ui.label(navigation, "Play an offline .anv library without a model. Stock Google Maps cannot use these voices. The optional Maps client requires private GitHub access.")
        ui.label(navigation, ui.getString(R.string.navigation_notice), color = ui.warning)
        wide(navigation, "Setup and safety") { ui.setupGuide() }
        wide(navigation, "AniTTS Studio for Windows") {
            ui.guarded {
                ui.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0")))
            }
        }
        primary(navigation, "Set up Navigation", !ui.busy) { choose(true) }
        val studio = ui.block()
        heading(studio, "AI Studio", 22)
        ui.label(studio, "Generate speech on this phone, create your own voices and use them as an Android text-to-speech engine. " +
            "This needs a separate ${size(rt.models.totalBytes)} model, which only downloads when you ask for it.")
        wide(studio, "Open Studio", !ui.busy) { choose(false) }
    }

    private fun choose(navigation: Boolean) {
        ui.background("Setting up…", {
            rt.setNavigationOnly(navigation)
            check(rt.prefs.data.edit().putBoolean("welcomed", true).commit())
        }, { ui.screen = if (navigation) "Library" else "Home"; load() })
    }

    // Dashboard

    private fun home() {
        val now = status
        if (now == null) { ui.label(ui.page, "Checking your voice…"); return }
        val entry = now.entry
        val hero = ui.block()
        if (entry == null) {
            heading(hero, "Choose a voice", 24)
            ui.label(hero, "Add a voice library and choose how much space to use.")
            primary(hero, "Browse voices") { ui.navigate("Library") }
        } else {
            ui.label(hero, "Navigation voice", color = ui.accent)
            ui.picture(hero, entry.profile?.image)
            heading(hero, entry.name, 26)
            ui.label(hero, listOfNotNull(language(entry.language), entry.installed?.tier?.label?.plus(" library")).joinToString(" · "))
            ui.label(hero, (if (now.ready) "✓  " else "!  ") + now.message, 16, if (now.ready) ui.accent else ui.warning, true)
                .accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            if (now.ready) preview(hero, entry)
            else primary(hero, if (entry.release != null) "Repair this voice" else "Choose another voice") {
                if (entry.release != null) open(entry) else ui.navigate("Library")
            }
        }
        if (entry != null) {
            val library = ui.block()
            heading(library, "Voice library")
            now.details?.let {
                ui.label(library, "${it.instructions} instructions · ${it.recordings} recordings")
            }
            if (entry.present) {
                ui.label(library, "${size(entry.bytes)} installed")
                if (entry.update) primary(library, "Update available") { open(entry) }
                if ((now.details?.varied ?: 0) > 0) wide(library, "Variety · ${name(rt.prefs.variety)}") { ui.navigate("Settings") }
                wide(library, "Manage this voice") { open(entry) }
            }
            wide(library, "Change voice") { ui.navigate("Library") }
        }
        storage(now)
        val maps = ui.block()
        heading(maps, "Maps integration")
        ui.label(maps, "Stock Google Maps cannot play .anv voices. The optional Maps client requires private GitHub access.")
        val approved = NavigationAccess.allowed(ui)
        // Home is rendered on resume, including after installation in the browser.
        val installed = rt.voices.mapsInstalled()
        val signer = if (installed) NavigationAccess.signer(ui) else null
        ui.label(maps, when {
            approved -> "Client access enabled"
            signer != null -> "Client detected · Access off"
            installed -> "Client detected · Cannot verify its signing certificate"
            else -> "No compatible client detected"
        }, color = if (approved) ui.accent else ui.quiet)
        if (!installed) {
            wide(maps, "Download Maps client (private)", !ui.busy) { downloadMapsClient() }
        }
        if (!approved && signer != null) {
            wide(maps, "Allow Maps access", !ui.busy) {
                ui.confirm("Allow app.morphe.android.apps.maps to request matching voice recordings while Navigation is active? Only allow a trusted client. Its signing certificate starts with " +
                    signer.take(16) + ".", "Allow access") {
                    change("Enabling access…", { NavigationAccess.set(ui, signer) })
                }
            }
        }
        if (NavigationAccess.hasGrant(ui)) {
            wide(maps, "Revoke Maps access", !ui.busy) {
                change("Revoking access…", { NavigationAccess.set(ui, null) })
            }
        }
        if (entry != null && approved) ui.label(maps, now.lastPlayed?.let {
            "Last played in Maps " + ago(it)
        } ?: "No playback reported since startup. Missing instructions use the client’s fallback.")
        ui.label(maps, ui.getString(R.string.navigation_notice), color = ui.warning)
        wide(maps, "Setup and safety") { ui.setupGuide() }
    }

    private fun downloadMapsClient() {
        fun review(address: String, field: EditText? = null, dialog: AlertDialog? = null) {
            val url = runCatching { java.net.URI(address.trim()) }.getOrNull()
            if (url == null || !url.scheme.equals("https", true) || url.host.isNullOrBlank() ||
                url.rawUserInfo != null || url.port == 0 || url.port > 65535) {
                val error = "Enter a valid HTTPS link without embedded credentials."
                if (field == null) ui.alert(error) else field.error = error
                return
            }
            val target = Uri.parse(url.toASCIIString())
            val message = if (field == null) {
                "CustomTTS-Gmaps is private. Sign in to GitHub in your browser with an account that has access. " +
                    "Without access you may see a 404 page. You can still use voice previews and Studio. " +
                    "Open the APK link on ${url.rawAuthority}? This does not grant access to recordings."
            } else {
                "Open ${url.rawAuthority} in your browser? Check the publisher before installing. This does not grant access to recordings."
            }
            ui.confirm(message, "Open link") {
                val intent = Intent(Intent.ACTION_VIEW, target).addCategory(Intent.CATEGORY_BROWSABLE)
                ui.startActivity(intent)
                dialog?.dismiss()
            }
        }
        val configured = ui.getString(R.string.maps_client_download_url)
        if (configured.isNotBlank()) return review(configured)
        val link = EditText(ui).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            hint = "https://"
            contentDescription = "Maps client download link"
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val dialog = AlertDialog.Builder(ui)
            .setTitle("Download Maps client")
            .setMessage("Paste the HTTPS link from your trusted client provider. AniTTS does not host a Maps APK. After installation, return to Home to review access.")
            .setView(link)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Review link", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            review(link.text.toString(), link, dialog)
        }
    }

    private fun storage(now: NavigationVoices.Status) {
        val box = ui.block()
        heading(box, "Storage")
        ui.label(box, "${size(now.used)} of ${size(now.limit)} used for voices")
        box.addView(ProgressBar(ui, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = (now.used * 1000 / now.limit).coerceIn(if (now.used > 0) 5 else 0, 1000).toInt()
            contentDescription = "Voice storage used"
        }, LinearLayout.LayoutParams(-1, -2))
        ui.label(box, "${size(now.free)} free on this phone")
        if (staged > 0) ui.label(box, "${size(staged)} in unfinished downloads")
        if (ui.screen == "Settings") {
            wide(box, "Change storage limit", !ui.busy) { chooseLimit() }
        }
    }

    /** Limits are stored in MiB. Everything here is shown in the units Android uses for storage. */
    private fun chooseLimit() {
        val current = rt.prefs.packLimitMiB
        val limits = (listOf(100, 250, 500, 1000, 2000).map { (it * 1e6 / 1048576).roundToInt() } + current).distinct().sorted()
        var choice = current
        AlertDialog.Builder(ui).setTitle("Storage limit for voices")
            .setSingleChoiceItems(limits.map { size(it * 1048576L) }.toTypedArray(), limits.indexOf(current)) { _, i -> choice = limits[i] }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ -> change("Saving limit…", { rt.setPackLimit(choice) }) }
            .show()
    }

    // Voice list

    private fun open(entry: Entry) {
        target = entry.id
        tier = null
        plans = emptyMap()
        ui.navigate("Voice")
    }

    private fun library() {
        val now = listing
        if (now == null) { ui.label(ui.page, "Loading voices…"); return }
        now.notice?.let { ui.label(ui.block(), it, color = ui.warning) }
        val (mine, remote) = now.entries.partition { it.present }
        if (mine.isNotEmpty()) {
            heading(ui.page, "On this phone", 18)
            for (entry in mine) card(entry)
        }
        if (remote.isNotEmpty()) {
            heading(ui.page, "Available to download", 18)
            for (entry in remote) card(entry)
        }
        if (now.source == null) {
            val box = ui.block()
            heading(box, if (mine.isEmpty()) "No voices yet" else "More voices")
            ui.label(box, "Choose a trusted .anv file saved on this phone. If you made the library on a PC, copy it here first.")
            primary(box, "Add from a file", !ui.busy && !VoiceTransfer.state.running) { ui.chooseVoiceFile() }
        } else {
            if (refreshing) ui.label(ui.page, "Updating the voice list…")
            else {
                if (now.entries.isEmpty()) ui.label(ui.page, "No voices to show.")
                val age = now.saved?.let { ago(it) }
                if (age != null) ui.label(ui.page, "List updated $age", 13)
                wide(ui.page, "Refresh list") { load(refresh = true); ui.render() }
            }
        }
    }

    private fun labels(entry: Entry): List<Pair<String, Boolean>> = buildList {
        if (entry.active && entry.present) add("Active" to true)
        if (entry.present) add(when {
            entry.health != Health.READY -> "Needs repair"
            entry.installed?.tier != null -> "Installed · ${entry.installed.tier.label}"
            else -> "Installed"
        } to false)
        if (entry.update) add("Update available" to false)
        if (!entry.present && entry.release?.let(rt.voices::supported) == false) add("Needs app update" to false)
    }

    private fun card(entry: Entry) {
        val box = ui.block()
        heading(box, entry.name, 21)
        chips(box, labels(entry))
        val range = entry.release?.sizes?.takeIf { it.isNotEmpty() }?.let { sizes ->
            if (sizes.size == 1) size(sizes.first().bytes) else "${size(sizes.first().bytes)} – ${size(sizes.last().bytes)}"
        }
        ui.label(box, listOfNotNull(language(entry.language), if (entry.present) size(entry.bytes) else range).joinToString(" · "))
        val line = ui.row()
        box.addView(line)
        ui.button(line, if (entry.present) "Manage" else "View voice") { open(entry) }
            .contentDescription = "${if (entry.present) "Manage" else "View"} ${entry.name}"
        if (entry.present && !entry.active && entry.health == Health.READY) use(line, entry)
        box.setOnClickListener { open(entry) }
    }

    private fun use(parent: LinearLayout, entry: Entry) = ui.button(parent, "Use this voice", !ui.busy) {
        ui.stopSample()
        change("Changing voice…", { rt.voices.select(entry.id) })
    }

    // One voice

    private fun voice() {
        val entry = listing?.entries?.firstOrNull { it.id == target }
        if (entry == null) {
            ui.label(ui.page, if (listing == null) "Loading voice…" else "This voice is no longer available.")
            wide(ui.page, "All voices") { ui.navigate("Library") }
            return
        }
        val release = entry.release
        val transfer = VoiceTransfer.state.takeIf { it.voice == entry.id }
        val about = ui.block()
        ui.picture(about, entry.profile?.image)
        heading(about, entry.name, 26)
        chips(about, labels(entry))
        if (!release?.description.isNullOrEmpty()) ui.label(about, requireNotNull(release).description)
        ui.label(about, "Language · ${language(entry.language)}")
        entry.installed?.identity?.backend?.let(dev.animetts.tts.NavigationLibrary.ENGINES::get)?.let { ui.label(about, "Made with $it") }
        val instructions = entry.installed?.instructions ?: release?.sizes?.lastOrNull()?.instructions
        val recordings = entry.installed?.recordings
        ui.label(about, listOfNotNull(instructions?.let { "$it instructions" },
            recordings?.let { "$it recordings installed" }, entry.bytes.takeIf { it > 0 }?.let(::size)).joinToString(" · "))
        if (!release?.features.isNullOrEmpty()) ui.label(about, "Includes " + requireNotNull(release).features.joinToString(", "))
        if (entry.profile != null) ui.label(about, "This library was made for one of your Studio voice profiles.")
        if (entry.health == Health.MISSING) ui.label(about, dev.animetts.voices.Problem.MISSING.text, color = ui.warning)
        if (entry.health == Health.INCOMPATIBLE) ui.label(about, "This library no longer matches its Studio voice profile.", color = ui.warning)
        if ((entry.present && entry.health == Health.READY) || release?.sample != null) preview(about, entry)
        if (entry.present && !entry.active && entry.health == Health.READY && transfer?.running != true) {
            primary(about, "Use this voice", !ui.busy) {
                ui.stopSample()
                change("Changing voice…", { rt.voices.select(entry.id) })
            }
        }
        if (transfer != null) transfer(transfer)
        if (transfer?.running != true) {
            when {
                release == null -> ui.label(ui.block(), if (entry.profile == null) "This voice was added from a file. To change its size, add the file again from Voices."
                    else "To change the size of this library, import its original file again from Settings, Advanced.")
                !rt.voices.supported(release) -> ui.label(ui.block(), dev.animetts.voices.Problem.UNSUPPORTED.text, color = ui.warning)
                else -> sizes(entry, release)
            }
            if (entry.present) wide(ui.page, "Remove voice", !ui.busy) { remove(entry) }
        }
    }

    private fun transfer(state: VoiceTransfer.State) {
        val box = ui.block()
        progressText = ui.label(box, state.message, 16, if (state.failed) ui.warning else ui.ink, true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if (!state.running) return
        progress = ProgressBar(ui, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            contentDescription = "Download progress"
            box.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        ui.label(box, "You can leave this screen. The voice you use now keeps working until the new one is ready.")
        wide(box, "Cancel") { VoiceTransfer.cancel(); progressText?.text = VoiceTransfer.state.message }
        poll()
    }

    private val update = Runnable { poll() }
    private fun poll() {
        if (ui.isDestroyed || ui.screen != "Voice") return
        val state = VoiceTransfer.state
        if (!state.running) { load(); return }
        progressText?.text = state.message
        progress?.apply {
            isIndeterminate = state.total == 0L
            if (state.total > 0) progress = (1000 * state.done / state.total).toInt()
        }
        ui.handler.removeCallbacks(update)
        ui.handler.postDelayed(update, 300)
    }
    fun pause() = ui.handler.removeCallbacks(update)

    private fun sizes(entry: Entry, release: VoiceRelease) {
        val box = ui.block()
        heading(box, "Library size")
        ui.label(box, "Every size covers the same ${release.sizes.last().instructions} instructions. " +
            "More storage adds extra takes, so directions you hear often sound less repetitive.")
        if (plans.isEmpty()) { ui.label(box, "Checking storage…"); return }
        val current = entry.installed?.tier
        val room = rt.voices.room(entry.id)
        val free = rt.voices.freeSpace()
        fun obstacle(size: VoiceRelease.Size): String? = when {
            size.bytes > room -> "Over your voice storage limit"
            plans.getValue(size.tier).needed > free -> "Needs ${size(plans.getValue(size.tier).needed - free)} more free space"
            else -> null
        }
        val fitting = release.sizes.filter { obstacle(it) == null }
        val selected = fitting.firstOrNull { it.tier == tier } ?: fitting.firstOrNull { it.tier == current }
            ?: fitting.firstOrNull { it.tier == Tier.STANDARD } ?: fitting.lastOrNull()
        for (size in release.sizes) {
            val problem = obstacle(size)
            val plan = plans.getValue(size.tier)
            box.addView(RadioButton(ui).apply {
                text = "${size.tier.label} · ${size(size.bytes)}" + (if (size.tier == current && entry.health == Health.READY) " · Installed" else "") +
                    "\n${size.tier.summary}\n${size.recordings} recordings" +
                    (problem?.let { " · $it" } ?: if (plan.download > 0) " · ${size(plan.download)} to download" else "")
                isChecked = size == selected
                isEnabled = problem == null && !ui.busy
                setTextColor(if (problem == null) ui.ink else ui.quiet)
                setPadding(ui.dp(8), ui.dp(10), 0, ui.dp(10))
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { tier = size.tier; ui.render() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        if (selected == null) {
            ui.label(box, "None of the sizes fit right now. Free some space or raise the storage limit.", color = ui.warning)
            wide(box, "Change storage limit", !ui.busy) { ui.choosePackLimit() }
            return
        }
        val plan = plans.getValue(selected.tier)
        val cost = if (plan.download > 0) size(plan.download) else "no download"
        val healthy = entry.installed != null && entry.health == Health.READY
        val action = when {
            plan.staged > 0 -> "Continue download · $cost"
            !entry.present || entry.installed == null && entry.profile != null -> "Download and install · $cost"
            !healthy -> "Repair · $cost"
            entry.update && selected.tier == current -> "Update · $cost"
            entry.update -> "Update to ${selected.tier.label} · $cost"
            selected.tier == current -> null
            else -> "Change to ${selected.tier.label} · $cost"
        }
        if (action == null) ui.label(box, "✓  This size is installed and up to date.", color = ui.accent)
        else primary(box, action, !ui.busy) {
            fun start() {
                VoiceTransfer.start(ui, entry.id, selected.tier)
                ui.render()
            }
            if (entry.profile == null) start()
            else AlertDialog.Builder(ui).setTitle("Replace this library?")
                .setMessage("The download replaces the recordings you imported for this Studio voice.")
                .setPositiveButton("Replace") { _, _ -> ui.guarded(::start) }.setNegativeButton("Cancel", null).show()
        }
        if (plan.staged > 0) wide(box, "Discard ${size(plan.staged)} already downloaded", !ui.busy) {
            VoiceTransfer.clear()
            ui.background("Clearing download…", { rt.voices.discardDownload(entry.id) }, { load() })
        }
    }

    private fun remove(entry: Entry) {
        ui.confirm("Remove ${entry.name} and free ${size(entry.bytes)}?" +
            if (entry.active) " Maps will use its own voice until you choose another one." else "", "Remove") {
            ui.stopSample()
            VoiceTransfer.clear()
            change("Removing voice…", {
                if (entry.installed != null) rt.voices.remove(entry.id) else rt.removeBank(entry.id)
                AndroidOpus.clear()
            }, { ui.screen = "Library" })
        }
    }

    /** Kept outside the views, because fresh status can redraw the screen while a sample loads. */
    private class Sample(val id: String, val screen: String, val text: String? = null, val loading: Boolean = false)

    private fun preview(parent: LinearLayout, entry: Entry, label: String = "Play a sample",
                        installedSample: () -> Pair<String, File> = { rt.voicePreview(entry.id, turn++) }) {
        val installed = entry.present && entry.health == Health.READY
        val now = sample?.takeIf { it.id == entry.id && (it.loading || ui.playing) }
        wide(parent, if (now?.loading == false) "Stop" else label, now?.loading != true) {
            if (now != null && ui.playing) { ui.stopSample(); sample = null; ui.render(); return@wide }
            val request = Sample(entry.id, ui.screen, loading = true)
            sample = request
            ui.render()
            loader.execute {
                val result = runCatching {
                    if (installed) installedSample()
                    else null to rt.voices.sample(requireNotNull(entry.release)) { false }
                }
                ui.runOnUiThread {
                    if (ui.isDestroyed || sample !== request || ui.screen != request.screen) {
                        if (sample === request) sample = null
                        if (installed) result.getOrNull()?.second?.delete()
                        return@runOnUiThread
                    }
                    sample = null
                    result.onSuccess { (text, file) ->
                        ui.guarded {
                            val ended = { sample = null; ui.render() }
                            ui.playSample(file, installed, onStop = ended, onComplete = ended)
                            sample = Sample(entry.id, request.screen, text)
                        }
                    }.onFailure { ui.alert(describe(it)) }
                    ui.render()
                }
            }
        }
        now?.text?.let { ui.label(parent, it, 16, ui.ink).textLocale = java.util.Locale.JAPAN }
    }

    // Settings

    private fun settings() {
        wide(ui.page, "Setup and safety") { ui.setupGuide() }
        status?.let(::variety)
        status?.let(::storage)
        val more = ui.block()
        heading(more, "Advanced")
        ui.label(more, "Download source, voice files and packs for Studio voices.")
        wide(more, "Open advanced settings") { ui.navigate("Advanced") }
        val mode = ui.block()
        heading(mode, "AI Studio")
        ui.label(mode, "Generate speech, make your own navigation voice and use Android text-to-speech. Your navigation voices stay installed.")
        wide(mode, "Switch to Studio", !ui.busy) { ui.changeMode(false) }
    }

    private fun name(level: Variety) = when (level) {
        Variety.SIMPLE -> "Simple"
        Variety.VARIED -> "Varied"
        Variety.RICH -> "Rich"
    }

    private fun variety(now: NavigationVoices.Status) {
        val box = ui.block()
        heading(box, "Variety")
        ui.label(box, "Rotate alternate wordings when the pack includes them. Listen for incorrect distances, turns and lanes.")
        val group = RadioGroup(ui)
        for (level in Variety.entries) group.addView(RadioButton(ui).apply {
            id = View.generateViewId()
            val title = name(level)
            text = SpannableString(title + "\n" + when (level) {
                Variety.SIMPLE -> "Always the wording from Google Maps"
                Variety.VARIED -> "Up to three wordings take turns"
                Variety.RICH -> "Up to five wordings take turns"
            }).apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, title.length, 0)
                setSpan(ForegroundColorSpan(ui.quiet), title.length, length, 0)
                setSpan(RelativeSizeSpan(.88f), title.length, length, 0)
            }
            textSize = 17f
            setTextColor(ui.ink)
            buttonTintList = ColorStateList.valueOf(ui.accent)
            setPadding(ui.dp(8), ui.dp(8), 0, ui.dp(8))
            isEnabled = !ui.busy
            isChecked = rt.prefs.variety == level
            setOnClickListener {
                if (rt.prefs.variety != level) ui.guarded {
                    ui.stopSample()
                    varied = 0
                    change("Changing variety…", { rt.setVariety(level) })
                }
            }
        }, LinearLayout.LayoutParams(-1, -2))
        box.addView(group)
        val details = now.details
        ui.label(box, when {
            details == null -> "You can already choose. It takes effect once a voice is ready."
            details.varied == 0 -> "Your voice has one wording for every direction, so all levels sound the same."
            details.varied == details.instructions -> "Every direction in your voice has other wordings."
            else -> "${details.varied} of the ${details.instructions} directions in your voice have other wordings. The rest always sound the same."
        })
        if (now.entry != null && now.ready && details != null && details.varied > 0)
            preview(box, now.entry, "Play an example") { rt.varietyExample(now.entry.id, varied++) }
    }

    private fun advanced() {
        val source = ui.block()
        heading(source, "Download source")
        ui.label(source, when {
            rt.voices.source == null -> "Not set up"
            rt.voices.customSource == null -> "Built in"
            else -> requireNotNull(rt.voices.source).substringBeforeLast('/')
        }, color = ui.ink)
        ui.label(source, "Only use a source you trust. Changing it doesn’t affect installed voices.")
        wide(source, "Change download source", !ui.busy && !VoiceTransfer.state.running, ::editSource)
        val file = ui.block()
        heading(file, "Voice file")
        ui.label(file, "Add a navigation library (.anv) saved on this phone. Only use files you trust.")
        wide(file, "Add from a file", !ui.busy) { ui.chooseVoiceFile() }
        if (staged > 0 && !VoiceTransfer.state.running) {
            val unfinished = ui.block()
            heading(unfinished, "Unfinished downloads")
            ui.label(unfinished, "${size(staged)} is kept so downloads can continue. It clears itself after a week.")
        }
        val packs = ui.block()
        heading(packs, "Studio voices")
        ui.label(packs, "Import or export packs that belong to your own Studio voice profiles.")
        wide(packs, "Studio voice packs") { ui.navigate("Packs") }
    }

    private fun editSource() {
        val input = EditText(ui).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://"
            contentDescription = "Download source address"
            setText(rt.voices.customSource.orEmpty())
        }
        val body = ui.column().apply { setPadding(ui.dp(20), 0, ui.dp(20), 0); addView(input) }
        val builtIn = ui.getString(R.string.voice_source).isNotEmpty()
        AlertDialog.Builder(ui).setTitle("Download source").setView(body)
            .setMessage("Enter the address of a voice list." + if (builtIn) " Leave it empty to use the built-in source." else "")
            .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                ui.guarded {
                    rt.voices.setSource(input.text.toString())
                    refreshed = false
                    listing = null
                    ui.navigate("Library")
                }
            }.show()
    }

    fun fileChosen(uri: Uri, name: String) {
        val open = { requireNotNull(ui.contentResolver.openInputStream(uri)) }
        val origin = ui.screen
        if (origin != "Library" && origin != "Advanced") return
        ui.chooseRecordings(origin, name.removeSuffix(".anv"), {
            val identity = open().buffered().use(dev.animetts.tts.NavigationLibrary::identity)
            open().use(rt.voices::fileOptions) to minOf(rt.voices.room(identity.profileId), rt.voices.freeSpace() - VoiceInstaller.RESERVE)
        }) { choice, title ->
            val voice = rt.voices.importFile(open, title, choice)
            target = voice.id
            ui.runOnUiThread { ui.screen = "Voice"; load() }
        }
    }
}
