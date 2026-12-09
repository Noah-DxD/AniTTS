package dev.animetts.storage

import android.content.Context
import android.net.Uri
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import dev.animetts.engine.BackendId
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

private typealias Cancel = () -> Boolean
private typealias Progress = (Long, Long) -> Unit

class ModelManager(context: Context, private val backend: BackendId = BackendId.FISH) {
    private val app = context.applicationContext
    private val pack = ModelPack(app.assets.open(backend.manifest).bufferedReader().use { it.readText() })
    private val root = File(app.noBackupFilesDir, backend.modelFolder)
    val revision get() = pack.revision
    val modelDir = File(root, pack.revision)
    private val stage = File(root, pack.revision + ".partial")
    private val stamp = File(modelDir, ".verified")
    val ready: Boolean get() = stamp.isFile && runCatching { pack.stamp(modelDir) == stamp.readText() }.getOrDefault(false)
    val totalBytes: Long get() = pack.total
    val installedBytes: Long get() = listOf(modelDir, stage).sumOf { dir -> dir.listFiles()?.sumOf { it.length() } ?: 0L }

    internal fun prepareCompactFishProjection(): File = synchronized(lock) {
        check(backend == BackendId.FISH && ready) { "Install and verify the Fish model first" }
        val metadata = app.assets.open("fish-projection.json").bufferedReader().use { JSONObject(it.readText()) }
        check(metadata.getString("revision") == revision) { "Compact projection requires its pinned Fish model" }
        FishProjectionFiles.materialize(modelDir, metadata)
    }

    internal fun prepareSharedFishSlowCache(): File = synchronized(lock) {
        check(backend == BackendId.FISH && ready) { "Install and verify the Fish model first" }
        val metadata = app.assets.open("fish-shared-slow.json").bufferedReader().use { JSONObject(it.readText()) }
        check(metadata.getString("revision") == revision) { "Shared KV requires its pinned Fish model" }
        FishSharedSlowFiles.materialize(modelDir, metadata)
    }

    internal fun prepareStatefulFishDecoder(): File = synchronized(lock) {
        check(backend == BackendId.FISH && ready) { "Install and verify the Fish model first" }
        val metadata = JSONObject(app.assets.open("fish-dac/manifest.json").bufferedReader().use { it.readText() })
        check(metadata.getString("revision") == revision) { "The stateful decoder requires its pinned Fish model revision" }
        val files = metadata.getJSONArray("files")
        val expected = mapOf("head-kv.onnx" to "head-kv.pb", "vocoder-state.onnx" to "vocoder-state.pb")
        check(files.length() == expected.size) { "Incomplete stateful decoder templates" }
        val seen = mutableSetOf<String>()
        for (index in 0 until files.length()) {
            val row = files.getJSONObject(index)
            val spec = ModelFile(row.getString("name"), row.getLong("bytes"), row.getString("sha256"))
            val asset = row.getString("asset")
            check(seen.add(spec.name) && expected[spec.name] == asset) { "Unexpected stateful decoder template" }
            val output = File(modelDir, spec.name)
            if (spec.matches(output)) continue
            val partial = File.createTempFile(".fish-dac-", ".part", modelDir)
            try {
                app.assets.open("fish-dac/$asset").use { input ->
                    partial.outputStream().use { out -> boundedCopy(input, out, spec.bytes) }
                }
                check(spec.matches(partial)) { "Stateful decoder template integrity failure" }
                publish(partial, output)
            } finally {
                partial.delete()
            }
        }
        modelDir
    }

    fun verify(cancelled: Cancel = { false }, progress: Progress = { _, _ -> }): Boolean = synchronized(lock) {
        var count = 0L
        val valid = pack.verify(modelDir) { increment ->
            checkCancel(cancelled)
            count += increment
            progress(count, totalBytes)
        }
        if (valid) writeStamp(modelDir) else stamp.delete()
        valid
    }

    fun download(cancelled: Cancel, progress: Progress) = synchronized(lock) {
        if (ready) return@synchronized
        prepare()
        var done = 0L
        for (item in pack.files) {
            checkCancel(cancelled)
            val final = File(stage, item.name)
            if (!item.matches(final) { checkCancel(cancelled) }) {
                val partial = File(stage, item.name + ".part")
                if (partial.length() > item.bytes) check(partial.delete())
                checkSpace(item.bytes - partial.length())
                if (partial.length() < item.bytes) {
                    val offset = partial.length()
                    val connection = openDownload(URL(pack.baseUrl + item.name), offset)
                    try {
                        val partialResponse = connection.responseCode == HttpURLConnection.HTTP_PARTIAL
                        val start = if (partialResponse) offset else 0
                        if (partialResponse) {
                            val range = connection.getHeaderField("Content-Range")
                            require(range == "bytes $start-${item.bytes - 1}/${item.bytes}") { "Unexpected download range for ${item.name}" }
                        }
                        var current = start
                        connection.inputStream.use { input ->
                            FileOutputStream(partial, partialResponse).use { output ->
                                boundedCopy(input, output, item.bytes - start) {
                                    current += it
                                    checkCancel(cancelled)
                                    progress(done + current, totalBytes)
                                }
                            }
                        }
                    } finally {
                        connection.disconnect()
                    }
                }
                if (partial.length() != item.bytes) throw IOException("Incomplete download for ${item.name}. Resume the install.")
                finishFile(item, partial, cancelled)
            }
            done += item.bytes
            progress(done, totalBytes)
        }
        commit()
    }

    fun importDirectory(uri: Uri, cancelled: Cancel, progress: Progress) = synchronized(lock) {
        if (ready) return@synchronized
        prepare()
        val rootId = DocumentsContract.getTreeDocumentId(uri)
        val top = children(uri, rootId)
        val folder = archiveDirectory
        val sources = if (folder in top && pack.files.first().name !in top) children(uri, top.getValue(folder)) else top
        require(pack.files.all { it.name in sources }) {
            "Select the directory containing all ${pack.files.size} ${backend.label} model files"
        }
        var done = 0L
        for (item in pack.files) {
            checkCancel(cancelled)
            val final = File(stage, item.name)
            if (!item.matches(final) { checkCancel(cancelled) }) {
                val document = DocumentsContract.buildDocumentUriUsingTree(uri, sources.getValue(item.name))
                app.contentResolver.openInputStream(document)!!.use { input ->
                    copyModel(item, input, done, cancelled, progress)
                }
            }
            done += item.bytes
            progress(done, totalBytes)
        }
        commit()
    }

    fun importZip(uri: Uri, cancelled: Cancel, progress: Progress) = synchronized(lock) {
        if (ready) return@synchronized
        prepare()
        val seen = mutableSetOf<String>()
        var done = 0L
        ZipInputStream(app.contentResolver.openInputStream(uri)!!.buffered()).use { zip ->
            while (true) {
                checkCancel(cancelled)
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) {
                    require(entry.name == "$archiveDirectory/" && zip.read() == -1) { "Unexpected directory in model archive" }
                    continue
                }
                val name = entry.name.removePrefix("$archiveDirectory/")
                val item = pack.files.find { it.name == name }
                    ?: throw IllegalArgumentException("Unexpected model archive member: ${entry.name}")
                require(seen.add(item.name)) { "Duplicate file ${item.name}" }
                // A previous interrupted import can leave this whole weight staged. Verify the
                // new ZIP entry in place without needing room for a second copy of the weight.
                val staged = File(stage, item.name)
                if (item.matches(staged) { checkCancel(cancelled) }) {
                    var bytes = 0L
                    val digest = digestInput(zip, item.bytes) {
                        bytes += it
                        checkCancel(cancelled)
                        progress(done + bytes, totalBytes)
                    }
                    require(bytes == item.bytes && digest == item.sha256) { "Size or SHA-256 mismatch for ${item.name}" }
                } else {
                    copyModel(item, zip, done, cancelled, progress)
                }
                done += item.bytes
            }
        }
        require(seen.size == pack.files.size) { "The archive is missing required model files" }
        commit()
    }

    fun delete() = synchronized(lock) {
        check(root.deleteRecursively()) { "Could not remove all model files" }
    }

    private val archiveDirectory get() = backend.archiveFolder

    private fun children(tree: Uri, parentId: String): Map<String, String> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        return app.contentResolver.query(uri, columns, null, null, null)!!.use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1)) }
        }
    }

    private fun copyModel(item: ModelFile, input: java.io.InputStream, done: Long, cancelled: Cancel, progress: Progress) {
        val partial = File(stage, item.name + ".part")
        checkSpace(item.bytes - partial.length())
        var size = 0L
        partial.outputStream().use { output ->
            boundedCopy(input, output, item.bytes) {
                size += it
                checkCancel(cancelled)
                progress(done + size, totalBytes)
            }
        }
        finishFile(item, partial, cancelled)
    }

    private fun finishFile(item: ModelFile, partial: File, cancelled: Cancel) {
        if (!item.matches(partial) { checkCancel(cancelled) }) {
            partial.delete()
            throw IOException("Size or SHA-256 mismatch for ${item.name}")
        }
        publish(partial, File(stage, item.name))
    }

    private fun checkSpace(bytes: Long) {
        require(root.usableSpace >= maxOf(0, bytes) + 16L * 1024 * 1024) { "Insufficient space for the model" }
    }

    private fun prepare() {
        check(stage.isDirectory || stage.mkdirs()) { "Cannot create private model storage" }
        val outstanding = pack.files.sumOf {
            val installed = File(stage, it.name).length()
            val partial = File(stage, it.name + ".part").length()
            (it.bytes - maxOf(installed, partial)).coerceAtLeast(0)
        }
        checkSpace(outstanding)
    }

    private fun writeStamp(dir: File) {
        val marker = File(dir, ".verified.new")
        marker.writeText(requireNotNull(pack.stamp(dir)))
        publish(marker, File(dir, ".verified"))
    }

    private fun commit() {
        writeStamp(stage)
        // The live pack is immutable. Only an already-invalid installation can reach this point.
        if (modelDir.exists()) check(modelDir.deleteRecursively()) { "Cannot replace damaged model" }
        publish(stage, modelDir)
    }

    private fun openDownload(source: URL, offset: Long): HttpURLConnection {
        var url = source
        repeat(8) {
            require(url.protocol == "https") { "Model server redirected to an insecure URL" }
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (offset != 0L) conn.setRequestProperty("Range", "bytes=$offset-")
            try {
                when (val status = conn.responseCode) {
                    200, 206 -> return conn
                    301, 302, 303, 307, 308 -> url = URL(url, requireNotNull(conn.getHeaderField("Location")))
                    else -> throw IOException("Model server returned HTTP $status")
                }
            } catch (e: Exception) {
                conn.disconnect()
                throw e
            }
            conn.disconnect()
        }
        throw IOException("Too many model download redirects")
    }

    companion object {
        private val lock = Any()
        private fun checkCancel(cancelled: Cancel) {
            if (cancelled()) throw OperationCanceledException("Install or verification cancelled")
        }
    }
}
