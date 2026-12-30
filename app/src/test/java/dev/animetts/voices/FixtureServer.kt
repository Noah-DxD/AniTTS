package dev.animetts.voices

import java.io.BufferedOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A loopback HTTP server with ranges, broken connections and damaged content. */
internal class FixtureServer : Closeable {
    val files = ConcurrentHashMap<String, ByteArray>()
    val requests = CopyOnWriteArrayList<String>()
    @Volatile var ranges = true
    @Volatile var status = 0
    /** Close each connection after this many body bytes. */
    @Volatile var cut = Int.MAX_VALUE
    @Volatile var redirect: String? = null
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${socket.localPort}/voices/catalog.json"
    private val worker = thread(isDaemon = true) {
        while (!socket.isClosed) runCatching { socket.accept().use(::serve) }
    }

    private fun serve(client: Socket) {
        val lines = generateSequence { client.getInputStream().line() }.takeWhile { it.isNotEmpty() }.toList()
        val path = lines.first().split(' ')[1].removePrefix("/voices/")
        val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")?.trim()
        requests.add(path + if (range == null) "" else "@$range")
        val out = BufferedOutputStream(client.getOutputStream())
        fun head(code: Int, vararg fields: String) {
            out.write(("HTTP/1.1 $code Status\r\nConnection: close\r\n" + fields.joinToString("") { "$it\r\n" } + "\r\n").toByteArray())
        }
        val body = files[path]
        val start = range?.substringBefore('-')?.toInt() ?: 0
        when {
            redirect != null -> head(302, "Location: $redirect")
            status != 0 -> head(status, "Content-Length: 0")
            body == null -> head(404, "Content-Length: 0")
            ranges && range != null && start >= body.size -> head(416, "Content-Length: 0")
            else -> {
                val from = if (ranges) start else 0
                val partial = ranges && range != null
                if (partial) head(206, "Content-Range: bytes $from-${body.size - 1}/${body.size}", "Content-Length: ${body.size - from}")
                else head(200, "Content-Length: ${body.size}")
                out.write(body, from, minOf(cut, body.size - from))
            }
        }
        out.flush()
    }

    private fun java.io.InputStream.line(): String? {
        val text = StringBuilder()
        while (true) {
            val c = read()
            if (c < 0) return text.toString().ifEmpty { null }
            if (c == '\n'.code) return text.toString().trimEnd('\r')
            text.append(c.toChar())
        }
    }

    override fun close() { socket.close(); worker.join(1000) }
}
