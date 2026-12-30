package dev.animetts.voices

import dev.animetts.tts.NavigationBanks
import dev.animetts.tts.NavigationLibrary
import java.io.File
import java.util.concurrent.CancellationException

internal enum class Phase { DOWNLOADING, VERIFYING }

/**
 * Install, resize, update and repair are the same job: collect the modules of one size, build a
 * complete new pack next to the old one and swap it in. The old pack plays until that swap.
 */
internal class VoiceInstaller(
    private val store: VoiceStore,
    private val banks: NavigationBanks,
    private val staging: File,
    private val downloads: VoiceDownload,
    private val app: Int,
    private val free: () -> Long,
) {
    /** What a size costs from here. [download] excludes audio already installed or partly fetched. */
    data class Plan(val download: Long, val staged: Long, val reused: Set<RemoteFile>, val needed: Long)

    private fun directory(id: String) = File(staging, id)

    private fun reusable(release: VoiceRelease, size: VoiceRelease.Size): Pair<NavigationLibrary?, Map<RemoteFile, NavigationLibrary>> {
        val current = store.get(release.id)?.takeIf(store::intact) ?: return null to emptyMap()
        val donor = banks.donor(current.identity) ?: return null to emptyMap()
        val audio = donor.digests
        return donor to release.files(size).mapNotNull { file ->
            val index = runCatching { NavigationLibrary.openIndex(store.index(file)) }.getOrNull() ?: return@mapNotNull null
            (file to index).takeIf { index.identity == current.identity && audio.containsAll(index.digests) }
        }.toMap()
    }

    fun plan(release: VoiceRelease, size: VoiceRelease.Size): Plan {
        val reused = reusable(release, size).second.keys
        val fetch = release.files(size).filter { it !in reused }
        val staged = fetch.sumOf { downloads.staged(it, directory(release.id)) }
        val download = fetch.sumOf { it.bytes } - staged
        // The modules and the finished pack exist side by side until the old pack is replaced.
        return Plan(download, staged, reused, download + size.bytes + RESERVE)
    }

    fun install(source: String?, release: VoiceRelease, size: VoiceRelease.Size, budget: Long,
                exclusive: (() -> Unit) -> Unit, cancelled: () -> Boolean, progress: (Phase, Long, Long) -> Unit): InstalledVoice {
        if (!release.supported(app)) problem(Problem.UNSUPPORTED)
        require(size in release.sizes)
        fun room() = budget - (banks.bytes() - banks.bytes(release.id))
        val plan = plan(release, size)
        if (size.bytes > room()) problem(Problem.LIMIT)
        if (plan.needed > free()) problem(Problem.SPACE)
        val directory = directory(release.id)
        directory.mkdirs()
        val merged = File(directory, "library.anv")
        try {
            val files = release.files(size)
            val total = files.filter { it !in plan.reused }.sumOf { it.bytes }
            var done = 0L
            val fetched = files.filter { it !in plan.reused }.associateWith { file ->
                val url = fileUrl(source ?: problem(Problem.NO_SOURCE), file)
                downloads.file(url, file, directory, cancelled) { progress(Phase.DOWNLOADING, done + it, total) }
                    .also { done += file.bytes }
            }
            progress(Phase.VERIFYING, 0, 0)
            val (donor, indexes) = reusable(release, size)
            val pack = try {
                val modules = files.map { file ->
                    fetched[file]?.let(NavigationLibrary::openAny)
                        ?: indexes[file] ?: problem(Problem.INTERRUPTED)
                }
                NavigationLibrary.assemble(merged, modules, donor)
            } catch (e: IllegalArgumentException) {
                problem(Problem.INCOMPATIBLE, cause = e)
            }
            if (pack.identity.profileId != release.id || pack.identity.language != release.language || !pack.compressed) {
                problem(Problem.INCOMPATIBLE)
            }
            if (pack.fingerprint != size.fingerprint || merged.length() != size.bytes ||
                pack.instructions != size.instructions || pack.recordings != size.recordings) problem(Problem.DAMAGED)
            if (cancelled()) throw CancellationException()
            val voice = InstalledVoice(release.name, pack.identity, pack.fingerprint, pack.instructions,
                pack.recordings, size.tier, release)
            exclusive {
                if (merged.length() > room()) problem(Problem.LIMIT)
                store.install(merged, voice, budget, fetched.toList())
            }
            directory.deleteRecursively()
            return voice
        } catch (e: VoiceException) {
            // Digest-checked modules that still don't form this voice would fail again.
            if (e.problem == Problem.DAMAGED || e.problem == Problem.INCOMPATIBLE) directory.deleteRecursively()
            throw e
        } finally {
            merged.delete()
        }
    }

    fun discard(id: String) { directory(id).deleteRecursively() }
    fun stagedBytes(): Long = staging.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /**
     * Runs when the app starts. Unfinished downloads are kept for a week.
     * The copy of an interrupted file import can't continue, so it goes at once.
     */
    fun expire(now: Long = System.currentTimeMillis()) {
        for (item in staging.listFiles().orEmpty()) {
            val newest = item.walkBottomUp().maxOf { it.lastModified() }
            val import = item.isFile && item.name.startsWith(IMPORT)
            if (import || now - newest > 7L * 24 * 3600 * 1000) item.deleteRecursively()
        }
    }

    companion object {
        const val RESERVE = 64L * 1024 * 1024
        const val IMPORT = "import-"
    }
}
