package dev.animetts.benchmark

import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.NavigationVariations
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

/** Offline ANV3 expansion. The approved JSON array names new payload digests only.
 * The base is immutable and every one of its original takes must survive.
 * "wordings" lists the other wordings of each instruction, and "reword" adds packs that recorded them. */
object ExtendVoicePack {
    @JvmStatic fun main(args: Array<String>) {
        if (args.size == 3 && args[0] == "wordings") return wordings(File(args[1]), File(args[2]))
        if (args.size == 5 && args[0] == "reword") return reword(File(args[1]), File(args[2]).absoluteFile, File(args[3]), strings(args[4]).map(::File))
        val index = args.firstOrNull() == "index"
        require(if (index) args.size in 3..4 else args.size == 7 && args[0] == "merge" &&
            args[3] == "--approved" && args[5] == "--files") {
            "Use index BASE.anv INDEX.jsonl [identity.json] or merge BASE.anv OUTPUT.anv --approved LIST.json --files FILES.json"
        }
        val file = File(args[1])
        val output = File(args[2]).absoluteFile
        require(!output.exists()) { "Choose a new output file" }
        val id = if (index && args.size == 4) {
            val json = JSONObject(File(args[3]).readText().removePrefix("\uFEFF"))
            NavigationPackArchive.identity(json.optJSONObject("identity") ?: json)
        } else file.inputStream().buffered().use(NavigationLibrary::identity)
        val base = NavigationLibrary.open(file, id, verifyAll = true)
        require(base.compressed) { "Expected ANV3" }
        output.parentFile.mkdirs()
        val work = Files.createTempDirectory(output.parentFile.toPath(), ".extend-").toFile()
        try {
            val stage = File(work, "result")
            if (index) {
                stage.bufferedWriter().use { writer ->
                    // A payload may be shared by multiple source keys. List every association.
                    for (source in base.sources) for (take in base.candidates(source)) {
                        writer.appendLine(JSONObject().put("source", source).put("sentence", take.wording.text)
                            .put("style", take.wording.style.name).put("take", take.number)
                            .put("key", take.sha256).toString())
                    }
                }
            } else {
                merge(base, strings(args[4]).toSet(), strings(args[6]).map(::File), work, stage)
            }
            Files.move(stage.toPath(), output.toPath())
        } finally { work.deleteRecursively() }
    }

    private fun wordings(sources: File, output: File) {
        val rows = sources.readLines().filter { it.isNotBlank() }.map { JSONObject(it).getString("source") }.distinct()
        output.writeText(rows.flatMap { source ->
            NavigationVariations.forText(source).filter { it.style != NavigationVariations.Style.ORIGINAL }.map {
                JSONObject().put("source", source).put("style", it.style.name).put("sentence", it.text).toString() + "\n"
            }
        }.joinToString(""))
    }

    /** Every recording in [files] has passed its checks. All of them must reach the output, and all of the base must stay. */
    private fun reword(file: File, output: File, list: File, files: List<File>) {
        require(!output.exists()) { "Choose a new output file" }
        val uses = list.readLines().filter { it.isNotBlank() }.map(::JSONObject)
            .groupBy({ it.getString("sentence") }, { it.getString("source") })
        val base = NavigationLibrary.open(file, file.inputStream().buffered().use(NavigationLibrary::identity), verifyAll = true)
        val work = Files.createTempDirectory(output.parentFile.toPath(), ".extend-").toFile()
        try {
            val added = hashSetOf<String>()
            val modules = files.mapIndexed { i, pack ->
                val bank = NavigationLibrary.open(pack, base.identity, verifyAll = true)
                require(bank.digests.none { it in base.digests } && bank.digests.all(added::add)) { "Repeated recording" }
                val part = File(work, "$i.anv")
                NavigationLibrary.reword(part, bank, uses)
                NavigationLibrary.open(part, base.identity).also {
                    require(it.sources.all { source -> base.candidates(source).isNotEmpty() }) { "Unexpected new instruction" }
                }
            }
            val stage = File(work, "result")
            val result = NavigationLibrary.assemble(stage, listOf(base) + modules)
            check(result.digests == base.digests + added && result.instructions == base.instructions)
            println("${result.instructions} instructions ${result.recordings} recordings ${stage.length()} bytes")
            Files.move(stage.toPath(), output.toPath())
        } finally { work.deleteRecursively() }
    }

    private fun strings(path: String): List<String> {
        val array = JSONArray(File(path).readText().removePrefix("\uFEFF"))
        val rows = List(array.length(), array::getString)
        require(rows.isNotEmpty() && rows.distinct().size == rows.size) { "Expected a nonempty list without duplicates" }
        return rows
    }

    private fun merge(base: NavigationLibrary, approved: Set<String>, files: List<File>, work: File, stage: File) {
        val pending = approved.toMutableSet()
        val original = base.digests
        require(approved.none { it in original }) { "The approval list includes existing recordings" }
        val modules = mutableListOf(base)
        for ((i, file) in files.withIndex()) {
            val bank = NavigationLibrary.open(file, base.identity, verifyAll = true)
            require(bank.compressed) { "Expected ANV3" }
            val keys = bank.digests
            val accepted = keys.intersect(approved)
            if (accepted.isEmpty()) continue
            require(accepted.all { pending.remove(it) }) { "Approved recording occurs in multiple packs" }
            // Reuse the normal verified module assembler, filtering partially approved batches first.
            val selected = if (keys == accepted) bank else {
                val part = File(work, "$i.anv")
                NavigationLibrary.combine(part, listOf(bank), accepted)
                NavigationLibrary.open(part, base.identity)
            }
            require(selected.sources.all { base.candidates(it).isNotEmpty() }) { "Unexpected new instruction" }
            modules.add(selected)
        }
        require(pending.isEmpty()) { "Missing ${pending.size} approved recordings" }
        // assemble rejects conflicting take numbers and verifies all copied streams before publishing.
        val result = NavigationLibrary.assemble(stage, modules)
        check(result.digests == original + approved && result.instructions == base.instructions)
        println("${result.instructions} instructions ${result.recordings} recordings ${stage.length()} bytes")
    }
}
