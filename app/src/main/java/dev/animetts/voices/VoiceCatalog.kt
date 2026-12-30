package dev.animetts.voices

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Library sizes by takes per instruction. Every size covers the same instructions. */
internal enum class Tier(val id: String, val label: String, val summary: String) {
    ESSENTIAL("essential", "Essential", "One recording for every instruction. The smallest download."),
    STANDARD("standard", "Standard", "Up to two recordings, so repeated turns sound less alike."),
    ENHANCED("enhanced", "Enhanced", "Up to three recordings for more natural variety."),
    COMPLETE("complete", "Complete", "Every recording made for this voice.");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

internal data class RemoteFile(val path: String, val bytes: Long, val sha256: String) {
    fun json(): JSONObject = JSONObject().put("file", path).put("bytes", bytes).put("sha256", sha256)
}

/** One published version of one voice. Sizes use a leading run of [modules]. */
internal data class VoiceRelease(
    val id: String, val version: Int, val minApp: Int, val format: Int, val name: String, val description: String,
    val language: String, val features: List<String>, val sample: RemoteFile?, val modules: List<RemoteFile>,
    val sizes: List<Size>,
) {
    data class Size(val tier: Tier, val modules: Int, val instructions: Int, val recordings: Int,
                    val bytes: Long, val fingerprint: String)

    fun files(size: Size) = modules.take(size.modules)
    fun size(tier: Tier?) = sizes.firstOrNull { it.tier == tier }
    fun supported(app: Int) = format == LIBRARY_FORMAT && minApp <= app && sizes.isNotEmpty()

    fun json(): JSONObject = JSONObject().put("id", id).put("version", version).put("minApp", minApp)
        .put("library", format).put("name", name).put("description", description).put("language", language)
        .put("features", JSONArray(features)).put("sample", sample?.json())
        .put("modules", JSONArray(modules.map { it.json() }))
        .put("sizes", JSONArray(sizes.map {
            JSONObject().put("tier", it.tier.id).put("modules", it.modules).put("instructions", it.instructions)
                .put("recordings", it.recordings).put("bytes", it.bytes).put("fingerprint", it.fingerprint)
        }))

    companion object {
        const val LIBRARY_FORMAT = 3 // ANV3, Ogg Opus

        /** A newer library format keeps its name and is listed as unsupported. Anything else malformed throws. */
        fun parse(row: JSONObject): VoiceRelease {
            fun text(key: String, max: Int) = row.optString(key, "").filterNot { it.isISOControl() }.trim().take(max)
            fun file(o: JSONObject) = RemoteFile(o.getString("file"), o.getLong("bytes"), o.getString("sha256")).also {
                require(safePath(it.path) && it.bytes in 1..MAX_FILE && hash.matches(it.sha256)) { "Invalid voice file" }
            }
            val id = row.getString("id")
            val name = text("name", 80)
            val version = row.getInt("version")
            val format = row.getInt("library")
            require(uuid.matches(id) && name.isNotEmpty() && version > 0 && format > 0) { "Invalid voice entry" }
            val minApp = row.optInt("minApp", 1)
            val features = row.optJSONArray("features").strings().map { it.trim().take(40) }.filter { it.isNotEmpty() }.take(12)
            val base = VoiceRelease(id, version, minApp, format, name, text("description", 600),
                text("language", 40).ifEmpty { "ja-JP" }, features, null, emptyList(), emptyList())
            if (format != LIBRARY_FORMAT) return base
            val modules = row.getJSONArray("modules").objects().map(::file)
            require(modules.size in 1..MAX_MODULES && modules.distinctBy { it.sha256 }.size == modules.size) { "Invalid modules" }
            val sizes = row.getJSONArray("sizes").objects().mapNotNull { o ->
                val tier = Tier.of(o.getString("tier")) ?: return@mapNotNull null
                Size(tier, o.getInt("modules"), o.getInt("instructions"), o.getInt("recordings"),
                    o.getLong("bytes"), o.getString("fingerprint")).also {
                    require(it.modules in 1..modules.size && it.instructions in 1..it.recordings &&
                        it.bytes in 1..MAX_FILE && hash.matches(it.fingerprint)) { "Invalid library size" }
                }
            }.sortedBy { it.tier }
            require(sizes.isNotEmpty() && sizes.zipWithNext().all { (a, b) ->
                a.tier != b.tier && a.modules < b.modules && a.recordings < b.recordings && a.instructions <= b.instructions
            }) { "Library sizes are not ordered" }
            return base.copy(sample = row.optJSONObject("sample")?.let(::file), modules = modules, sizes = sizes)
        }

        const val MAX_FILE = 32L * 1024 * 1024 * 1024
        private const val MAX_MODULES = 16
        private val hash = Regex("[0-9a-f]{64}")
        private val uuid = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val segment = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
        // Files must live beside the list. A list can never point the app at another server.
        private fun safePath(path: String) = path.length <= 400 && path.split('/').all(segment::matches)
    }
}

internal class VoiceCatalog(val voices: List<VoiceRelease>, val skipped: Int) {
    companion object {
        const val FORMAT = 1
        const val MAX_BYTES = 1024 * 1024

        fun parse(text: String): VoiceCatalog {
            val rows = try {
                val root = JSONObject(text)
                val format = root.getInt("format")
                if (format > FORMAT) problem(Problem.UNSUPPORTED)
                require(format == FORMAT)
                root.getJSONArray("voices").objects().also { require(it.size <= 500) }
            } catch (e: VoiceException) {
                throw e
            } catch (e: Exception) {
                problem(Problem.CATALOG, cause = e)
            }
            // One bad entry must not hide the other voices.
            val parsed = rows.map { row -> runCatching { VoiceRelease.parse(row) }.getOrNull() }
            val voices = parsed.filterNotNull().groupBy { it.id }.map { (_, same) -> same.maxBy { it.version } }
            return VoiceCatalog(voices.sortedBy { it.name.lowercase() }, parsed.count { it == null })
        }
    }
}

/** HTTPS only. Debug builds also accept a loopback address for local test fixtures. */
internal fun voiceSource(value: String, loopback: Boolean): String? {
    val text = value.trim()
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    val local = loopback && uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost")
    if ((uri.scheme != "https" && !local) || uri.host.isNullOrEmpty() || uri.userInfo != null ||
        uri.query != null || uri.fragment != null || text.length > 2000) return null
    return if (text.endsWith(".json")) text else text.trimEnd('/') + "/catalog.json"
}

internal fun fileUrl(catalogUrl: String, file: RemoteFile) = catalogUrl.substringBeforeLast('/') + "/" + file.path

private fun JSONArray?.strings() = if (this == null) emptyList() else List(length()) { optString(it, "") }
private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
