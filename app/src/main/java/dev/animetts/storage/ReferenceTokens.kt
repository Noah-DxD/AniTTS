package dev.animetts.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

/** Small, checksummed conditioning blobs can be safely discarded and regenerated. */
internal object ReferenceTokens {
    private const val MAGIC = 0x53315246
    private const val BOOKS = 10
    private const val MAX_FRAMES = 4096

    fun write(file: File, model: String, audio: String, codes: Array<IntArray>) {
        require(codes.size == BOOKS && codes[0].size in 1..MAX_FRAMES)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(ReferenceSignal.VERSION)
            out.writeUTF(model)
            out.writeUTF(audio)
            out.writeInt(codes[0].size)
            codes.forEachIndexed { index, row ->
                require(row.size == codes[0].size)
                val limit = if (index == 0) 4096 else 1024
                for (token in row) {
                    require(token in 0 until limit)
                    out.writeShort(token)
                }
            }
        }
        val body = bytes.toByteArray()
        file.outputStream().use { out ->
            out.write(body)
            out.write(MessageDigest.getInstance("SHA-256").digest(body))
        }
    }

    fun read(file: File, model: String, audio: String): Array<IntArray>? {
        if (!file.isFile || file.length() !in 33..100000L) return null
        return runCatching {
            val bytes = file.readBytes()
            val bodySize = bytes.size - 32
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(bytes, 0, bodySize)
            require(MessageDigest.isEqual(hash.digest(), bytes.copyOfRange(bodySize, bytes.size)))
            DataInputStream(ByteArrayInputStream(bytes, 0, bodySize)).use { input ->
                require(input.readInt() == MAGIC && input.readInt() == ReferenceSignal.VERSION)
                require(input.readUTF() == model && input.readUTF() == audio)
                val frames = input.readInt()
                require(frames in 1..MAX_FRAMES && input.available() == BOOKS * frames * 2)
                Array(BOOKS) { book ->
                    IntArray(frames) {
                        input.readUnsignedShort().also { require(it < if (book == 0) 4096 else 1024) }
                    }
                }
            }
        }.getOrNull()
    }
}
