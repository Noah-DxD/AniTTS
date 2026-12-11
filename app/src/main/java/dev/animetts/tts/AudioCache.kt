package dev.animetts.tts

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

internal class AudioCache(private val root: File) {
    fun path(profile: String, vararg fields: String): File {
        require(profile.matches(Regex("[a-zA-Z0-9_-]+")))
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in fields) {
            val bytes = field.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        val key = digest.digest().joinToString("") { "%02x".format(it) }
        return File(File(root, profile), "$key.pcm")
    }

    fun contains(file: File): Boolean = file.isFile && file.length() > 0 && file.length() % 2 == 0L

    fun replay(file: File, emit: (ByteArray) -> Unit): Boolean {
        if (!contains(file)) return false
        file.inputStream().buffered().use { input ->
            val chunk = ByteArray(8192)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                emit(chunk.copyOf(count))
            }
        }
        file.setLastModified(System.currentTimeMillis())
        return true
    }

    fun generate(
        file: File, limit: Long, emit: (ByteArray) -> Unit, evict: Boolean = true,
        producer: ((ByteArray) -> Unit) -> Unit
    ) {
        if (limit == 0L || (file.parentFile?.mkdirs() != true && file.parentFile?.isDirectory != true)) {
            producer(emit)
            return
        }
        val partial = File(file.parentFile, file.name + ".part")
        var stream: FileOutputStream? = runCatching { partial.outputStream() }.getOrNull()
        var written = 0L
        try {
            producer { pcm ->
                emit(pcm)
                written += pcm.size
                try {
                    if (written > limit) {
                        stream?.close()
                        stream = null
                    } else stream?.write(pcm)
                } catch (_: java.io.IOException) {
                    runCatching { stream?.close() }
                    stream = null
                }
            }
            if (stream != null && written > 0) {
                stream?.close()
                partial.renameTo(file)
                if (evict) trim(limit)
            }
        } finally {
            runCatching { stream?.close() }
            partial.delete()
        }
    }

    fun size(profile: String? = null): Pair<Int, Long> {
        val directory = if (profile == null) root else File(root, profile)
        var count = 0
        var bytes = 0L
        directory.walkTopDown().filter { it.extension == "pcm" && contains(it) }.forEach {
            count++
            bytes += it.length()
        }
        return count to bytes
    }

    fun discardPartialWrites() {
        root.walkTopDown().filter { it.isFile && it.name.endsWith(".pcm.part") }.forEach(File::delete)
    }

    fun trim(limit: Long) {
        val files = root.walkTopDown().filter(File::isFile).filter { file ->
            if (file.name.endsWith(".pcm.part")) file.delete()
            file.extension == "pcm"
        }.sortedBy(File::lastModified).toList()
        var bytes = files.sumOf { it.length() }
        for (file in files) {
            if (bytes <= limit) break
            val size = file.length()
            if (file.delete()) bytes -= size
        }
    }

    fun forget(profile: String) { if (profile.matches(Regex("[a-zA-Z0-9_-]+"))) File(root, profile).deleteRecursively() }
}
