package dev.animetts.benchmark

import dev.animetts.storage.digestFile
import dev.animetts.tts.NavigationLibrary
import dev.animetts.voices.RemoteFile
import dev.animetts.voices.Tier
import dev.animetts.voices.VoiceCatalog
import dev.animetts.voices.VoiceRelease
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Lay out a reviewed ANV3 pack as a static folder that the app can download from.
 * This writes local files only. It never uploads anything.
 */
object PublishVoice {
    private val topics = linkedMapOf(
        "turns" to Regex("右方向|左方向|右折|左折"),
        "distances" to Regex("メートル|キロ"),
        "lane guidance" to Regex("車線"),
        "ramps" to Regex("ランプ"),
        "headings" to Regex("^(?:北|南|東|西)[東西]?に進みます"),
        "arrival" to Regex("目的地"),
    )

    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 3) { "Pass voice.json, a reviewed pack.anv and the output folder" }
        val info = JSONObject(File(args[0]).readText().removePrefix("\uFEFF"))
        val release = publish(info, File(args[1]), File(args[2]))
        for (size in release.sizes) println("${size.tier.id} ${size.instructions} instructions ${size.recordings} recordings " +
            "${size.bytes} bytes installed ${release.files(size).sumOf { it.bytes }} bytes to download")
    }

    internal fun publish(info: JSONObject, source: File, output: File): VoiceRelease {
        val pack = NavigationLibrary.openAny(source)
        require(pack.compressed) { "Compress the pack to Opus first" }
        val id = pack.identity.profileId
        val version = info.getInt("version")
        val folder = File(output, "$id/$version")
        // A published version never changes. Phones may hold parts of it.
        require(!folder.exists()) { "Version $version already exists. Choose a new version number." }
        val work = File(output, ".work-$id").apply { deleteRecursively(); check(mkdirs()) }
        try {
            fun remote(file: File) = RemoteFile("$id/$version/${file.name}", file.length(), digestFile(file))
            val modules = NavigationLibrary.layers(pack, work)
            val sizes = modules.indices.map { i ->
                val merged = File(work, "size.tmp")
                val library = NavigationLibrary.assemble(merged, modules.take(i + 1).map(NavigationLibrary::openAny))
                VoiceRelease.Size(if (i == modules.lastIndex && i > 0) Tier.COMPLETE else Tier.entries[i], i + 1,
                    library.instructions, library.recordings, merged.length(), library.fingerprint).also { merged.delete() }
            }
            val cue = info.optString("sample", "").ifEmpty { pack.sources.first() }
            val take = requireNotNull(pack.candidates(cue).firstOrNull()) { "The sample is not in this pack" }
            // Every payload is already a complete Ogg Opus stream.
            val sample = File(work, "sample.ogg")
            RandomAccessFile(source, "r").use { it.seek(take.offset); sample.writeBytes(ByteArray(take.storedSize).also(it::readFully)) }
            val release = VoiceRelease(id, version, info.optInt("minApp", 1), VoiceRelease.LIBRARY_FORMAT, info.getString("name"),
                info.optString("description", ""), pack.identity.language,
                topics.filter { (_, pattern) -> pack.sources.any(pattern::containsMatchIn) }.keys.toList(),
                remote(sample), modules.map(::remote), sizes)
            require(VoiceRelease.parse(JSONObject(release.json().toString())) == release) { "Check the voice name and description" }
            check(folder.mkdirs())
            for (file in modules + sample) check(file.renameTo(File(folder, file.name))) { "Could not move ${file.name}" }
            val list = File(output, "catalog.json")
            val others = if (list.isFile) VoiceCatalog.parse(list.readText()).also { require(it.skipped == 0) }.voices else emptyList()
            // Files first, list last, so a copy of the folder is usable at any moment.
            val rows = others.filter { it.id != id } + release
            File(work, "catalog.json").run {
                writeText(JSONObject().put("format", VoiceCatalog.FORMAT).put("voices", JSONArray(rows.map { it.json() })).toString(2))
                dev.animetts.storage.publish(this, list)
            }
            return release
        } finally { work.deleteRecursively() }
    }
}
