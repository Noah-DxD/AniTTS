package dev.animetts.storage

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal fun digestFile(file: File, chunk: (Int) -> Unit = {}): String =
    file.inputStream().use { digestInput(it, file.length(), chunk) }

internal fun digestInput(input: InputStream, limit: Long, chunk: (Int) -> Unit): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(128 * 1024)
    var size = 0L
    while (true) {
        val count = input.read(buffer)
        if (count == -1) break
        size += count
        require(size <= limit) { "File exceeds its expected size" }
        digest.update(buffer, 0, count)
        chunk(count)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun boundedCopy(input: InputStream, out: OutputStream, limit: Long, chunk: (Int) -> Unit = {}): Long {
    val buffer = ByteArray(128 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count == -1) return total
        total += count
        require(total <= limit) { "File exceeds its expected size" }
        out.write(buffer, 0, count)
        chunk(count)
    }
}

internal fun publish(from: File, to: File) {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

/** Follow redirects by hand so that every hop passes [allowed]. The caller checks the final status. */
internal fun openDownload(source: URL, offset: Long, allowed: (URL) -> Boolean): HttpURLConnection {
    var url = source
    repeat(8) {
        require(allowed(url)) { "The server redirected to an insecure URL" }
        val connection = url.openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (offset != 0L) connection.setRequestProperty("Range", "bytes=$offset-")
        try {
            if (connection.responseCode !in setOf(301, 302, 303, 307, 308)) return connection
            url = URL(url, requireNotNull(connection.getHeaderField("Location")))
        } catch (e: Exception) {
            connection.disconnect()
            throw e
        }
        connection.disconnect()
    }
    throw IOException("Too many download redirects")
}
