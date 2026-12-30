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

internal fun interface OpusDecoder {
    /** Bounded mono PCM16 at the original 44.1 kHz. */
    fun decode(encoded: ByteArray, pcmBytes: Int): ByteArray
}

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
    /** Exact settings JSON from the file. Key order differs between platforms, and it is part of the fingerprint. */
    private val settings: ByteArray,
) {
    data class Recording(val source: String, val wording: Wording, val number: Int, val pcm: File,
                         val opus: File? = null)
    data class Take(val wording: Wording, val number: Int, val sha256: String, val size: Int, val offset: Long,
                    val encodedSize: Int = 0) {
        val storedSize get() = if (encodedSize == 0) size else encodedSize
    }
    enum class Edition(val perCue: Int) { SINGLE(1), DOUBLE(2), TRIPLE(3), FULL(Int.MAX_VALUE) }
    data class Option(val edition: Edition, val instructions: Int, val recordings: Int,
                      val bytes: Long, val originalFingerprint: String)
    val instructions get() = index.size
    val varied by lazy { index.values.count { rows -> rows.any { it.wording.text != rows[0].wording.text } } }
    // The fingerprint survives a restart. In-memory playback tickets do not.
    val playbackScope = "$fingerprint:${java.util.UUID.randomUUID()}"
    val compressed get() = index.values.first().first().encodedSize != 0
    val sources get() = index.keys.toList()
    /** Payload digests, including those of an index kept without its audio. */
    val digests get() = index.values.flatMapTo(linkedSetOf()) { rows -> rows.map { it.sha256 } }
    private val hasAudio get() = file.length() == expectedBytes
    fun publishedAt(target: File) = NavigationLibrary(target, identity, index, recordings, fingerprint, expectedBytes, settings)
    fun candidates(source: String): List<Take> = index[source].orEmpty()

    fun read(take: Take, decoder: OpusDecoder? = null): ByteArray {
        val bytes = RandomAccessFile(file, "r").use { payload(it, take) }
        if (take.encodedSize == 0) return bytes
        val pcm = requireNotNull(decoder) { "Opus playback is unavailable" }.decode(bytes, take.size)
        require(pcm.size == take.size && pcm.any { it != 0.toByte() }) { "Invalid decoded recording" }
        return pcm
    }

    private fun payload(input: RandomAccessFile, take: Take): ByteArray {
        input.seek(take.offset)
        val pcm = ByteArray(take.storedSize)
        input.readFully(pcm)
        return validatePayload(take, pcm)
    }

    private fun validatePayload(take: Take, pcm: ByteArray): ByteArray {
        require(pcm.voiceDigest().lowercaseHex() == take.sha256 && pcm.any { it != 0.toByte() }) {
            "Silent or corrupt recording"
        }
        if (take.encodedSize != 0) {
            // The desktop writer emits a single mono Opus stream with a standard identification page.
            require(pcm.decodeToString(0, 4) == "OggS" && pcm[4].toInt() == 0 &&
                pcm[26].toInt() == 1 && pcm[27].toInt() == 19 &&
                pcm.decodeToString(28, 36) == "OpusHead" && pcm[37].toInt() == 1 &&
                pcm[46].toInt() == 0) { "Expected mono Ogg Opus" }
        }
        return pcm
    }

    private fun reduced(edition: Edition): Layout {
        // Prefer original readings. Never substitute, shorten or drop a source key.
        val kept = index.mapValues { (_, rows) ->
            rows.sortedWith(compareBy({ it.wording.style }, { it.number })).take(edition.perCue)
        }
        return layout(identity, kept, compressed, settings)
    }

    private fun options(): List<Option> = buildList {
        val maximum = index.values.maxOf { it.size }
        for (edition in Edition.entries) {
            if (edition == Edition.FULL) {
                add(Option(edition, instructions, recordings, expectedBytes, fingerprint))
            } else if (edition.perCue < maximum) {
                val selection = reduced(edition)
                add(Option(edition, instructions, selection.offsets.size, selection.bytes, fingerprint))
            }
        }
    }

    /** Read every source payload once, including discarded takes. Shared audio may
     * first occur under a different cue in the smaller index, so place it by digest. */
    private fun stageReduced(input: InputStream, selected: Option, available: Long): NavigationLibrary {
        val layout = reduced(selected.edition)
        require(layout.bytes == selected.bytes && layout.bytes <= available) { "Insufficient pack space" }
        val seen = hashSetOf<String>()
        val stream = DataInputStream(input)
        RandomAccessFile(file, "rw").use { out ->
            out.setLength(0)
            out.write(layout.header)
            for (rows in index.values) for (take in rows) {
                if (!seen.add(take.sha256)) continue
                val data = ByteArray(take.storedSize)
                stream.readFully(data)
                validatePayload(take, data)
                layout.offsets[take.sha256]?.let { offset ->
                    if (out.filePointer != offset) out.seek(offset)
                    out.write(data)
                }
            }
            require(stream.read() == -1) { "Trailing library data" }
        }
        return open(file, identity, verifyAll = true)
    }

    companion object {
        const val MAGIC = 0x414E5632 // ANV2
        const val OPUS_MAGIC = 0x414E5633 // ANV3
        private val encodedRange = 48..1_048_576
        private const val HEADER = 4 + 4 + 32
        private const val INDEX_LIMIT = 16 * 1024 * 1024
        const val MAX_RECORDINGS = 100_000
        const val MAX_TAKES = 16

        /** Engines that recordings may come from. A library always names the one that made it, and only
         * [Identity.backend] FISH can also be made on the phone. */
        val ENGINES = mapOf("FISH" to "Fish S1-mini", "IRODORI" to "Irodori-TTS v5 Small")

        private fun validate(identity: Identity) {
            require(identity.backend in ENGINES && identity.sampleRate == 44100 &&
                identity.language == "ja-JP" && identity.speed == 100 && identity.pitch == 100) {
                "A library needs Japanese speech from a known engine at native rate and pitch"
            }
        }

        private class Layout(val header: ByteArray, val offsets: Map<String, Long>, val bytes: Long)

        private fun layout(identity: Identity, groups: Map<String, List<Take>>, compressed: Boolean,
                           settings: ByteArray = identity.json().toString().toByteArray()): Layout {
            validate(identity)
            require(groups.values.sumOf { it.size.toLong() } in 1..MAX_RECORDINGS.toLong())
            val lengths = linkedMapOf<String, Int>()
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                out.writeInt(settings.size)
                out.write(settings)
                out.writeInt(groups.size)
                for ((source, records) in groups) {
                    require(records.size <= NavigationVariations.Style.entries.size * MAX_TAKES)
                    out.writeUTF(source)
                    out.writeInt(records.size)
                    for (r in records) {
                        require(NavigationVariations.find(source, r.wording.style.name, r.wording.text) != null && r.number in 1..MAX_TAKES)
                        require(r.size in 2..identity.sampleRate * 60 && r.size % 2 == 0)
                        require(if (compressed) r.encodedSize in encodedRange else r.encodedSize == 0)
                        lengths.putIfAbsent(r.sha256, r.storedSize)
                        out.writeUTF(r.wording.style.name)
                        out.writeUTF(r.wording.text)
                        out.writeInt(r.number)
                        out.writeInt(r.size)
                        if (compressed) out.writeInt(r.encodedSize)
                        out.write(ByteArray(32) { i ->
                            ((r.sha256[i*2].digitToInt(16) shl 4) or r.sha256[i*2+1].digitToInt(16)).toByte()
                        })
                        require(buffer.size() <= INDEX_LIMIT) { "Split the library into smaller route packs" }
                    }
                }
            }
            val bytes = buffer.toByteArray()
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use { out ->
                out.writeInt(if (compressed) OPUS_MAGIC else MAGIC)
                out.writeInt(bytes.size)
                out.write(bytes.voiceDigest())
                out.write(bytes)
            }
            var cursor = header.size().toLong()
            val offsets = lengths.mapValues { (_, size) -> cursor.also { cursor += size } }
            return Layout(header.toByteArray(), offsets, cursor)
        }

        /** Write a complete replacement on the same filesystem. Never expose a partial bank. */
        fun write(destination: File, identity: Identity, rows: List<Recording>) {
            validate(identity)
            require(rows.size in 1..MAX_RECORDINGS)
            val compressed = rows.first().opus != null
            require(rows.all { (it.opus != null) == compressed }) { "Mixed audio formats" }
            val payloads = linkedMapOf<String, File>()
            val groups = rows.groupBy { it.source }.toSortedMap().mapValues { (_, group) ->
                group.sortedWith(compareBy({ it.wording.style }, { it.number })).map { r ->
                    val length = r.pcm.length()
                    require(length in 2..identity.sampleRate * 60L && length % 2 == 0L)
                    val payload = r.opus ?: r.pcm
                    if (compressed) require(payload.length() in 48L..encodedRange.last.toLong())
                    val hash = payload.readBytes().voiceDigest().lowercaseHex()
                    payloads.putIfAbsent(hash, payload)
                    Take(r.wording, r.number, hash, length.toInt(), 0, r.opus?.length()?.toInt() ?: 0)
                }
            }
            writeLayout(destination, identity, layout(identity, groups, compressed)) { hash, out ->
                payloads.getValue(hash).inputStream().use { it.copyTo(out, 65536) }
            }
        }

        /** Offline only. Combine disjoint verified packs without rendering or re-encoding.
         * [approved] keeps only these payload digests, and every one of them has to exist. */
        fun combine(destination: File, banks: List<NavigationLibrary>, approved: Set<String>? = null) {
            val first = banks.first()
            val sources = sortedMapOf<String, List<Take>>()
            val payloads = mutableMapOf<String, Pair<NavigationLibrary, Take>>()
            for (bank in banks) {
                require(bank.identity == first.identity && bank.compressed == first.compressed)
                require(bank.file.canonicalFile != destination.canonicalFile)
                for ((source, all) in bank.index) {
                    val rows = if (approved == null) all else all.filter { it.sha256 in approved }
                    if (rows.isEmpty()) continue
                    require(sources.put(source, rows) == null) { "Duplicate instruction" }
                    for (take in rows) payloads.putIfAbsent(take.sha256, bank to take)
                }
            }
            require(approved == null || payloads.keys == approved) { "An approved recording is missing" }
            writeLayout(destination, first.identity, layout(first.identity, sources, first.compressed, first.settings)) { hash, out ->
                val (bank, take) = payloads.getValue(hash)
                RandomAccessFile(bank.file, "r").use { out.write(bank.payload(it, take)) }
            }
        }

        /**
         * Offline only. Split a verified pack by take rank. The first module covers every
         * instruction and each later one only adds takes, so any leading run is a usable library.
         */
        fun layers(bank: NavigationLibrary, directory: File): List<File> {
            val ranked = bank.index.toSortedMap().mapValues { (_, rows) ->
                rows.sortedWith(compareBy({ it.wording.style }, { it.number }))
            }
            return List(Edition.entries.size) { rank ->
                ranked.mapValues { (_, rows) ->
                    // The last module holds everything beyond the third take.
                    if (rank < Edition.entries.lastIndex) rows.drop(rank).take(1) else rows.drop(rank)
                }.filterValues { it.isNotEmpty() }
            }.filter { it.isNotEmpty() }.mapIndexed { i, groups ->
                val lookup = groups.values.flatten().associateBy { it.sha256 }
                File(directory, "module-${i + 1}.anv").also { target ->
                    writeLayout(target, bank.identity, layout(bank.identity, groups, bank.compressed, bank.settings)) { hash, out ->
                        RandomAccessFile(bank.file, "r").use { out.write(bank.payload(it, lookup.getValue(hash))) }
                    }
                }
            }
        }

        /**
         * Rebuild one pack from modules of the same voice. A module kept only as an index takes
         * its audio from [donor], the installed pack. Every payload digest is checked again.
         */
        fun assemble(destination: File, modules: List<NavigationLibrary>, donor: NavigationLibrary? = null): NavigationLibrary {
            val first = modules.first()
            val sources = sortedMapOf<String, List<Take>>()
            val payloads = mutableMapOf<String, Pair<NavigationLibrary, Take>>()
            for (bank in listOfNotNull(donor) + modules) {
                if (!bank.hasAudio) continue
                for (rows in bank.index.values) for (take in rows) payloads.putIfAbsent(take.sha256, bank to take)
            }
            for (module in modules) {
                require(module.identity == first.identity && module.compressed == first.compressed) { "Mixed voice modules" }
                for ((source, rows) in module.index) {
                    val merged = (sources[source].orEmpty() + rows).distinctBy { it.sha256 }
                        .sortedWith(compareBy({ it.wording.style }, { it.number }))
                    require(merged.distinctBy { it.wording.style to it.number }.size == merged.size) { "Conflicting take" }
                    sources[source] = merged
                }
            }
            writeLayout(destination, first.identity, layout(first.identity, sources, first.compressed, first.settings)) { hash, out ->
                val (bank, take) = requireNotNull(payloads[hash]) { "Missing module audio" }
                RandomAccessFile(bank.file, "r").use { out.write(bank.payload(it, take)) }
            }
            return open(destination, first.identity)
        }

        /**
         * Offline only. [bank] holds sentences that were recorded as instructions of their own. File each one under
         * the instructions in [uses] that it rewords, without touching the audio.
         */
        fun reword(destination: File, bank: NavigationLibrary, uses: Map<String, List<String>>) {
            val sources = sortedMapOf<String, List<Take>>()
            for ((sentence, takes) in bank.index) for (source in requireNotNull(uses[sentence]) { "Unused sentence" }) {
                val wording = requireNotNull(NavigationVariations.forText(source).find { it.text == sentence && it.style != NavigationVariations.Style.ORIGINAL }) {
                    "Wording does not match the source instruction"
                }
                sources[source] = sources[source].orEmpty() + takes.map { it.copy(wording = wording) }
            }
            val payloads = bank.index.values.flatten().associateBy { it.sha256 }
            writeLayout(destination, bank.identity, layout(bank.identity, sources, bank.compressed, bank.settings)) { hash, out ->
                RandomAccessFile(bank.file, "r").use { out.write(bank.payload(it, payloads.getValue(hash))) }
            }
        }

        /** Copy only the verified index. It describes a module after its audio joined a larger pack. */
        fun saveIndex(module: File, destination: File) {
            val header = module.inputStream().buffered().use { input ->
                val data = DataInputStream(input)
                val magic = data.readInt()
                val size = data.readInt()
                require((magic == MAGIC || magic == OPUS_MAGIC) && size in 1..INDEX_LIMIT)
                ByteArrayOutputStream().also { copy ->
                    DataOutputStream(copy).run { writeInt(magic); writeInt(size) }
                    copy.write(ByteArray(32 + size).also(data::readFully))
                }.toByteArray()
            }
            val stage = File(destination.parentFile, destination.name + ".new")
            stage.writeBytes(header)
            openIndex(stage)
            publish(stage, destination)
        }

        fun openIndex(file: File): NavigationLibrary = file.inputStream().buffered().use { parseIndex(file, null, it) }

        /** The identity inside a pack. Used for voices installed without a local reference profile. */
        fun identity(source: InputStream): Identity = parseIndex(File("."), null, source).identity

        /** Open a pack without a local profile. The caller decides whether its identity is acceptable. */
        fun openAny(file: File): NavigationLibrary = open(file, file.inputStream().buffered().use(::identity))

        /** Reads 40 bytes. The digest is checked against the index whenever the pack is opened. */
        fun fingerprint(file: File): String? = runCatching {
            DataInputStream(file.inputStream()).use { input ->
                val magic = input.readInt()
                require(magic == MAGIC || magic == OPUS_MAGIC)
                input.readInt()
                ByteArray(32).also(input::readFully).lowercaseHex()
            }
        }.getOrNull()

        private fun writeLayout(destination: File, identity: Identity, layout: Layout,
                                emit: (String, DataOutputStream) -> Unit) {
            val directory = destination.absoluteFile.parentFile!!
            directory.mkdirs()
            val stage = File.createTempFile(".bank-", ".part", directory)
            try {
                DataOutputStream(stage.outputStream().buffered()).use { out ->
                    out.write(layout.header)
                    for (hash in layout.offsets.keys) emit(hash, out)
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

        fun choices(expected: Identity?, source: InputStream): List<Option> =
            parseIndex(File("."), expected, source).options()

        /** Reject malformed or oversized inputs before copying their payload. Never buffer a bank. */
        fun stage(file: File, expected: Identity, source: InputStream, available: Long,
                  choice: Option? = null): NavigationLibrary {
            if (choice != null && choice.edition != Edition.FULL) {
                val original = parseIndex(file, expected, source)
                require(original.fingerprint == choice.originalFingerprint) { "Pack changed. Choose the file again." }
                return original.stageReduced(source, choice, available)
            }
            val library = DataOutputStream(file.outputStream().buffered()).use { output ->
                val parsed = parseIndex(file, expected, source, output)
                require(choice == null || choice.originalFingerprint == parsed.fingerprint) { "Pack changed. Choose the file again." }
                require(parsed.expectedBytes <= available) {
                    "Pack needs ${parsed.expectedBytes} bytes. Only $available bytes available. Increase the pack limit or free space."
                }
                // DataOutputStream.size() saturates at Int.MAX_VALUE. Here it counts only the bounded header.
                val payload = parsed.expectedBytes - output.size().toLong()
                require(boundedCopy(source, output, payload) == payload) { "Truncated voice library" }
                parsed
            }
            require(file.length() == library.expectedBytes)
            library.verify()
            return library
        }

        private fun parseIndex(file: File, required: Identity?, sourceStream: InputStream,
                               copy: DataOutputStream? = null): NavigationLibrary {
            required?.let(::validate)
            val stream = DataInputStream(sourceStream)
            val magic = stream.readInt()
            require(magic == MAGIC || magic == OPUS_MAGIC)
            val bytes = stream.let { input ->
                val size = input.readInt()
                require(size in 1..INDEX_LIMIT)
                val hash = ByteArray(32).also { input.readFully(it) }
                ByteArray(size).also {
                    input.readFully(it)
                    require(it.voiceDigest().contentEquals(hash)) { "Damaged library index" }
                    copy?.apply { writeInt(magic); writeInt(size); write(hash); write(it) }
                }
            }
            val input = DataInputStream(ByteArrayInputStream(bytes))
            val size = input.readInt()
            require(size in 1..input.available())
            val json = ByteArray(size).also { input.readFully(it) }
            val expected = NavigationPackArchive.identity(JSONObject(json.decodeToString()))
            require(required == null || expected == required) { "Prepared voice or synthesis settings do not match" }
            validate(expected)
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
                val n = input.readInt()
                require(n in 1..NavigationVariations.Style.entries.size * MAX_TAKES)
                total += n
                require(total <= MAX_RECORDINGS)
                val takes = List(n) {
                    val style = input.readUTF()
                    val text = input.readUTF()
                    val wording = requireNotNull(NavigationVariations.find(source, style, text)) {
                        "Wording does not match the source instruction"
                    }
                    val number = input.readInt()
                    val length = input.readInt()
                    require(number in 1..MAX_TAKES && length in 2..expected.sampleRate * 60 && length % 2 == 0)
                    val encoded = if (magic == OPUS_MAGIC) input.readInt().also { require(it in encodedRange) } else 0
                    val hash = ByteArray(32).also { input.readFully(it) }.lowercaseHex()
                    val previous = bySentence.put(text to number, hash)
                    require(previous == null || previous == hash) { "Conflicting take" }
                    val clip = unique.getOrPut(hash) {
                        Take(wording, number, hash, length, offset, encoded).also {
                            offset += if (encoded == 0) length else encoded
                        }
                    }
                    require(clip.wording.text == text && clip.number == number && clip.size == length &&
                        clip.encodedSize == encoded) {
                        "Duplicate audio across distinct sentences or takes"
                    }
                    clip.copy(wording = wording)
                }
                require(takes.distinctBy { it.sha256 }.size == n) { "Duplicate recording" }
                index[source] = takes
            }
            require(input.available() == 0) { "Invalid library index length" }
            return NavigationLibrary(file, expected, index, unique.size, bytes.voiceDigest().lowercaseHex(), offset, json)
        }
    }

    private fun verify() {
        RandomAccessFile(file, "r").use { stream ->
            val seen = HashSet<Long>()
            for (takes in index.values) for (take in takes) if (seen.add(take.offset)) payload(stream, take)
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
    private val decoder: OpusDecoder? = null,
    private val clockMs: () -> Long,
) {
    constructor(bank: NavigationLibrary, clock: () -> Long) : this(bank, null, clock)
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
        val pcm = try { bank.read(take, decoder) } catch (_: Exception) { return null }
        if (clockMs() >= cue.deadline) return null
        delivery.delivered(take)
        return take to pcm
    }
}

/** Data for a private, read-only PCM URI. A token describes an offer, not a playback. */
internal data class LibraryOffer(
    val scope: String, val token: String, val rate: Int, val pcm: ByteArray, val expiresAtMs: Long,
) {
    val bytes: Long get() = pcm.size.toLong()
}

/** Writes serialized by Runtime's worker. Provider reads never queue behind inference. */
internal class NavigationBanks(
    private val root: File,
    private val decoder: OpusDecoder? = null,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    constructor(root: File, clock: () -> Long) : this(root, null, clock)
    /** [varied] counts the instructions that have more than one wording. */
    data class Details(val instructions: Int, val recordings: Int, val compressed: Boolean, val sample: String, val varied: Int)
    /** Screens can inspect any voice. Opening another one through [active] would retire the
     * offers that a navigation client already holds for the selected voice. */
    private fun peek(expected: Identity): NavigationLibrary? =
        synchronized(this) { current?.takeIf { it.identity == expected } }?.takeIf { path(expected.profileId).isFile } ?: donor(expected)

    fun details(expected: Identity): Details? = peek(expected)?.let {
        Details(it.instructions, it.recordings, it.compressed, it.sources.first(), it.varied)
    }
    fun sources(expected: Identity): List<String>? = peek(expected)?.sources
    fun preview(expected: Identity, source: String): ByteArray? {
        val bank = peek(expected) ?: return null
        return bank.candidates(source).firstOrNull()?.let { bank.read(it, decoder) }
    }

    /** One instruction as the current level says it. Each [turn] is the next of its wordings. */
    fun example(expected: Identity, turn: Int): Pair<String, ByteArray>? {
        val bank = peek(expected) ?: return null
        val source = bank.sources.maxWith(compareBy({ s -> bank.candidates(s).distinctBy { it.wording.text }.size }, { -it.length }))
        val texts = variety.texts(bank.candidates(source))
        val text = texts[turn.mod(texts.size)]
        return text to bank.read(bank.candidates(source).first { it.wording.text == text }, decoder)
    }
    private class Ticket(val source: String, val take: NavigationLibrary.Take, var expires: Long) {
        var verified = false
    }
    private val offers = linkedMapOf<String, Ticket>()
    private companion object { const val TICKET_MS = 600_000L }
    private var current: NavigationLibrary? = null
    private var delivery = KaorukoDelivery()

    /** Clients drop what they prepared when the playback scope changes, so a new level is heard with the next instruction. */
    @get:Synchronized
    var variety = NavigationVariations.Variety.RICH
        @Synchronized set(value) {
            if (field == value) return
            field = value
            offers.clear()
        }

    private fun path(id: String): File {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
        return File(root, "$id.anv")
    }

    fun fingerprint(id: String): String? = NavigationLibrary.fingerprint(path(id))

    fun ids(): List<String> = root.listFiles().orEmpty().filter { it.extension == "anv" }.map { it.nameWithoutExtension }

    /** The installed pack as a source of audio for a resize or an update. Null if missing or damaged. */
    fun donor(expected: Identity): NavigationLibrary? = runCatching {
        NavigationLibrary.open(path(expected.profileId), expected)
    }.getOrNull()

    fun bytes(id: String? = null): Long = if (id != null) path(id).length() else
        root.listFiles().orEmpty().filter { it.extension == "anv" }.sumOf { it.length() }

    /** Run on the single import worker before its first job, never on a playback thread.
     * Only the app's private bank directory is owned here. A staged file is never active. */
    fun discardInterruptedImports() {
        val stage = Regex("""\.bank--?[0-9]{1,20}\.part""")
        for (file in root.listFiles().orEmpty()) {
            if (stage.matches(file.name) && file.isFile) file.delete()
        }
    }

    @Synchronized fun clear(id: String? = null) {
        offers.clear()
        current = null
        delivery = KaorukoDelivery()
        val files = if (id != null) listOf(path(id)) else root.listFiles().orEmpty().filter { it.extension == "anv" }
        for (file in files) check(!file.exists() || file.delete()) { "Could not remove voice pack" }
    }

    fun install(input: InputStream, expected: Identity, budget: Long = Long.MAX_VALUE,
                choice: NavigationLibrary.Option? = null): Int {
        val target = path(expected.profileId)
        root.mkdirs()
        require(budget > 0)
        val available = minOf(budget - (bytes() - target.length()), preparedSpace(root))
        require(available > 0) { "Increase the pack storage limit or free space first" }
        val stage = File.createTempFile(".bank-", ".part", root)
        try {
            val bank = NavigationLibrary.stage(stage, expected, input, available, choice)
            activate(bank, stage) {}
            return bank.recordings
        } finally {
            stage.delete()
        }
    }

    /** Publish a complete pack that was assembled and verified in private storage. */
    fun adopt(stage: File, expected: Identity, budget: Long, committed: () -> Unit) {
        val target = path(expected.profileId)
        root.mkdirs()
        val bank = NavigationLibrary.open(stage, expected)
        require(stage.length() <= budget - (bytes() - target.length())) { "Increase the pack storage limit or free space first" }
        activate(bank, stage, committed)
    }

    /**
     * Add new PCM recordings to the installed pack, or start a new one. Installed takes always stay.
     * A compressed pack becomes PCM, because one pack holds a single audio format.
     */
    fun extend(expected: Identity, added: List<NavigationLibrary.Recording>, budget: Long, committed: () -> Unit): Details {
        val previous = donor(expected)
        require(previous != null || !path(expected.profileId).exists()) {
            "The installed pack doesn’t match this voice. Remove it first." }
        require(added.isNotEmpty() && added.all { it.opus == null }) { "Expected new PCM recordings" }
        val known = previous?.sources.orEmpty().toSet()
        require(added.none { it.source in known }) { "This instruction is already installed" }
        val kept = previous?.sources.orEmpty().flatMap { source -> requireNotNull(previous).candidates(source).map { source to it } }
        val old = kept.distinctBy { it.second.sha256 }.sumOf { it.second.size.toLong() }
        val size = old + added.sumOf { it.pcm.length() }
        root.mkdirs()
        // The unpacked takes, the new pack and the current pack exist side by side for a moment.
        require(size + old <= preparedSpace(root)) { "Not enough free space on this phone" }
        require(size <= budget - (bytes() - bytes(expected.profileId))) { "Increase the pack storage limit or free space first" }
        val temporary = mutableListOf<File>()
        try {
            val copies = mutableMapOf<String, File>()
            val rows = kept.map { (source, take) ->
                val pcm = copies.getOrPut(take.sha256) {
                    File.createTempFile(".bank-", ".part", root).also {
                        temporary.add(it)
                        it.writeBytes(requireNotNull(previous).read(take, decoder))
                    }
                }
                NavigationLibrary.Recording(source, take.wording, take.number, pcm)
            }
            val stage = File.createTempFile(".bank-", ".part", root).also(temporary::add)
            NavigationLibrary.write(stage, expected, rows + added)
            adopt(stage, expected, budget, committed)
            return requireNotNull(details(expected))
        } finally { temporary.forEach { it.delete() } }
    }

    private fun activate(bank: NavigationLibrary, stage: File, committed: () -> Unit) {
        // Exercise the platform decoder before replacing a usable pack.
        if (bank.compressed) bank.read(bank.candidates(bank.sources.first()).first(), decoder)
        val target = path(bank.identity.profileId)
        synchronized(this) {
            publish(stage, target)
            current = bank.publishedAt(target)
            offers.clear()
            delivery = KaorukoDelivery()
            committed()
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

    @Synchronized fun playbackScope(expected: Identity): String? = try {
        active(expected)?.let { "${it.playbackScope}:${variety.name}" }
    } catch (_: Exception) { null }

    /** In-memory hints only. The UI must never open a large index on the main thread. */
    @Synchronized fun indexed(source: String, expected: Identity): Boolean =
        current?.takeIf { it.identity == expected }?.candidates(source)?.isNotEmpty() == true

    /** Preparation probes must not issue or evict playback tickets. */
    @Synchronized fun hasVerified(source: String, expected: Identity): Boolean {
        return try {
            val bank = active(expected) ?: return false
            val take = bank.candidates(source).firstOrNull() ?: return false
            bank.read(take, decoder)
            true
        } catch (_: Exception) { false }
    }

    /** Reserve only metadata. Reads and cold Opus decodes must not block misses or acknowledgements. */
    fun prefetch(source: String, expected: Identity, scope: String, requiredToken: String? = null): LibraryOffer? {
        val bank: NavigationLibrary
        val ticket: Ticket
        val token: String
        synchronized(this) {
            if (scope(expected) != scope) return null
            bank = current ?: return null
            val choices = bank.candidates(source)
            if (choices.isEmpty()) return null
            val now = nowMs()
            offers.entries.removeAll { it.value.expires <= now }
            val previous = offers.entries.firstOrNull { it.value.source == source }
            // Opening an existing URI can only read its verified offer. A stale URI must
            // never mint a fresh ticket, evict another cue or cause a speculative decode.
            if (requiredToken != null &&
                (previous == null || previous.key != requiredToken || !previous.value.verified)) return null
            if (previous != null) {
                token = previous.key
                ticket = previous.value
                // Maps still wants it. Without this, everything prepared on a long leg ends at the same moment.
                if (requiredToken == null) ticket.expires = now + TICKET_MS
            } else {
                token = java.util.UUID.randomUUID().toString()
                ticket = Ticket(source, delivery.choose(choices, NavigationVariations.context(source), variety,
                    offers.values.map { it.take }), now + TICKET_MS)
                // Metadata only. Plan (32), lookahead (48), departures (30) and the turns of the last ten minutes.
                if (offers.size >= 512) offers.remove(offers.keys.first())
                offers[token] = ticket
            }
        }
        val pcm = try { bank.read(ticket.take, decoder) } catch (_: Exception) {
            synchronized(this) { if (!ticket.verified) offers.remove(token, ticket) }
            return null
        }
        synchronized(this) {
            // A replacement may have the same fingerprint. Never revive its old tickets.
            if (current !== bank || offers[token] !== ticket || ticket.expires <= nowMs() ||
                !path(expected.profileId).isFile()) return null
            ticket.verified = true
            return LibraryOffer(scope, token, expected.sampleRate, pcm, ticket.expires)
        }
    }

    /** Only the player can acknowledge an offer. A stale or incorrect callback cannot rotate speech. */
    @Synchronized fun played(source: String, expected: Identity, scope: String, token: String): Boolean {
        val bank = current ?: return false
        if (bank.identity != expected || bank.fingerprint != scope || !path(expected.profileId).isFile) return false
        val ticket = offers[token] ?: return false
        if (!ticket.verified || ticket.source != source || ticket.expires <= nowMs()) return false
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
        val take = delivery.choose(candidates, NavigationVariations.context(source), variety)
        val pcm = bank.read(take, decoder)
        if (stopped()) return null
        offers.entries.removeAll { it.value.source == source }
        delivery.delivered(take)
        return take.wording.text to pcm
    }
}
