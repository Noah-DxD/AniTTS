package dev.animetts.benchmark

import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Reuse the exact payloads of already checked, non-overlapping packs. With "--approved list.json"
 * after the output, only the listed payload digests are kept. */
object CombineVoicePacks {
    @JvmStatic fun main(args: Array<String>) {
        val approved = if (args.getOrNull(2) != "--approved") null else
            JSONArray(File(args[3]).readText()).let { list -> (0 until list.length()).map(list::getString).toSet() }
        val packs = args.drop(if (approved == null) 2 else 4)
        require(packs.size >= if (approved == null) 2 else 1) { "Pass identity.json, new output.anv and at least two input packs" }
        val json = JSONObject(File(args[0]).readText().removePrefix("\uFEFF"))
        val id = NavigationPackArchive.identity(json.optJSONObject("identity") ?: json)
        val dest = File(args[1])
        require(!dest.exists()) { "Choose a new output file" }
        val inputs = packs.map { NavigationLibrary.open(File(it), id, verifyAll = true) }
        NavigationLibrary.combine(dest, inputs, approved)
        dest.inputStream().buffered().use { source ->
            NavigationLibrary.choices(id, source).forEach {
                println("${it.edition} ${it.instructions} instructions ${it.recordings} recordings ${it.bytes} bytes")
            }
        }
    }
}
