package dev.animetts.storage

import dev.animetts.engine.FishEngine
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.Base64

/** Restore the compact graph and its selected INT8 rows from the existing verified model. */
internal object FishProjectionFiles {
    internal fun materialize(dir: File, metadata: JSONObject): File {
        val graph = spec(metadata.getJSONObject("graph"), "slow_decode_compact.onnx")
        val weights = spec(metadata.getJSONObject("weights"), "slow_decode_compact.onnx.data")
        val source = spec(metadata.getJSONObject("sourceGraph"), "slow_decode.onnx")
        check(metadata.getString("sourceWeights") == "slow_decode.onnx.data")
        val columns = metadata.getInt("columns")
        val rows = metadata.getInt("rows")
        val stride = metadata.getInt("rowStride")
        val begin = metadata.getLong("weightOffset") + metadata.getInt("firstColumn")
        check(columns == FishEngine.COMPACT_LOGITS && rows == 1024 && stride == 155776 && begin >= 0)
        check(metadata.getInt("firstColumn") == FishEngine.COMPACT_OFFSET && weights.bytes == rows.toLong() * columns)

        install(dir, weights) { file ->
            RandomAccessFile(File(dir, "slow_decode.onnx.data"), "r").use { input ->
                check(begin + (rows - 1L) * stride + columns <= input.length()) { "Incomplete Fish weights" }
                file.outputStream().buffered().use { output ->
                    val row = ByteArray(columns)
                    for (i in 0 until rows) {
                        input.seek(begin + i.toLong() * stride)
                        input.readFully(row)
                        output.write(row)
                    }
                }
            }
        }
        return install(dir, graph) { file ->
            val original = File(dir, source.name)
            check(source.bytes in 1L..4L * 1024 * 1024 && source.matches(original)) { "Invalid Fish slow decoder" }
            val bytes = original.readBytes()
            val edits = metadata.getJSONArray("edits")
            check(edits.length() == 3)
            file.outputStream().buffered().use { output ->
                var previous = 0
                for (i in 0 until edits.length()) {
                    val edit = edits.getJSONObject(i)
                    val start = edit.getInt("offset")
                    val count = edit.getInt("bytes")
                    check(start in previous..bytes.size && count in 1..bytes.size - start)
                    output.write(bytes, previous, start - previous)
                    output.write(Base64.getDecoder().decode(edit.getString("insert")))
                    previous = start + count
                }
                output.write(bytes, previous, bytes.size - previous)
            }
        }
    }

    private fun spec(value: JSONObject, expected: String): ModelFile {
        check(value.getString("name") == expected)
        return ModelFile(expected, value.getLong("bytes"), value.getString("sha256"))
    }

    private inline fun install(dir: File, spec: ModelFile, write: (File) -> Unit): File {
        val target = File(dir, spec.name)
        if (spec.matches(target)) return target
        val temporary = File.createTempFile(".fish-projection-", ".part", dir)
        try {
            write(temporary)
            check(spec.matches(temporary)) { "Compact Fish graph or weight digest differs" }
            publish(temporary, target)
        } finally {
            temporary.delete()
        }
        return target
    }
}
