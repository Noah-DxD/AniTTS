package dev.animetts.tts

import dev.animetts.storage.publish
import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32

/** Persistent, app-local PCM16 mono clips. Prepared audio and learned audio have independent budgets. */
internal class NavigationClipStore(
    private val root: File,
    private val now: () -> Long = System::currentTimeMillis
) {
    data class Identity(
        val profileId: String,
        val referenceId: String,
        val engine: String,
        val modelRevision: String,
        val synthesisConfig: String,
        val language: String,
        val speed: Int,
        val pitch: Int,
        val sampleRate: Int,
        val settings: String
    ) {
        init {
            require(profileName.matches(profileId))
            require(referenceId.isNotBlank() && engine.isNotBlank() && modelRevision.isNotBlank())
            require(synthesisConfig.isNotBlank() && language.isNotBlank() && speed > 0 && pitch > 0)
            require(sampleRate in 8_000..192_000)
        }
    }

    data class Key(val identity: Identity, val text: String, val context: String) {
        init {
            require(text.isNotBlank() && context.isNotBlank())
        }
    }

    enum class Kind(val prefix: String) {
        PREPARED("prepared"), LEARNED("learned")
    }

    data class Entry(
        val key: Key,
        val kind: Kind,
        val category: String,
        val label: String,
        val bytes: Long,
        val lastUsed: Long,
        val reviewed: Boolean,
        val checksum: Int
    )

    data class Stats(val preparedCount: Int, val preparedBytes: Long, val learnedCount: Int, val learnedBytes: Long)

    private data class Header(
        val key: Key, val label: String, val category: String, val length: Int, val crc: Int, val reviewed: Boolean
    )

    private val keys = AudioCache(root)

    init {
        for (dir in folders(null)) {
            dir.listFiles()?.filter { it.name.startsWith("clip-") && it.name.endsWith(".part") }
                ?.forEach(File::delete)
        }
    }

    @Synchronized
    fun read(key: Key, requireReviewed: Boolean = false): ByteArray? {
        for (kind in Kind.entries) {
            val file = path(key, kind)
            val pcm = readPcm(file, key, requireReviewed) ?: continue
            file.setLastModified(now())
            return pcm
        }
        return null
    }

    @Synchronized
    fun contains(key: Key, kind: Kind): Boolean = readPcm(path(key, kind), key) != null

    /** A full, validated clip is the unit of publication. Cancellation discards staged data. */
    @Synchronized
    fun put(
        key: Key, kind: Kind, pcm: ByteArray, limit: Long, category: String = "speech", label: String = key.text,
        cancelled: () -> Boolean = { false }
    ): Boolean = writeClip(key, kind, pcm, limit, category, label, false, cancelled)

    private fun writeClip(
        key: Key, kind: Kind, pcm: ByteArray, limit: Long, category: String, label: String,
        reviewed: Boolean, cancelled: () -> Boolean
    ): Boolean {
        require(category.isNotBlank() && label.isNotBlank())
        if (cancelled() || pcm.isEmpty() || pcm.size % 2 != 0 || pcm.size > MAX_CLIP_BYTES) return false
        val metadata = encode(key, category, label, reviewed)
        if (metadata.size > MAX_METADATA_BYTES) return false
        val bytes = HEADER_BYTES.toLong() + metadata.size + pcm.size
        if (bytes > limit) return false
        val target = path(key, kind)
        if (kind == Kind.PREPARED && files(kind, null).sumOf(File::length) - target.length() + bytes > limit) return false
        val dir = checkNotNull(target.parentFile)
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val crc = CRC32().apply { update(pcm) }.value.toInt()
        return try {
            val part = File.createTempFile("clip-", ".part", dir)
            try {
                FileOutputStream(part).use { output ->
                    val data = DataOutputStream(output.buffered())
                    data.writeInt(MAGIC)
                    data.writeInt(VERSION)
                    data.writeInt(metadata.size)
                    data.writeInt(pcm.size)
                    data.writeInt(crc)
                    data.write(metadata)
                    data.write(pcm)
                    data.flush()
                    output.fd.sync()
                }
                if (cancelled()) return false
                publish(part, target)
                target.setLastModified(now())
                if (kind == Kind.LEARNED) trimLearned(limit, target)
                true
            } finally {
                part.delete()
            }
        } catch (_: IOException) {
            false
        }
    }

    @Synchronized
    fun entries(profileId: String? = null, kind: Kind? = null): List<Entry> =
        (kind?.let(::listOf) ?: Kind.entries).flatMap { source ->
            files(source, profileId).mapNotNull { file ->
                val header = inspect(file) ?: return@mapNotNull null
                if (file != path(header.key, source)) return@mapNotNull null
                Entry(header.key, source, header.category, header.label, file.length(), file.lastModified(),
                    header.reviewed, header.crc)
            }
        }.sortedByDescending(Entry::lastUsed)

    @Synchronized
    fun stats(profileId: String? = null): Stats {
        val prepared = files(Kind.PREPARED, profileId)
        val learned = files(Kind.LEARNED, profileId)
        return Stats(prepared.size, prepared.sumOf(File::length), learned.size, learned.sumOf(File::length))
    }

    @Synchronized
    fun remove(entry: Entry): Boolean = path(entry.key, entry.kind).delete()

    @Synchronized
    fun readEntry(entry: Entry): ByteArray? = readPcm(path(entry.key, entry.kind), entry.key, checksum = entry.checksum)

    @Synchronized
    fun markReviewed(entry: Entry): Boolean {
        val pcm = readEntry(entry) ?: return false
        return writeClip(entry.key, entry.kind, pcm, Long.MAX_VALUE, entry.category, entry.label, true, { false })
    }

    @Synchronized
    fun clear(kind: Kind? = null, profileId: String? = null, category: String? = null): Int {
        if (category != null) return entries(profileId, kind).count { it.category == category && remove(it) }
        return (kind?.let(::listOf) ?: Kind.entries).sumOf { source -> files(source, profileId).count(File::delete) }
    }

    @Synchronized
    fun trimLearned(limit: Long) = trimLearned(limit, null)

    private fun trimLearned(limit: Long, newest: File?) {
        val stored = files(Kind.LEARNED, null)
        var bytes = stored.sumOf(File::length)
        if (bytes <= limit) return
        for (file in stored.filter { it != newest }.sortedWith(compareBy(File::lastModified, File::getPath))) {
            if (bytes <= limit) return
            val size = file.length()
            if (file.delete()) bytes -= size
        }
    }

    private fun readPcm(file: File, key: Key, requireReviewed: Boolean = false, checksum: Int? = null): ByteArray? {
        if (!file.isFile) return null
        return readFile(file, removeCorrupt = true) { input ->
            val header = readHeader(input, file.length())
            require(header.key == key)
            if ((requireReviewed && !header.reviewed) || (checksum != null && header.crc != checksum)) return@readFile null
            val bytes = ByteArray(header.length)
            input.readFully(bytes)
            require(input.read() == -1)
            require(CRC32().apply { update(bytes) }.value.toInt() == header.crc)
            bytes
        }
    }

    private fun inspect(file: File): Header? = readFile(file) { readHeader(it, file.length()) }

    private fun <T> readFile(file: File, removeCorrupt: Boolean = false, read: (DataInputStream) -> T): T? {
        try {
            return DataInputStream(file.inputStream().buffered()).use(read)
        } catch (_: EOFException) {
            // A complete published clip ends after its declared sample bytes.
        } catch (_: IllegalArgumentException) {
            // A malformed header, mismatched key, or checksum failure invalidates the clip.
        } catch (_: JSONException) {
            // Clip metadata must conform to this format version.
        } catch (_: IOException) {
            return null
        }
        if (removeCorrupt) file.delete()
        return null
    }

    private fun readHeader(input: DataInputStream, length: Long): Header {
        require(input.readInt() == MAGIC && input.readInt() == VERSION)
        val metaSize = input.readInt()
        val pcmSize = input.readInt()
        val crc = input.readInt()
        require(metaSize in 1..MAX_METADATA_BYTES && pcmSize in 2..MAX_CLIP_BYTES && pcmSize % 2 == 0)
        require(length == HEADER_BYTES.toLong() + metaSize + pcmSize)
        val data = ByteArray(metaSize)
        input.readFully(data)
        val meta = JSONObject(data.toString(Charsets.UTF_8))
        require(meta.getString("format") == FORMAT)
        val identity = Identity(
            meta.getString("profileId"), meta.getString("referenceId"), meta.getString("engine"),
            meta.getString("modelRevision"), meta.getString("synthesisConfig"), meta.getString("language"),
            meta.getInt("speed"), meta.getInt("pitch"), meta.getInt("sampleRate"), meta.getString("settings")
        )
        return Header(Key(identity, meta.getString("text"), meta.getString("context")), meta.getString("label"),
            meta.getString("category"), pcmSize, crc, meta.optInt("reviewed", 0) == 1)
    }

    private fun path(key: Key, kind: Kind): File {
        val id = key.identity
        val hash = keys.path(
            id.profileId, FORMAT, id.profileId, id.referenceId, id.engine, id.modelRevision, id.synthesisConfig,
            id.language, id.speed.toString(), id.pitch.toString(), id.sampleRate.toString(), id.settings,
            key.text, key.context
        )
        return File(hash.parentFile, "${kind.prefix}-${hash.nameWithoutExtension}.clip")
    }

    private fun folders(profileId: String?): List<File> = if (profileId == null) {
        root.listFiles().orEmpty().filter { it.isDirectory && profileName.matches(it.name) }
    } else {
        require(profileName.matches(profileId))
        listOf(File(root, profileId))
    }

    private fun files(kind: Kind, profileId: String?): List<File> = folders(profileId).flatMap { dir ->
        dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(kind.prefix + "-") && fileName.matches(it.name) }
    }

    private fun encode(key: Key, category: String, label: String, reviewed: Boolean): ByteArray {
        val id = key.identity
        return JSONObject().put("format", FORMAT).put("profileId", id.profileId)
            .put("referenceId", id.referenceId).put("engine", id.engine).put("modelRevision", id.modelRevision)
            .put("synthesisConfig", id.synthesisConfig).put("language", id.language)
            .put("speed", id.speed).put("pitch", id.pitch).put("sampleRate", id.sampleRate).put("settings", id.settings)
            .put("text", key.text).put("context", key.context).put("category", category).put("label", label)
            .put("reviewed", if (reviewed) 1 else 0)
            .toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        const val MAX_CLIP_BYTES = 8 * 1024 * 1024
        private const val FORMAT = "s16le-mono-v1"
        private const val MAGIC = 0x41564e43
        private const val VERSION = 1
        private const val HEADER_BYTES = 5 * Int.SIZE_BYTES
        private const val MAX_METADATA_BYTES = 64 * 1024
        private val profileName = Regex("[a-zA-Z0-9_-]{1,128}")
        private val fileName = Regex("(prepared|learned)-[0-9a-f]{64}[.]clip")

        fun referenceIdentity(audioHash: String, transcript: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (field in listOf(audioHash, transcript)) {
                val bytes = field.toByteArray(Charsets.UTF_8)
                digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
                digest.update(bytes)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
