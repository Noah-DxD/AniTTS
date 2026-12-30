package dev.animetts.tts

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Optional private smoke test. Never place voice assets or their identities in the repository. */
class NavigationPilotTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun importRestartConfirmAndFallbackWithoutWeights() {
        val dir = System.getenv("ANITTS_PILOT_DIR")
        assumeTrue(dir != null)
        val pilot = File(requireNotNull(dir))
        val id = NavigationPackArchive.identity(JSONObject(File(pilot, "standard.json").readText()))
        val file = File(pilot, "checked.anv")
        val cues = File(pilot, "checked.txt").readLines().filter { it.isNotBlank() }
        val manifest = File(pilot, "checked.anv.jsonl").readLines().map { JSONObject(it) }
        val approvals = File(pilot, "accepted.jsonl").readLines().map { JSONObject(it) }
        assertEquals(manifest.size, approvals.size)
        assertTrue(cues.size >= 3)
        val root = folder.newFolder()
        val imported = file.inputStream().use { NavigationBanks(root).install(it, id) }
        assertEquals(manifest.size, imported)
        // Simulate process restart. Only the installed file survives.
        val banks = NavigationBanks(root)
        val scope = requireNotNull(banks.scope(id))
        assertNull(banks.scope(id.copy(profileId = "different")))
        assertNull(banks.scope(id.copy(speed = 110)))
        assertNull(banks.prefetch("試験用の未登録案内", id, scope))
        for (cue in cues) {
            val takes = manifest.filter { it.getString("source") == cue }
            assertTrue(takes.size >= 2)
            val heard = mutableSetOf<String>()
            repeat(takes.size) {
                val first = requireNotNull(banks.prefetch(cue, id, scope))
                val retry = requireNotNull(banks.prefetch(cue, id, scope))
                assertEquals(first.token, retry.token)
                assertFalse(banks.played(cue + "。", id, scope, first.token))
                val hash = first.pcm.voiceDigest().lowercaseHex()
                val row = takes.single { it.getString("sha256") == hash }
                val check = approvals.single { it.getString("key") == row.getString("key") }
                assertEquals(hash, check.getString("sha256"))
                assertEquals(row.getString("sentence"), check.getString("sentence"))
                assertTrue(check.getBoolean("passed"))
                assertTrue(heard.add(hash))
                assertTrue(banks.played(cue, id, scope, first.token))
                assertFalse(banks.played(cue, id, scope, first.token))
            }
        }
        banks.clear()
        assertNull(banks.prefetch(cues.first(), id, scope))
    }
}
