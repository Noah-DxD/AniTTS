package dev.animetts.voices

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import dev.animetts.R
import dev.animetts.storage.ProfileStore
import dev.animetts.storage.VoiceProfile
import dev.animetts.tts.NavigationBanks
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive.Identity
import dev.animetts.tts.Preferences
import dev.animetts.tts.PredictiveNavigationProvider
import java.io.File
import java.io.InputStream

/** Everything the Navigation screens need. Blocking calls belong on a background thread. */
internal class NavigationVoices(
    private val context: Context, private val prefs: Preferences, private val profiles: ProfileStore,
    private val banks: NavigationBanks, private val profileIdentity: (VoiceProfile) -> Identity,
    private val exclusive: (() -> Unit) -> Unit,
) {
    enum class Health { READY, MISSING, INCOMPATIBLE }

    /** One voice in the list. [profile] marks a pack made for a local Studio voice profile. */
    data class Entry(val id: String, val name: String, val language: String, val installed: InstalledVoice?,
                     val profile: VoiceProfile?, val release: VoiceRelease?, val bytes: Long, val active: Boolean,
                     val health: Health) {
        val present get() = installed != null || profile != null
        val update get() = release != null && installed?.release != null && release.version > installed.release.version
    }

    data class Listing(val entries: List<Entry>, val source: String?, val saved: Long?, val notice: String?)

    data class Status(val entry: Entry?, val details: NavigationBanks.Details?, val ready: Boolean, val message: String,
                      val used: Long, val limit: Long, val free: Long, val mapsInstalled: Boolean, val lastPlayed: Long?)

    private val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    @Suppress("DEPRECATION")
    val appVersion = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
    private val root = context.noBackupFilesDir
    private val store = VoiceStore(File(root, "navigation-voices"), banks)
    private val downloads = VoiceDownload(debug)
    private val installer = VoiceInstaller(store, banks, File(root, "navigation-downloads"), downloads, appVersion, root::getUsableSpace)
    @Volatile private var catalog: Pair<String, VoiceCatalog>? = null
    /** Set only when the navigation client confirms that it played a recording. */
    @Volatile var lastPlayed: Long? = null

    fun recover() { store.recover(); installer.expire() }

    // Voice list

    val source: String? get() = voiceSource(prefs.voiceSource ?: context.getString(R.string.voice_source), debug)
    val customSource get() = prefs.voiceSource

    fun setSource(text: String?) {
        if (!text.isNullOrBlank()) requireNotNull(voiceSource(text, debug)) { "Enter an https:// address." }
        check(prefs.data.edit().putString("voiceSource", text?.trim()?.ifEmpty { null }).commit())
        catalog = null
    }

    fun refresh(): Listing {
        val from = source ?: return listing(null)
        return try {
            val text = downloads.text(from, VoiceCatalog.MAX_BYTES)
            val parsed = VoiceCatalog.parse(text)
            catalog = from to parsed
            store.saveCatalog(from, text)
            listing(if (parsed.skipped > 0) "Some voices in this list can’t be shown." else null)
        } catch (e: Exception) { listing(describe(e)) }
    }

    fun listing(notice: String? = null): Listing {
        val from = source
        val saved = from?.let(store::savedCatalog)
        val known = catalog?.takeIf { it.first == from }?.second ?: saved?.first
        val releases = known?.voices.orEmpty().associateBy { it.id }
        val active = activeId()
        val installed = store.list()
        val mine = installed.map { voice ->
            Entry(voice.id, voice.name, voice.language, voice, null, releases[voice.id] ?: voice.release,
                banks.bytes(voice.id), voice.id == active, if (store.intact(voice)) Health.READY else Health.MISSING)
        }
        val ids = installed.map { it.id }.toSet()
        val local = profiles.list().filter { it.id !in ids && banks.bytes(it.id) > 0 }.map { profile ->
            val usable = banks.details(profileIdentity(profile)) != null
            Entry(profile.id, profile.name, "ja-JP", null, profile, releases[profile.id], banks.bytes(profile.id),
                profile.id == active, if (usable) Health.READY else Health.INCOMPATIBLE)
        }
        val taken = ids + local.map { it.id }
        val remote = known?.voices.orEmpty().filter { it.id !in taken }.map {
            Entry(it.id, it.name, it.language, null, null, it, 0, false, Health.READY)
        }
        return Listing(mine + local + remote, from, saved?.second, notice)
    }

    fun entry(id: String): Entry? = listing().entries.firstOrNull { it.id == id }
    fun supported(release: VoiceRelease) = release.supported(appVersion)
    fun plan(release: VoiceRelease, size: VoiceRelease.Size) = installer.plan(release, size)
    fun room(id: String) = budget() - (banks.bytes() - banks.bytes(id))
    fun freeSpace(): Long = root.usableSpace
    fun stagedBytes() = installer.stagedBytes()

    // Selection. Without an explicit choice the active Studio profile keeps working as before.

    fun activeId(): String? = prefs.navigationVoice?.takeIf { id ->
        store.get(id) != null || profiles.list().any { it.id == id }
    } ?: profiles.active()?.id

    fun activeIdentity(): Identity? {
        val id = prefs.navigationVoice
        if (id != null) {
            store.get(id)?.let { return it.identity }
            profiles.list().firstOrNull { it.id == id }?.let { return profileIdentity(it) }
        }
        val profile = profiles.active() ?: return null
        return store.get(profile.id)?.identity ?: profileIdentity(profile)
    }

    fun identity(id: String): Identity? = store.get(id)?.identity
        ?: profiles.list().firstOrNull { it.id == id }?.let(profileIdentity)

    fun select(id: String) {
        requireNotNull(identity(id)) { Problem.MISSING.text }
        check(prefs.data.edit().putString("navigationVoice", id).commit())
    }

    // Library changes

    private fun budget() = prefs.packLimitMiB * 1024L * 1024

    fun install(id: String, tier: Tier, cancelled: () -> Boolean, progress: (Phase, Long, Long) -> Unit): InstalledVoice {
        val release = entry(id)?.release ?: problem(Problem.GONE)
        val size = release.size(tier) ?: problem(Problem.GONE)
        return installer.install(source, release, size, budget(), exclusive, cancelled, progress).also(::activateFirst)
    }

    fun fileOptions(input: InputStream): List<NavigationLibrary.Option> = NavigationLibrary.choices(null, input.buffered())

    /** Add a trusted .anv file directly. The pack supplies its own identity. */
    fun importFile(open: () -> InputStream, name: String, choice: NavigationLibrary.Option): InstalledVoice {
        val identity = open().buffered().use(NavigationLibrary::identity)
        val stage = File.createTempFile(VoiceInstaller.IMPORT, ".anv", File(root, "navigation-downloads").apply { mkdirs() })
        try {
            if (choice.bytes > room(identity.profileId)) problem(Problem.LIMIT)
            if (choice.bytes + VoiceInstaller.RESERVE > freeSpace()) problem(Problem.SPACE)
            val pack = open().use { NavigationLibrary.stage(stage, identity, it.buffered(), choice.bytes, choice) }
            val voice = InstalledVoice(name.trim().take(80).ifEmpty { "Navigation voice" }, identity, pack.fingerprint,
                pack.instructions, pack.recordings, Tier.entries[choice.edition.ordinal])
            exclusive { store.install(stage, voice, budget()) }
            return voice.also(::activateFirst)
        } finally { stage.delete() }
    }

    private fun activateFirst(voice: InstalledVoice) {
        val current = activeIdentity()
        if (current == null || banks.scope(current) == null) select(voice.id)
    }

    fun remove(id: String) {
        exclusive { store.remove(id) }
        installer.discard(id)
        if (prefs.navigationVoice == id) check(prefs.data.edit().remove("navigationVoice").commit())
    }

    fun discardDownload(id: String) = installer.discard(id)
    fun managed(id: String) = store.get(id) != null
    /** Called after a manual profile import has replaced the pack for the same voice. */
    fun replacedByHand(id: String) = store.forget(id)

    // Dashboard

    @Suppress("DEPRECATION")
    internal fun mapsInstalled() = try {
        context.packageManager.getPackageInfo(PredictiveNavigationProvider.MAPS_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) { false }

    /** Ready means that the active pack opened and one of its recordings decoded just now. */
    fun status(): Status {
        val entry = listing().entries.firstOrNull { it.active && it.present }
        val identity = entry?.let { identity(it.id) }
        val details = identity?.let { runCatching { banks.details(it) }.getOrNull() }
        val ready = details != null && prefs.navigationOnly && banks.hasVerified(details.sample, identity)
        val message = when {
            entry == null -> "Choose a voice to get started."
            entry.health == Health.MISSING -> Problem.MISSING.text
            details == null -> "This voice library doesn’t match its voice settings. Install it again or choose another voice."
            ready -> "Voice ready for offline playback. Check Maps access below."
            else -> "This voice library is damaged. Install it again to repair it."
        }
        return Status(entry, details, ready, message, banks.bytes(), budget(), freeSpace(), mapsInstalled(), lastPlayed)
    }

    // Previews

    /** A decoded recording from the installed library. [turn] walks through its instructions. */
    fun preview(id: String, turn: Int): Pair<String, ByteArray> {
        val identity = identity(id) ?: problem(Problem.MISSING)
        val sources = runCatching { banks.sources(identity) }.getOrNull() ?: problem(Problem.MISSING)
        // A stride visits turns, distances and headings instead of ten similar distances.
        val source = sources[(turn * 7 + sources.size / 2).mod(sources.size)]
        return source to (runCatching { banks.preview(identity, source) }.getOrNull() ?: problem(Problem.MISSING))
    }

    /** What the chosen variety sounds like, one wording per [turn]. */
    fun example(id: String, turn: Int): Pair<String, ByteArray> =
        runCatching { banks.example(identity(id) ?: problem(Problem.MISSING), turn) }.getOrNull() ?: problem(Problem.MISSING)

    fun sample(release: VoiceRelease, cancelled: () -> Boolean): File {
        val sample = release.sample ?: problem(Problem.GONE)
        if (sample.bytes > 4L * 1024 * 1024) problem(Problem.CATALOG)
        val directory = File(context.cacheDir, "voice-samples")
        return downloads.file(fileUrl(source ?: problem(Problem.NO_SOURCE), sample), sample, directory, cancelled) {}
    }
}
