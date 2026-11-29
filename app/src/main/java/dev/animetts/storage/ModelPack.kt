package dev.animetts.storage

import org.json.JSONObject
import java.io.File

internal data class ModelFile(val name: String, val bytes: Long, val sha256: String) {
    fun matches(file: File, chunk: (Int) -> Unit = {}): Boolean =
        file.isFile && file.length() == bytes && digestFile(file, chunk) == sha256
}

internal class ModelPack(json: String) {
    private val data = JSONObject(json)
    val revision: String = data.getString("revision")
    val path: String = data.getString("path").trim('/')
    val baseUrl = "https://huggingface.co/${data.getString("repo")}/resolve/$revision/" +
        (if (path.isEmpty()) "" else "$path/")
    val files = data.getJSONArray("files").let { list ->
        List(list.length()) {
            val row = list.getJSONObject(it)
            ModelFile(row.getString("name"), row.getLong("bytes"), row.getString("sha256"))
        }
    }
    val total = files.sumOf { it.bytes }

    /** A quick stamp detects removals and ordinary on-disk changes between full verifications. */
    fun stamp(dir: File): String? {
        val value = StringBuilder(revision)
        for (item in files) {
            val file = File(dir, item.name)
            if (!file.isFile || file.length() != item.bytes) return null
            value.append('\n').append(item.name).append('|').append(file.lastModified())
        }
        return value.toString()
    }

    fun verify(dir: File, chunk: (Int) -> Unit): Boolean = files.all { it.matches(File(dir, it.name), chunk) }
}
