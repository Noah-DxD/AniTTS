package dev.animetts.storage

import dev.animetts.engine.CONTEXT
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64

/** Restore graph structure from the verified local protobuf, alongside its existing weights. */
internal object FishSharedSlowFiles {
    fun materialize(dir: File, metadata: JSONObject): File {
        check(metadata.getInt("context") == CONTEXT)
        val source = spec(metadata.getJSONObject("sourceGraph"), "slow_decode.onnx")
        val graph = spec(metadata.getJSONObject("graph"), "slow_decode_shared.onnx")
        val target = File(dir, graph.name)
        if (graph.matches(target)) return target

        val original = File(dir, source.name)
        check(source.matches(original)) { "Invalid Fish slow decoder" }
        val bytes = original.readBytes()
        val pieces = metadata.getJSONArray("assembly")
        check(pieces.length() in 1..4096)
        val temporary = File.createTempFile(".fish-shared-slow-", ".part", dir)
        try {
            var written = 0L
            var inline = 0
            temporary.outputStream().buffered().use { output ->
                for (index in 0 until pieces.length()) {
                    when (val item = pieces.get(index)) {
                        is JSONArray -> {
                            check(item.length() == 2)
                            val offset = item.getInt(0)
                            val count = item.getInt(1)
                            check(offset in bytes.indices && count in 1..bytes.size - offset)
                            written += count
                            check(written <= graph.bytes)
                            output.write(bytes, offset, count)
                        }
                        is String -> {
                            val literal = Base64.getDecoder().decode(item)
                            inline += literal.size
                            written += literal.size
                            check(inline <= 64 * 1024 && written <= graph.bytes)
                            output.write(literal)
                        }
                        else -> error("Unknown shared Fish graph assembly field")
                    }
                }
            }
            check(graph.matches(temporary)) { "Shared Fish graph integrity failure" }
            publish(temporary, target)
            return target
        } finally {
            temporary.delete()
        }
    }

    private fun spec(value: JSONObject, expected: String): ModelFile {
        check(value.getString("name") == expected)
        val bytes = value.getLong("bytes")
        check(bytes in 1L..4L * 1024 * 1024)
        return ModelFile(expected, bytes, value.getString("sha256"))
    }
}
