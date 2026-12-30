package dev.animetts.voices

import dev.animetts.storage.publish
import dev.animetts.tts.NavigationBanks
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.NavigationPackArchive.Identity
import org.json.JSONObject
import java.io.File

/**
 * A navigation voice that needs no reference recording or model. [identity] comes from its pack,
 * so playback uses the same exact match as a pack made for a local voice profile.
 */
internal data class InstalledVoice(
    val name: String, val identity: Identity, val fingerprint: String, val instructions: Int, val recordings: Int,
    val tier: Tier? = null, val release: VoiceRelease? = null,
) {
    val id get() = identity.profileId
    val language get() = release?.language ?: identity.language
    val size get() = release?.size(tier)

    fun json(): JSONObject = JSONObject().put("format", 1).put("name", name).put("identity", identity.json())
        .put("fingerprint", fingerprint).put("instructions", instructions).put("recordings", recordings)
        .put("tier", tier?.id).put("release", release?.json())

    companion object {
        fun parse(json: JSONObject): InstalledVoice {
            require(json.getInt("format") == 1)
            return InstalledVoice(json.getString("name"), NavigationPackArchive.identity(json.getJSONObject("identity")),
                json.getString("fingerprint"), json.getInt("instructions"), json.getInt("recordings"),
                Tier.of(json.optString("tier", "")), json.optJSONObject("release")?.let(VoiceRelease::parse))
        }
    }
}

/** Records beside the existing packs. The pack directory and its file format stay unchanged. */
internal class VoiceStore(private val root: File, private val banks: NavigationBanks) {
    private val indexes = File(root, "modules")
    private var loaded: Map<String, InstalledVoice>? = null

    private fun record(id: String) = File(root, "$id.json")
    private fun pending(id: String) = File(root, "$id.next")
    fun index(module: RemoteFile) = File(indexes, module.sha256)

    @Synchronized private fun all(): Map<String, InstalledVoice> = loaded ?: root.listFiles().orEmpty()
        .filter { it.name.endsWith(".json") && it.name != CATALOG }
        .mapNotNull { file ->
            runCatching { InstalledVoice.parse(JSONObject(file.readText())) }.getOrNull()?.takeIf { record(it.id) == file }
        }.associateBy { it.id }.also { loaded = it }

    fun list(): List<InstalledVoice> = all().values.sortedBy { it.name.lowercase() }
    fun get(id: String): InstalledVoice? = all()[id]

    /** A quick header check. Payloads are verified when they are read. */
    fun intact(voice: InstalledVoice) = banks.fingerprint(voice.id) == voice.fingerprint

    /**
     * The pack and its record are two files. Write the next record first, then publish the pack,
     * then the record. [recover] completes or discards a pair that a process death split.
     */
    fun install(stage: File, voice: InstalledVoice, budget: Long, modules: List<Pair<RemoteFile, File>> = emptyList()) {
        indexes.mkdirs()
        for ((module, file) in modules) if (!index(module).isFile) NavigationLibrary.saveIndex(file, index(module))
        val next = pending(voice.id)
        try {
            next.writeText(voice.json().toString())
            banks.adopt(stage, voice.identity, budget) { commit(voice) }
        } finally {
            next.delete()
        }
        prune()
    }

    @Synchronized private fun commit(voice: InstalledVoice) {
        publish(pending(voice.id), record(voice.id))
        loaded = null
    }

    /** Run on the import worker at startup. */
    @Synchronized fun recover() {
        for (file in root.listFiles().orEmpty().filter { it.name.endsWith(".next") }) {
            val voice = runCatching { InstalledVoice.parse(JSONObject(file.readText())) }.getOrNull()
            if (voice != null && pending(voice.id) == file && intact(voice)) commit(voice) else file.delete()
        }
        prune()
    }

    /** A pack imported by hand for the same voice replaces the managed one. */
    @Synchronized fun forget(id: String) {
        record(id).delete()
        loaded = null
        prune()
    }

    /** The pack goes first. If this stops halfway, the voice is listed as missing and can be removed again. */
    fun remove(id: String) {
        banks.clear(id)
        forget(id)
    }

    @Synchronized private fun prune() {
        val used = all().values.flatMap { voice -> voice.size?.let { voice.release?.files(it) }.orEmpty() }.map { it.sha256 }.toSet()
        for (file in indexes.listFiles().orEmpty()) if (file.name !in used) file.delete()
    }

    /** The last list that parsed, for browsing offline. It only applies to the source it came from. */
    fun saveCatalog(source: String, text: String) {
        root.mkdirs()
        val stage = File(root, "$CATALOG.new")
        stage.writeText(JSONObject().put("source", source).put("saved", System.currentTimeMillis()).put("text", text).toString())
        publish(stage, File(root, CATALOG))
    }

    fun savedCatalog(source: String): Pair<VoiceCatalog, Long>? = runCatching {
        val json = JSONObject(File(root, CATALOG).readText())
        if (json.getString("source") != source) null
        else VoiceCatalog.parse(json.getString("text")) to json.getLong("saved")
    }.getOrNull()

    private companion object { const val CATALOG = "catalog.json" }
}
