package dev.animetts.storage

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import dev.animetts.engine.BackendId
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

data class VoiceProfile(
    val id: String, val name: String, val transcript: String, val audio: File, val image: File?,
    val audioHash: String, val settings: JSONObject, val sourceName: String = audio.name
)

class ProfileStore(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.noBackupFilesDir, "voices").apply { mkdirs() }
    private val prefs = app.getSharedPreferences("active-voice", Context.MODE_PRIVATE)
    private val model = ModelPack(app.assets.open("model-int8.json").bufferedReader().use { it.readText() }).revision

    fun list(): List<VoiceProfile> = root.listFiles().orEmpty().filter {
        it.isDirectory && uuid.matches(it.name)
    }.mapNotNull { runCatching { read(it) }.getOrNull() }.sortedBy { it.name.lowercase() }

    fun active(): VoiceProfile? = prefs.getString("id", null)?.let { id -> runCatching { read(directory(id)) }.getOrNull() }

    fun select(id: String) = synchronized(lock) {
        read(directory(id))
        check(prefs.edit().putString("id", id).commit())
    }

    fun save(name: String, transcript: String, audio: Uri?, image: Uri?, id: String? = null, settings: JSONObject? = null): VoiceProfile = synchronized(lock) {
        val profileId = id ?: UUID.randomUUID().toString()
        val dir = directory(profileId)
        val old = if (id != null) read(dir) else null
        check(dir.isDirectory || dir.mkdir())
        try {
            val meta = if (old == null) JSONObject().put("format", 1) else metadata(dir)
            meta.put("name", name.trim()).put("transcript", transcript)
            meta.put("settings", settings ?: old?.settings ?: JSONObject())
            validateText(meta)
            require(audio != null || old != null) { "Select a reference recording" }
            if (audio != null) {
                val file = copyUri(dir, audio, "audio", ProfileBundle.AUDIO_LIMIT, true)
                meta.put("audioHash", file.name.removePrefix("audio-"))
                meta.put("sourceName", displayName(audio))
            }
            if (image != null) {
                val file = copyUri(dir, image, "image", ProfileBundle.IMAGE_LIMIT, false)
                meta.put("imageHash", file.name.removePrefix("image-"))
            }
            finish(dir, meta)
        } catch (e: Exception) {
            if (old == null) dir.deleteRecursively() else prune(dir, old)
            throw e
        }
    }

    fun delete(id: String) = synchronized(lock) {
        val dir = directory(id)
        require(dir.isDirectory)
        check(dir.deleteRecursively())
        if (prefs.getString("id", null) == id) {
            check(prefs.edit().putString("id", list().firstOrNull()?.id).commit())
        }
    }

    fun exportProfile(id: String, destination: Uri) = synchronized(lock) {
        val dir = directory(id)
        val profile = read(dir)
        val cache = cacheFile(profile)
        val tokens = cache.takeIf { ReferenceTokens.read(it, model, profile.audioHash) != null }
        val resolver = app.contentResolver
        resolver.openOutputStream(destination, "wt")!!.use { ProfileBundle.pack(it, metadata(dir), profile.audio, profile.image, tokens) }
    }

    fun importProfile(source: Uri): VoiceProfile = synchronized(lock) {
        val temporary = File(root, ".import-" + UUID.randomUUID())
        val dir = directory(UUID.randomUUID().toString())
        check(temporary.mkdir())
        try {
            val meta = app.contentResolver.openInputStream(source)!!.use { ProfileBundle.unpack(it, temporary) }
            validateText(meta)
            val audio = File(temporary, "reference.audio")
            ReferenceAudio.decode(audio)
            val picture = File(temporary, "picture").takeIf { it.exists() }
            picture?.let(::validateImage)
            check(dir.mkdir())
            val audioHash = meta.getString("audioHash")
            publish(audio, File(dir, "audio-$audioHash"))
            if (picture != null) publish(picture, File(dir, "image-" + meta.getString("imageHash")))
            val cache = File(temporary, "conditioning.bin")
            if (ReferenceTokens.read(cache, model, audioHash) != null) publish(cache, File(dir, "tokens-$audioHash"))
            finish(dir, meta)
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        } finally {
            temporary.deleteRecursively()
        }
    }

    fun codes(profile: VoiceProfile, encode: (FloatArray) -> Array<IntArray>): Array<IntArray> {
        val cache = cacheFile(profile)
        ReferenceTokens.read(cache, model, profile.audioHash)?.let { return it }
        val input = ReferenceAudio.decode(profile.audio)
        val result = encode(input)
        synchronized(lock) {
            // An edit or deletion can complete while the encoder works on the previous recording.
            val current = runCatching { read(directory(profile.id)) }.getOrNull()
            if (current?.audioHash == profile.audioHash) {
                val tmp = File(cache.parentFile, ".tokens-" + UUID.randomUUID())
                try {
                    ReferenceTokens.write(tmp, model, profile.audioHash, result)
                    publish(tmp, cache)
                } finally { tmp.delete() }
            }
        }
        return result
    }

    /** Each GGUF model prepares its own voice from the same recording and transcript. */
    fun ggufCondition(
        profile: VoiceProfile, backend: BackendId, revision: String, cancelled: () -> Boolean,
        encode: (FloatArray, File) -> Unit
    ): File {
        require(backend != BackendId.FISH && revision.matches(Regex("[0-9a-f]{40}")))
        val name = when (backend) {
            BackendId.POCKET -> "pocket-raw24k-v2-$revision"
            BackendId.POCKET_BF16 -> "pocket-bf16-raw24k-v2-$revision"
            BackendId.POCKET_MIXED -> "pocket-q8-bf16-raw24k-v2-$revision"
            BackendId.QWEN -> "qwen-raw24k-v1-$revision"
            BackendId.FISH -> error("Fish uses reference tokens")
        }
        val cache = File(directory(profile.id), name + conditionSuffix(profile, backend))
        val integrity = File(cache.parentFile, cache.name + ".sha256")
        fun validate(file: File): Boolean = file.length() in 32..(16L * 1024 * 1024) &&
            java.io.DataInputStream(file.inputStream()).use {
                ByteArray(4).also(it::readFully).contentEquals("GGUF".toByteArray(Charsets.US_ASCII))
            }
        synchronized(lock) {
            if (runCatching { validate(cache) && integrity.readText() == digestFile(cache) }.getOrDefault(false)) return cache
        }
        val input = ReferenceAudio.decode(profile.audio, sampleRate = backend.sampleRate, normalize = false)
        val tmp = File.createTempFile(".conditioning-", ".gguf", cache.parentFile)
        val tmpIntegrity = File(cache.parentFile, tmp.name + ".sha256")
        try {
            if (cancelled()) throw java.util.concurrent.CancellationException()
            encode(input, tmp)
            if (cancelled()) throw java.util.concurrent.CancellationException()
            check(validate(tmp)) { "The AI engine generated an invalid reference cache" }
            synchronized(lock) {
                check(conditionSuffix(read(directory(profile.id)), backend) == conditionSuffix(profile, backend)) {
                    "Voice input changed during conditioning"
                }
                tmpIntegrity.writeText(digestFile(tmp))
                publish(tmp, cache)
                publish(tmpIntegrity, integrity)
            }
            return cache
        } finally {
            tmp.delete()
            tmpIntegrity.delete()
        }
    }

    private fun copyUri(dir: File, uri: Uri, prefix: String, limit: Long, audio: Boolean): File {
        val tmp = File.createTempFile(".input", ".tmp", dir)
        try {
            app.contentResolver.openInputStream(uri)!!.use { input ->
                tmp.outputStream().use { boundedCopy(input, it, limit) }
            }
            if (audio) ReferenceAudio.decode(tmp) else validateImage(tmp)
            val target = File(dir, "$prefix-${digestFile(tmp)}")
            if (!target.exists()) publish(tmp, target)
            return target
        } finally { tmp.delete() }
    }

    private fun displayName(uri: Uri): String = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: "reference.audio"

    private fun validateImage(file: File) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        require(options.outWidth > 0 && options.outHeight > 0) { "Unsupported profile picture format" }
    }

    private fun finish(dir: File, meta: JSONObject): VoiceProfile {
        val temp = File(dir, ".profile.new")
        temp.writeText(meta.toString())
        publish(temp, File(dir, "profile.json"))
        val profile = read(dir)
        prune(dir, profile)
        if (active() == null) select(profile.id)
        return profile
    }

    private fun prune(dir: File, profile: VoiceProfile) {
        val keep = setOf("profile.json", profile.audio.name, profile.image?.name, cacheFile(profile).name)
        val prefixes = mapOf("pocket-" to conditionSuffix(profile, BackendId.POCKET),
            "qwen-" to conditionSuffix(profile, BackendId.QWEN))
        dir.listFiles()?.filter { file ->
            file.name !in keep && prefixes.none { (prefix, suffix) ->
                file.name.startsWith(prefix) && (file.name.endsWith(suffix) || file.name.endsWith("$suffix.sha256"))
            }
        }?.forEach { it.delete() }
    }

    private fun conditionSuffix(profile: VoiceProfile, backend: BackendId): String {
        val transcript = if (backend == BackendId.QWEN) {
            "-" + MessageDigest.getInstance("SHA-256").digest(profile.transcript.toByteArray())
                .joinToString("") { "%02x".format(it) }
        } else ""
        return "-${profile.audioHash}$transcript.gguf"
    }

    private fun cacheFile(profile: VoiceProfile) = File(directory(profile.id), "tokens-" + profile.audioHash)

    private fun directory(id: String): File {
        require(uuid.matches(id)) { "Invalid profile ID" }
        return File(root, id)
    }

    private fun validateText(meta: JSONObject) {
        require(meta.getString("name").isNotBlank() && meta.getString("name").length <= 512) { "Enter a voice name (up to 512 characters)" }
        require(meta.getString("transcript").isNotBlank() && meta.getString("transcript").length <= 100000) { "Enter the exact transcript" }
        require(meta.optJSONObject("settings") != null) { "Missing profile settings" }
    }

    private fun metadata(dir: File) = JSONObject(File(dir, "profile.json").readText())
    private fun read(dir: File): VoiceProfile {
        val meta = metadata(dir)
        val audioHash = meta.getString("audioHash")
        require(hash.matches(audioHash))
        val audio = File(dir, "audio-$audioHash")
        require(audio.isFile)
        val image = meta.optString("imageHash", "").takeIf { it.isNotEmpty() }?.let {
            require(hash.matches(it))
            File(dir, "image-$it").also { file -> require(file.isFile) }
        }
        return VoiceProfile(dir.name, meta.getString("name"), meta.getString("transcript"), audio, image,
            audioHash, meta.getJSONObject("settings"), meta.optString("sourceName", audio.name))
    }

    companion object {
        private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val hash = Regex("[0-9a-f]{64}")
        private val lock = Any()
    }
}
