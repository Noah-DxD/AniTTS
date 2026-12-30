package dev.animetts.benchmark

import dev.animetts.tts.NavigationPackArchive
import org.json.JSONObject
import java.io.File

/**
 * Library steps for an engine that renders outside this program, such as Irodori-TTS.
 * Pass identity.json, rendered.jsonl, the work folder and the output. Every row of rendered.jsonl has "text", "take",
 * "reading" and "file", a 44.1 kHz mono PCM16 WAV. Without checks this stages the recordings for the speech check
 * and lists those with unusable audio in rejected.jsonl. With the checks of exactly these recordings it writes the Opus library.
 */
object RenderedVoicePack {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size in 4..5) { "Pass identity.json, rendered.jsonl, work folder, output and optionally checks.jsonl" }
        val json = JSONObject(File(args[0]).readText().removePrefix("\uFEFF"))
        val identity = NavigationPackArchive.identity(json.optJSONObject("identity") ?: json)
        require(identity.backend != "FISH") { "Fish recordings are made by VoiceBank" }
        val list = File(args[1])
        val rows = list.readLines().filter { it.isNotBlank() }.map {
            val row = JSONObject(it)
            RenderedVoice(row.getString("text"), row.getInt("take"), row.getString("reading"),
                list.absoluteFile.resolveSibling(row.getString("file")))
        }
        val work = File(args[2])
        val output = File(args[3])
        if (args.size == 5) {
            require(!output.exists()) { "Choose a new output file" }
            val batch = VoiceBatch.rendered(work, identity, rows)
            batch.load()
            batch.requireChecks(File(args[4]))
            batch.pack(output, opus = true)
            println("Packed ${batch.tasks.size} recordings of ${rows.distinctBy { it.text }.size} instructions")
            return
        }
        check(output.mkdirs()) { "Choose a new output folder" }
        val problems = rows.associateWith { row ->
            runCatching { VoiceBatch.rendered(work, identity, listOf(row)).load() }.exceptionOrNull()
        }
        File(output, "rejected.jsonl").writeText(rows.filter { problems[it] != null }.joinToString("") {
            JSONObject().put("text", it.text).put("take", it.take).put("reason", problems[it]?.message).toString() + "\n"
        })
        val usable = rows.filter { problems[it] == null }
        val recordings = File(output, "recordings.jsonl")
        if (usable.isEmpty()) recordings.writeText("")
        else review(VoiceBatch.rendered(work, identity, usable).apply { load() }, recordings, File(output, "waves"))
        println("Staged ${usable.size} recordings, ${rows.size - usable.size} with unusable audio")
    }
}
