package dev.animetts.tts

import dev.animetts.storage.publish
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/**
 * Portable, identity-bound whole-utterance prepared audio. Nothing becomes a cache entry unless the
 * active voice, model, synthesis configuration and checksums all match.
 */
internal object NavigationPackArchive {
    const val FORMAT = "anitts-prepared-pack-v1"
    const val MAX_CLIPS = 600
    const val MAX_TEXT_LENGTH = 4000
    const val MAX_CLIP_SECONDS = 30
    const val MAX_MANIFEST_BYTES = 2L * 1024 * 1024
    const val MAX_ENTRY_BYTES = 16L * 1024 * 1024
    const val MAX_ARCHIVE_BYTES = 192L * 1024 * 1024

    private val profileName = Regex("[a-zA-Z0-9_-]{1,128}")
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val languagePattern = Regex("[a-z]{2,3}(?:-[A-Za-z0-9]{2,8})*")
    private val clipFilePattern = Regex("clips/[A-Za-z0-9][A-Za-z0-9._-]{0,100}[.]wav")
    private val identityKeys = setOf(
        "profileId", "audioHash", "transcript", "backend", "modelRevision", "synthesisConfig",
        "language", "speed", "pitch", "sampleRate", "temperature", "topP", "profileSettings",
    )
    private val clipKeys = setOf("text", "file", "sha256", "pcmSha256", "bytes", "audioMs")

    data class Identity(
        val profileId: String,
        val audioHash: String,
        val transcript: String,
        val backend: String,
        val modelRevision: String,
        val synthesisConfig: String,
        val language: String,
        val speed: Int,
        val pitch: Int,
        val sampleRate: Int,
        val temperature: Float,
        val topP: Float,
        val profileSettings: String,
    ) {
        init {
            require(profileName.matches(profileId)) { "Invalid profile identity" }
            require(hashPattern.matches(audioHash)) { "Invalid reference audio hash" }
            require(transcript.isNotBlank() && transcript.length <= 100_000 && '\u0000' !in transcript) {
                "Invalid reference transcript"
            }
            require(backend.isNotBlank() && backend.length <= 64) { "Invalid backend identity" }
            require(modelRevision.isNotBlank() && modelRevision.length <= 256) { "Invalid model revision" }
            require(synthesisConfig.isNotBlank() && synthesisConfig.length <= 512) { "Invalid synthesis configuration" }
            require(languagePattern.matches(language)) { "Invalid language identity" }
            require(speed in 25..400) { "Invalid speech speed" }
            require(pitch in 25..400) { "Invalid pitch" }
            require(sampleRate in 8_000..192_000) { "Invalid sample rate" }
            require(temperature.isFinite() && temperature > 0f && temperature < 2f) { "Invalid temperature" }
            require(topP.isFinite() && topP > 0f && topP <= 1f) { "Invalid top-p" }
            require(profileSettings.isNotBlank() && profileSettings.length <= 65_536) { "Invalid profile settings" }
            runCatching { JSONObject(profileSettings) }.getOrElse { throw IllegalArgumentException("Profile settings are not JSON", it) }
        }

        fun json(): JSONObject = JSONObject()
            .put("profileId", profileId)
            .put("audioHash", audioHash)
            .put("transcript", transcript)
            .put("backend", backend)
            .put("modelRevision", modelRevision)
            .put("synthesisConfig", synthesisConfig)
            .put("language", language)
            .put("speed", speed)
            .put("pitch", pitch)
            .put("sampleRate", sampleRate)
            .put("temperature", temperature.toDouble())
            .put("topP", topP.toDouble())
            .put("profileSettings", profileSettings)
    }

    data class Clip(
        val text: String,
        val file: String,
        val sha256: String,
        val pcmSha256: String,
        val bytes: Int,
        val audioMs: Double,
    )

    data class Imported(val text: String, val pcm: ByteArray)

    fun write(output: OutputStream, identity: Identity, clips: List<Pair<String, ByteArray>>): Int {
        require(clips.size in 1..MAX_CLIPS) { "Choose 1-$MAX_CLIPS prepared phrases" }
        val seen = mutableSetOf<String>()
        var total = 0L
        val prepared = clips.mapIndexed { index, (text, pcm) ->
            validateText(text)
            require(seen.add(text)) { "Duplicate prepared phrase" }
            require(pcm.isNotEmpty() && pcm.size % 2 == 0) { "Prepared PCM is empty or malformed" }
            require(pcm.size <= identity.sampleRate * 2L * MAX_CLIP_SECONDS) { "Prepared phrase exceeds 30 seconds" }
            require(hasSignal(pcm)) { "Prepared phrase is silent" }
            total += pcm.size
            require(total <= MAX_ARCHIVE_BYTES) { "Prepared audio archive is too large" }
            val wave = pcm16Wave(pcm, identity.sampleRate)
            Clip(
                text = text,
                file = String.format(Locale.ROOT, "clips/%04d.wav", index + 1),
                sha256 = sha256(wave),
                pcmSha256 = sha256(pcm),
                bytes = wave.size,
                audioMs = pcm.size * 500.0 / identity.sampleRate,
            ) to wave
        }
        val manifest = JSONObject()
            .put("format", FORMAT)
            .put("identity", identity.json())
            .put("clips", JSONArray().also { rows ->
                for ((clip, _) in prepared) rows.put(clipJson(clip))
            })

        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for ((clip, wave) in prepared) {
                zip.putNextEntry(ZipEntry(clip.file))
                zip.write(wave)
                zip.closeEntry()
            }
        }
        return prepared.size
    }

    fun materialize(
        input: InputStream,
        expected: Identity,
        maxTotalPcmBytes: Long,
        publishFile: (File, File) -> Unit = ::publish,
        destinationFor: (String) -> File,
    ): Int {
        require(maxTotalPcmBytes > 0) { "Prepared audio storage limit is empty" }
        val imported = read(input, expected)
        val total = imported.sumOf { it.pcm.size.toLong() }
        require(total <= maxTotalPcmBytes) { "Imported audio exceeds the prepared navigation storage limit" }
        val targets = imported.map { item -> item to destinationFor(item.text).canonicalFile }
        require(targets.map { it.second }.distinct().size == targets.size) { "Imported phrases map to the same cache entry" }
        for ((_, target) in targets) {
            require(!target.isDirectory) { "Prepared cache target is a directory" }
            val parent = target.parentFile ?: throw IllegalArgumentException("Prepared cache target has no parent")
            require(parent.isDirectory || parent.mkdirs()) { "Cannot create prepared cache directory" }
        }

        val staged = ArrayList<Pair<File, File>>()
        val backups = LinkedHashMap<File, File>()
        val published = ArrayList<File>()
        try {
            for ((item, target) in targets) {
                val temp = File.createTempFile(".prepared-import-", ".part", target.parentFile)
                FileOutputStream(temp).use { output ->
                    output.write(item.pcm)
                    output.flush()
                    output.fd.sync()
                }
                staged += temp to target
            }
            for ((temp, target) in staged) {
                if (target.exists()) {
                    val backup = File(target.parentFile, ".prepared-backup-" + UUID.randomUUID())
                    Files.copy(target.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    backups[target] = backup
                }
                publishFile(temp, target)
                published += target
                temp.delete()
            }
            backups.values.forEach(File::delete)
            return imported.size
        } catch (error: Exception) {
            for (target in published.asReversed()) {
                val backup = backups[target]
                runCatching {
                    if (backup != null && backup.isFile) publish(backup, target) else target.delete()
                }
            }
            throw error
        } finally {
            staged.forEach { (temp, _) -> temp.delete() }
            backups.values.forEach(File::delete)
        }
    }

    fun read(input: InputStream, expected: Identity): List<Imported> {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(BufferedInputStream(input)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory) { "Prepared archive contains a directory entry" }
                val name = entry.name
                require(name == "manifest.json" || clipFilePattern.matches(name)) {
                    "Unexpected prepared archive entry"
                }
                require(name !in entries) { "Duplicate prepared archive entry" }
                val limit = if (name == "manifest.json") MAX_MANIFEST_BYTES else MAX_ENTRY_BYTES
                val data = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var size = 0L
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    size += count
                    total += count
                    require(size <= limit) { "Prepared archive entry is too large" }
                    require(total <= MAX_ARCHIVE_BYTES) { "Prepared archive is too large" }
                    data.write(buffer, 0, count)
                }
                entries[name] = data.toByteArray()
                zip.closeEntry()
            }
        }
        val manifestBytes = requireNotNull(entries["manifest.json"]) { "Prepared archive has no manifest" }
        val manifest = try { JSONObject(manifestBytes.toString(Charsets.UTF_8)) } catch (error: JSONException) {
            throw IllegalArgumentException("Prepared manifest is not valid JSON", error)
        }
        require(keysOf(manifest) == setOf("format", "identity", "clips")) { "Unexpected prepared manifest fields" }
        require(manifest.optString("format") == FORMAT) { "Unsupported prepared archive format" }
        val actual = identity(requireObject(manifest, "identity"))
        requireSameIdentity(expected, actual)
        val rows = manifest.optJSONArray("clips") ?: throw IllegalArgumentException("Prepared manifest has no clips")
        require(rows.length() in 1..MAX_CLIPS) { "Choose 1-$MAX_CLIPS prepared phrases" }
        val clips = List(rows.length()) { index ->
            val row = rows.optJSONObject(index) ?: throw IllegalArgumentException("Invalid prepared clip row")
            require(keysOf(row) == clipKeys) { "Unexpected prepared clip fields" }
            val text = row.optString("text")
            validateText(text)
            val file = row.optString("file")
            require(clipFilePattern.matches(file)) { "Unsafe prepared clip path" }
            val digest = row.optString("sha256")
            val pcmDigest = row.optString("pcmSha256")
            require(hashPattern.matches(digest) && hashPattern.matches(pcmDigest)) { "Invalid prepared clip checksum" }
            val bytes = row.optInt("bytes", -1)
            require(bytes > 44) { "Invalid prepared clip byte count" }
            val audioMs = row.optDouble("audioMs", Double.NaN)
            require(audioMs.isFinite() && audioMs >= 0.0) { "Invalid prepared clip duration" }
            val wave = requireNotNull(entries[file] ?: throw IllegalArgumentException("Prepared clip is missing"))
            require(wave.size == bytes) { "Prepared clip byte count mismatch" }
            require(sha256(wave) == digest) { "Prepared clip checksum mismatch" }
            val pcm = parseWave(wave, expected.sampleRate)
            require(sha256(pcm) == pcmDigest) { "Prepared PCM checksum mismatch" }
            val actualMs = pcm.size * 500.0 / expected.sampleRate
            require(abs(actualMs - audioMs) <= 0.01) { "Prepared clip duration mismatch" }
            Clip(text, file, digest, pcmDigest, bytes, audioMs) to Imported(text, pcm)
        }
        require(entries.keys == setOf("manifest.json") + clips.map { it.first.file }.toSet()) {
            "Prepared archive contains unreferenced files"
        }
        require(clips.map { it.first.text }.toSet().size == clips.size) { "Duplicate prepared phrase" }
        return clips.map { it.second }
    }

    internal fun identity(json: JSONObject): Identity {
        require(keysOf(json) == identityKeys) { "Unexpected prepared identity fields" }
        fun string(name: String) = json.optString(name).takeIf(String::isNotEmpty)
            ?: throw IllegalArgumentException("Missing prepared identity field: $name")
        return try {
            Identity(
                profileId = string("profileId"),
                audioHash = string("audioHash"),
                transcript = string("transcript"),
                backend = string("backend"),
                modelRevision = string("modelRevision"),
                synthesisConfig = string("synthesisConfig"),
                language = string("language"),
                speed = json.getInt("speed"),
                pitch = json.getInt("pitch"),
                sampleRate = json.getInt("sampleRate"),
                temperature = json.getDouble("temperature").toFloat(),
                topP = json.getDouble("topP").toFloat(),
                profileSettings = string("profileSettings"),
            )
        } catch (error: JSONException) {
            throw IllegalArgumentException("Malformed prepared identity", error)
        }
    }

    private fun requireSameIdentity(expected: Identity, actual: Identity) {
        require(actual.profileId == expected.profileId) { "Voice profile ID mismatch" }
        require(actual.audioHash == expected.audioHash) { "Reference audio hash mismatch" }
        require(actual.transcript == expected.transcript) { "Reference transcript mismatch" }
        require(actual.backend == expected.backend) { "Backend mismatch" }
        require(actual.modelRevision == expected.modelRevision) { "Model revision mismatch" }
        require(actual.synthesisConfig == expected.synthesisConfig) { "Synthesis configuration mismatch" }
        require(actual.language == expected.language) { "Language mismatch" }
        require(actual.speed == expected.speed) { "Speech speed mismatch" }
        require(actual.pitch == expected.pitch) { "Pitch mismatch" }
        require(actual.sampleRate == expected.sampleRate) { "Sample rate mismatch" }
        require(java.lang.Float.compare(actual.temperature, expected.temperature) == 0) { "Temperature mismatch" }
        require(java.lang.Float.compare(actual.topP, expected.topP) == 0) { "Top-p mismatch" }
        require(actual.profileSettings == expected.profileSettings) { "Profile settings mismatch" }
    }

    private fun clipJson(clip: Clip) = JSONObject()
        .put("text", clip.text)
        .put("file", clip.file)
        .put("sha256", clip.sha256)
        .put("pcmSha256", clip.pcmSha256)
        .put("bytes", clip.bytes)
        .put("audioMs", clip.audioMs)

    private fun requireObject(parent: JSONObject, key: String): JSONObject =
        parent.optJSONObject(key) ?: throw IllegalArgumentException("Missing prepared field: $key")

    private fun keysOf(json: JSONObject): Set<String> =
        json.keys().asSequence().toSet()

    internal fun validateText(text: String) {
        require(text.isNotBlank() && text.length <= MAX_TEXT_LENGTH) { "Invalid prepared phrase text" }
        require(text.none { it == '\u0000' || it == '\r' || it == '\n' }) { "Prepared phrase contains control characters" }
    }

    internal fun parseWave(wave: ByteArray, expectedRate: Int): ByteArray {
        require(wave.size >= 44 && ascii(wave, 0) == "RIFF" && ascii(wave, 8) == "WAVE") { "Invalid prepared WAV header" }
        require(uint32(wave, 4) == wave.size.toLong() - 8L) { "Prepared WAV length mismatch" }
        var offset = 12
        var fmt = false
        var pcm: ByteArray? = null
        while (offset < wave.size) {
            require(offset + 8 <= wave.size) { "Truncated prepared WAV chunk" }
            val tag = ascii(wave, offset)
            val sizeLong = uint32(wave, offset + 4)
            require(sizeLong <= wave.size - offset - 8) { "Prepared WAV chunk exceeds file" }
            val size = sizeLong.toInt()
            val body = offset + 8
            when (tag) {
                "fmt " -> {
                    require(!fmt && pcm == null && size >= 16) { "Invalid prepared WAV format chunk" }
                    require(uint16(wave, body) == 1 && uint16(wave, body + 2) == 1) { "Prepared WAV must be mono PCM16" }
                    require(uint32(wave, body + 4) == expectedRate.toLong()) { "Prepared WAV sample rate mismatch" }
                    require(uint32(wave, body + 8) == expectedRate * 2L && uint16(wave, body + 12) == 2 &&
                        uint16(wave, body + 14) == 16) { "Prepared WAV byte format mismatch" }
                    fmt = true
                }
                "data" -> {
                    require(fmt && pcm == null) { "Invalid prepared WAV data chunk" }
                    require(size > 0 && size % 2 == 0 && size <= expectedRate * 2L * MAX_CLIP_SECONDS) {
                        "Prepared WAV data is empty, malformed or too long"
                    }
                    val data = wave.copyOfRange(body, body + size)
                    require(hasSignal(data)) { "Prepared WAV audio is silent" }
                    pcm = data
                }
            }
            offset = body + size + (size and 1)
        }
        require(offset == wave.size && fmt && pcm != null) { "Prepared WAV is incomplete" }
        return pcm
    }

    private fun hasSignal(pcm: ByteArray): Boolean {
        for (index in 0 until pcm.size step 2) {
            if (pcm[index].toInt() != 0 || pcm[index + 1].toInt() != 0) return true
        }
        return false
    }

    internal fun pcm16Wave(pcm: ByteArray, rate: Int): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size + 36)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(rate)
            putInt(rate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()
        return header + pcm
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun ascii(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.US_ASCII)

    private fun uint16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

    private fun uint32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)
}
