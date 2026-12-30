package dev.animetts.voices

import dev.animetts.storage.boundedCopy
import dev.animetts.storage.digestFile
import dev.animetts.storage.openDownload
import dev.animetts.storage.publish
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException

/** Resumable, checksummed downloads into private storage. Run off the main thread. */
internal class VoiceDownload(
    private val loopback: Boolean = false,
    private val wait: (Long) -> Unit = Thread::sleep,
) {
    private fun allowed(url: URL) = url.protocol == "https" ||
        (loopback && url.protocol == "http" && url.host in setOf("127.0.0.1", "localhost"))

    private fun open(url: String, offset: Long = 0): HttpURLConnection {
        val connection = try { openDownload(URL(url), offset, ::allowed) } catch (e: IOException) {
            problem(Problem.OFFLINE, cause = e)
        } catch (e: IllegalArgumentException) {
            problem(Problem.SERVER, cause = e)
        }
        val status = try { connection.responseCode } catch (e: IOException) {
            connection.disconnect()
            problem(Problem.OFFLINE, cause = e)
        }
        if (status in setOf(200, 206, 416)) return connection
        connection.disconnect()
        problem(if (status in setOf(403, 404, 410)) Problem.GONE else Problem.SERVER, cause = IOException("HTTP $status"))
    }

    fun text(url: String, limit: Int): String {
        val connection = open(url)
        try {
            val out = ByteArrayOutputStream()
            connection.inputStream.use { boundedCopy(it, out, limit.toLong()) }
            return out.toByteArray().decodeToString()
        } catch (e: IllegalArgumentException) {
            problem(Problem.CATALOG, cause = e)
        } catch (e: IOException) {
            problem(Problem.OFFLINE, cause = e)
        } finally { connection.disconnect() }
    }

    fun staged(item: RemoteFile, directory: File): Long {
        val done = File(directory, item.sha256)
        return (if (done.isFile) done else partial(item, directory)).length().coerceAtMost(item.bytes)
    }

    private fun partial(item: RemoteFile, directory: File) = File(directory, item.sha256 + ".part")

    /** Files are named by digest, so progress survives a cancel, a restart and a new voice list. */
    fun file(url: String, item: RemoteFile, directory: File, cancelled: () -> Boolean, progress: (Long) -> Unit): File {
        val target = File(directory, item.sha256)
        if (target.length() == item.bytes && digestFile(target) == item.sha256) {
            progress(item.bytes)
            return target
        }
        target.delete()
        directory.mkdirs()
        val part = partial(item, directory)
        if (part.length() > item.bytes) part.delete()
        var stalled = 0
        while (part.length() < item.bytes) {
            stop(cancelled)
            val before = part.length()
            try {
                transfer(url, item, part, cancelled, progress)
            } catch (e: IOException) {
                val fatal = e is VoiceException && e.problem !in setOf(Problem.OFFLINE, Problem.SERVER)
                // Moving forward resets the count. A dead connection gives up after three tries.
                stalled = if (part.length() > before) 0 else stalled + 1
                if (fatal) throw e
                if (stalled >= ATTEMPTS) {
                    if (part.length() > 0) problem(Problem.INTERRUPTED, cause = e)
                    throw e as? VoiceException ?: VoiceException(Problem.OFFLINE, cause = e)
                }
                var left = 1000L shl stalled
                while (left > 0) { stop(cancelled); wait(minOf(left, 200L)); left -= 200 }
            }
        }
        if (digestFile(part) { stop(cancelled) } != item.sha256) {
            part.delete()
            problem(Problem.DAMAGED)
        }
        publish(part, target)
        return target
    }

    private fun transfer(url: String, item: RemoteFile, part: File, cancelled: () -> Boolean, progress: (Long) -> Unit) {
        val offset = part.length()
        val connection = open(url, offset)
        try {
            val status = connection.responseCode
            val range = connection.getHeaderField("Content-Range")
            if (status == 416 || (status == 206 && range != "bytes $offset-${item.bytes - 1}/${item.bytes}")) {
                // The server has a different file. Start again once, then report it.
                check(part.delete() || !part.exists())
                if (offset == 0L) problem(Problem.DAMAGED)
                return
            }
            val start = if (status == 206) offset else 0L // The server may ignore the range.
            val length = connection.contentLengthLong
            if (length >= 0 && length != item.bytes - start) {
                part.delete()
                problem(Problem.DAMAGED)
            }
            var current = start
            progress(current)
            connection.inputStream.use { input ->
                FileOutputStream(part, start > 0).use { output ->
                    try {
                        boundedCopy(input, output, item.bytes - start) {
                            current += it
                            stop(cancelled)
                            progress(current)
                        }
                    } catch (e: IllegalArgumentException) {
                        output.channel.truncate(0)
                        problem(Problem.DAMAGED, cause = e)
                    }
                }
            }
            if (current < item.bytes) throw IOException("Connection closed early")
        } finally { connection.disconnect() }
    }

    private fun stop(cancelled: () -> Boolean) { if (cancelled()) throw CancellationException() }

    private companion object { const val ATTEMPTS = 3 }
}
