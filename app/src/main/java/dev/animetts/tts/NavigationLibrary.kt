package dev.animetts.tts

import dev.animetts.storage.boundedCopy
import dev.animetts.storage.publish
import dev.animetts.tts.NavigationPackArchive.Identity
import dev.animetts.tts.NavigationVariations.Wording
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

internal fun ByteArray.voiceDigest(): ByteArray = MessageDigest.getInstance("SHA-256").digest(this)

/**
 * Self-contained, seekable prepared speech. The bounded index is the only resident part.
 * Offsets are computed from first appearances of distinct PCM digests, never supplied by a file.
 */
internal class NavigationLibrary private constructor(
    private val file: File,
    val identity: Identity,
    private val index: Map<String, List<Take>>,
    val recordings: Int,
    val fingerprint: String,
    private val expectedBytes: Long,
) {
    data class Recording(val source: String, val wording: Wording, val number: Int, val pcm: File)
    data class Take(val wording: Wording, val number: Int, val sha256: String, val size: Int, val offset: Long)
    val instructions get() = index.size
    fun publishedAt(target: File) = NavigationLibrary(target, identity, index, recordings, fingerprint, expectedBytes)
    fun candidates(source: String): List<Take> = index[source].orEmpty()

    fun read(take: Take): ByteArray = RandomAccessFile(file, "r").use { read(it, take) }

    private fun read(input: RandomAccessFile, take: Take): ByteArray {
        input.seek(take.offset)
        val pcm = ByteArray(take.size)
        input.readFully(pcm)
        require(pcm.voiceDigest().lowercaseHex() == take.sha256 && pcm.any { it != 0.toByte() }) {
            "Silent or corrupt recording"
        }
        return pcm
    }

    companion object {
        const val MAGIC = 0x414E5632 // ANV2
        private const val HEADER = 4 + 4 + 32
        private const val INDEX_LIMIT = 16 * 1024 * 1024
        const val MAX_RECORDINGS = 100_000
        const val MAX_TAKES = 16

        private fun validate(identity: Identity) {
            require(identity.backend == "FISH" && identity.sampleRate == 44100 &&
                identity.language == "ja-JP" && identity.speed == 100 && identity.pitch == 100) {
                "ANV2 requires Japanese Fish speech at native rate and pitch"
            }
        }

        /** Write a complete replacement on the same filesystem. Never expose a partial bank. */
        fun write(destination: File, identity: Identity, rows: List<Recording>) {
            validate(identity)
            require(rows.size in 1..MAX_RECORDINGS)
            val payloads = linkedMapOf<String, File>()
            val groups = rows.groupBy { it.source }.toSortedMap()
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                val json = identity.json().toString().toByteArray()
                out.writeInt(json.size)
                out.write(json)
                out.writeInt(groups.size)
                for ((source, records) in groups) {
                    val options = NavigationVariations.forText(source)
                    require(records.size <= options.size * MAX_TAKES)
                    out.writeUTF(source)
                    out.writeInt(records.size)
                    for (r in records.sortedWith(compareBy({ it.wording.style }, { it.number }))) {
                        require(r.wording in options && r.number in 1..MAX_TAKES)
                        require(r.pcm.length() in 2..identity.sampleRate * 60L && r.pcm.length() % 2 == 0L)
                        val hash = r.pcm.readBytes().voiceDigest()
                        payloads.putIfAbsent(hash.lowercaseHex(), r.pcm)
                        out.writeUTF(r.wording.style.name)
                        out.writeUTF(r.wording.text)
                        out.writeInt(r.number)
                        out.writeInt(r.pcm.length().toInt())
                        out.write(hash)
                        require(buffer.size() <= INDEX_LIMIT) { "Split the library into smaller route packs" }
                    }
                }
            }
            val directory = destination.absoluteFile.parentFile!!
            directory.mkdirs()
            val stage = File.createTempFile(".bank-", ".part", directory)
            try {
                DataOutputStream(stage.outputStream().buffered()).use { out ->
                    val bytes = buffer.toByteArray()
                    out.writeInt(MAGIC)
                    out.writeInt(bytes.size)
                    out.write(bytes.voiceDigest())
                    out.write(bytes)
                    for (path in payloads.values) path.inputStream().use { it.copyTo(out, 65536) }
                }
                open(stage, identity, verifyAll = true)
                publish(stage, destination)
            } finally {
                stage.delete()
            }
        }

        fun open(file: File, expected: Identity, verifyAll: Boolean = false): NavigationLibrary {
            val result = file.inputStream().buffered().use { parseIndex(file, expected, it) }
            require(file.length() == result.expectedBytes) { "Invalid library length" }
            if (verifyAll) result.verify()
            return result
        }

        /** Reject malformed or oversized inputs before copying their payload. Never buffer a bank. */
        fun stage(file: File, expected: Identity, source: InputStream, available: Long): NavigationLibrary {
            val library = DataOutputStream(file.outputStream().buffered()).use { output ->
                val parsed = parseIndex(file, expected, source, output)
                require(parsed.expectedBytes <= available) { "Insufficient free space for staged voice library" }
                // DataOutputStream.size() saturates at Int.MAX_VALUE. Here it counts only the bounded header.
                val payload = parsed.expectedBytes - output.size().toLong()
                require(boundedCopy(source, output, payload) == payload) { "Truncated voice library" }
                parsed
            }
            require(file.length() == library.expectedBytes)
            library.verify()
            return library
        }

        private fun parseIndex(file: File, expected: Identity, sourceStream: InputStream,
                               copy: DataOutputStream? = null): NavigationLibrary {
            validate(expected)
            val bytes = DataInputStream(sourceStream).let { input ->
                require(input.readInt() == MAGIC)
                val size = input.readInt()
                require(size in 1..INDEX_LIMIT)
                val hash = ByteArray(32).also { input.readFully(it) }
                ByteArray(size).also {
                    input.readFully(it)
                    require(it.voiceDigest().contentEquals(hash)) { "Damaged library index" }
                    copy?.apply { writeInt(MAGIC); writeInt(size); write(hash); write(it) }
                }
            }
            val input = DataInputStream(ByteArrayInputStream(bytes))
            val size = input.readInt()
            require(size in 1..input.available())
            val json = ByteArray(size).also { input.readFully(it) }
            require(NavigationPackArchive.identity(JSONObject(json.decodeToString())) == expected) {
                "Prepared voice or synthesis settings do not match"
            }
            val index = linkedMapOf<String, List<Take>>()
            val unique = linkedMapOf<String, Take>()
            val bySentence = HashMap<Pair<String, Int>, String>()
            var offset = HEADER + bytes.size.toLong()
            val count = input.readInt()
            require(count in 1..MAX_RECORDINGS)
            var total = 0
            repeat(count) {
                val source = input.readUTF()
                require(source !in index)
                val options = NavigationVariations.forText(source)
                val n = input.readInt()
                require(n in 1..options.size * MAX_TAKES)
                total += n
                require(total <= MAX_RECORDINGS)
                val takes = List(n) {
                    val style = input.readUTF()
                    val text = input.readUTF()
                    val wording = requireNotNull(options.find { it.style.name == style && it.text == text }) {
                        "Wording does not match the source instruction"
                    }
                    val number = input.readInt()
                    val length = input.readInt()
                    require(number in 1..MAX_TAKES && length in 2..expected.sampleRate * 60 && length % 2 == 0)
                    val hash = ByteArray(32).also { input.readFully(it) }.lowercaseHex()
                    val previous = bySentence.put(text to number, hash)
                    require(previous == null || previous == hash) { "Conflicting take" }
                    val clip = unique.getOrPut(hash) {
                        Take(wording, number, hash, length, offset).also { offset += length }
                    }
                    require(clip.wording.text == text && clip.number == number && clip.size == length) {
                        "Duplicate audio across distinct sentences or takes"
                    }
                    clip.copy(wording = wording)
                }
                require(takes.distinctBy { it.sha256 }.size == n) { "Duplicate recording" }
                index[source] = takes
            }
            require(input.available() == 0) { "Invalid library index length" }
            return NavigationLibrary(file, expected, index, unique.size, bytes.voiceDigest().lowercaseHex(), offset)
        }
    }

    private fun verify() {
        RandomAccessFile(file, "r").use { stream ->
            val seen = HashSet<Long>()
            for (takes in index.values) for (take in takes) if (seen.add(take.offset)) read(stream, take)
        }
    }
}

/**
 * Single-route adapter for predictors. The route owner supplies monotonic cue ordinals
 * (advance and immediate cues get separate ordinals) and monotonic milliseconds.
 * Only the final confirmed instruction can select and consume a recording.
 */
internal class PredictiveNavigation(
    private val bank: NavigationLibrary,
    private val clockMs: () -> Long,
) {
    private data class Cue(val text: String, val deadline: Long, val context: NavigationVariations.Context)
    private val pending = sortedMapOf<Long, Cue>()
    private val delivery = KaorukoDelivery()
    private var generation = -1L
    private var last = -1L

    @Synchronized fun begin(routeGeneration: Long) {
        require(routeGeneration > generation)
        generation = routeGeneration
        last = -1L
        pending.clear()
    }

    @Synchronized fun anticipate(
        routeGeneration: Long, ordinal: Long, source: String, deadlineMs: Long,
        context: NavigationVariations.Context = NavigationVariations.context(source),
    ): Boolean {
        val now = clockMs()
        pending.entries.removeAll { it.value.deadline <= now }
        if (generation < 0 || routeGeneration != generation || ordinal <= last || deadlineMs <= now ||
            bank.candidates(source).isEmpty()) return false
        val cue = Cue(source, deadlineMs, context)
        pending[ordinal]?.let { return it == cue }
        if (pending.size >= 32) return false
        pending[ordinal] = cue
        return true
    }

    @Synchronized fun confirm(
        routeGeneration: Long, ordinal: Long, actual: String, identity: Identity,
    ): Pair<NavigationLibrary.Take, ByteArray>? {
        if (generation < 0 || routeGeneration != generation || identity != bank.identity || ordinal <= last) return null
        // The actual navigation event advances the route even on a prediction or recording miss.
        val cue = pending[ordinal]
        last = ordinal
        pending.keys.removeAll { it <= ordinal }
        if (cue == null || cue.text != actual || clockMs() >= cue.deadline) return null
        val take = delivery.choose(bank.candidates(actual), cue.context)
        val pcm = try { bank.read(take) } catch (_: Exception) { return null }
        if (clockMs() >= cue.deadline) return null
        delivery.delivered(take)
        return take to pcm
    }
}

/** Data for a private, read-only PCM URI. A token describes an offer, not a playback. */
internal data class LibraryOffer(val scope: String, val token: String, val rate: Int, val pcm: ByteArray) {
    val bytes: Long get() = pcm.size.toLong()
}

/** Writes serialized by Runtime's worker. Provider reads never queue behind inference. */
internal class NavigationBanks(
    private val root: File,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Ticket(val source: String, val take: NavigationLibrary.Take, val expires: Long)
    private val offers = linkedMapOf<String, Ticket>()
    private var current: NavigationLibrary? = null
    private var delivery = KaorukoDelivery()

    private fun path(id: String): File {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
        return File(root, "$id.anv")
    }

    fun bytes(id: String? = null): Long = if (id != null) path(id).length() else
        root.listFiles().orEmpty().filter { it.extension == "anv" }.sumOf { it.length() }

    @Synchronized fun clear(id: String? = null) {
        offers.clear()
        current = null
        delivery = KaorukoDelivery()
        if (id != null) path(id).delete() else root.listFiles().orEmpty().forEach { it.delete() }
    }

    fun install(input: InputStream, expected: Identity, budget: Long = Long.MAX_VALUE): Int {
        val target = path(expected.profileId)
        root.mkdirs()
        require(budget > 0)
        val available = minOf(budget - (bytes() - target.length()), preparedSpace(root))
        require(available > 0) { "No remaining prepared storage" }
        val stage = File.createTempFile(".bank-", ".part", root)
        try {
            val bank = NavigationLibrary.stage(stage, expected, input, available)
            synchronized(this) {
                publish(stage, target)
                current = bank.publishedAt(target)
                offers.clear()
                delivery = KaorukoDelivery()
            }
            return bank.recordings
        } finally {
            stage.delete()
        }
    }

    private fun active(expected: Identity): NavigationLibrary? {
        val file = path(expected.profileId)
        if (!file.isFile) return null
        return current?.takeIf { it.identity == expected } ?: NavigationLibrary.open(file, expected).also {
            current = it
            offers.clear()
            delivery = KaorukoDelivery()
        }
    }

    @Synchronized fun scope(expected: Identity): String? = try {
        active(expected)?.fingerprint
    } catch (_: Exception) { null }

    /** In-memory hints only. The UI must never open a large index on the main thread. */
    @Synchronized fun indexed(source: String, expected: Identity): Boolean =
        current?.takeIf { it.identity == expected }?.candidates(source)?.isNotEmpty() == true

    /** Preparation probes must not issue or evict playback tickets. */
    @Synchronized fun hasVerified(source: String, expected: Identity): Boolean {
        return try {
            val bank = active(expected) ?: return false
            val take = bank.candidates(source).firstOrNull() ?: return false
            bank.read(take)
            true
        } catch (_: Exception) { false }
    }

    /** Route-independent. Repeat downloads are idempotent and retain no PCM in the ticket map. */
    @Synchronized fun prefetch(source: String, expected: Identity, scope: String): LibraryOffer? {
        if (scope(expected) != scope) return null
        val bank = current ?: return null
        val choices = bank.candidates(source)
        if (choices.isEmpty()) return null
        val now = nowMs()
        offers.entries.removeAll { it.value.expires <= now }
        val previous = offers.entries.firstOrNull { it.value.source == source }
        val take = previous?.value?.take ?: delivery.choose(choices, NavigationVariations.context(source))
        val pcm = try { bank.read(take) } catch (_: Exception) { return null }
        val token = previous?.key ?: java.util.UUID.randomUUID().toString().also {
            if (offers.size >= 64) offers.remove(offers.keys.first())
            offers[it] = Ticket(source, take, now + 600_000L)
        }
        return LibraryOffer(scope, token, expected.sampleRate, pcm)
    }

    /** Only the player can acknowledge an offer. A stale or incorrect callback cannot rotate speech. */
    @Synchronized fun played(source: String, expected: Identity, scope: String, token: String): Boolean {
        val bank = current ?: return false
        if (bank.identity != expected || bank.fingerprint != scope || !path(expected.profileId).isFile) return false
        val ticket = offers[token] ?: return false
        if (ticket.source != source || ticket.expires <= nowMs()) return false
        offers.remove(token)
        delivery.delivered(ticket.take)
        return true
    }

    /** Direct TTS delivery only. Never use this path for speculative downloads. */
    @Synchronized fun lookup(source: String, expected: Identity, stopped: () -> Boolean): Pair<String, ByteArray>? {
        if (stopped()) return null
        val bank = active(expected) ?: return null
        val candidates = bank.candidates(source)
        if (candidates.isEmpty()) return null
        val take = delivery.choose(candidates, NavigationVariations.context(source))
        val pcm = bank.read(take)
        if (stopped()) return null
        offers.entries.removeAll { it.value.source == source }
        delivery.delivered(take)
        return take.wording.text to pcm
    }
}
