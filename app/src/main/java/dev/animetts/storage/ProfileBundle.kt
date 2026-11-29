package dev.animetts.storage

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal object ProfileBundle {
    const val AUDIO_LIMIT = 256L * 1024 * 1024
    const val IMAGE_LIMIT = 32L * 1024 * 1024
    private val limits = mapOf("profile.json" to 1024L * 1024, "reference.audio" to AUDIO_LIMIT,
        "picture" to IMAGE_LIMIT, "conditioning.bin" to 100000L)

    fun unpack(input: InputStream, directory: File): JSONObject {
        val seen = mutableSetOf<String>()
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val limit = requireNotNull(limits[entry.name]) { "Unrecognized voice archive entry" }
                require(!entry.isDirectory && seen.add(entry.name)) { "Duplicate or invalid voice archive entry" }
                File(directory, entry.name).outputStream().use { boundedCopy(zip, it, limit) }
            }
        }
        require("profile.json" in seen && "reference.audio" in seen) { "The archive needs a transcript and reference recording" }
        val meta = JSONObject(File(directory, "profile.json").readText())
        require(meta.getInt("format") == 1) { "Unsupported voice archive version" }
        require(digestFile(File(directory, "reference.audio")) == meta.getString("audioHash")) { "Reference recording checksum mismatch" }
        val imageHash = meta.optString("imageHash", "")
        require(("picture" in seen) == imageHash.isNotEmpty()) { "Profile picture is missing or unexpected" }
        if (imageHash.isNotEmpty()) require(digestFile(File(directory, "picture")) == imageHash) { "Profile picture checksum mismatch" }
        return meta
    }

    fun pack(output: OutputStream, meta: JSONObject, audio: File, image: File?, tokens: File?) {
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("profile.json"))
            zip.write(meta.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for ((name, file) in listOf("reference.audio" to audio, "picture" to image, "conditioning.bin" to tokens)) {
                if (file == null) continue
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().buffered().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}
