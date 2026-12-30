package dev.animetts.tts

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NavigationMakerTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = NavigationPackArchive.Identity("profile", "a".repeat(64), "参照です。", "FISH",
        "model", "config", "ja-JP", 100, 100, 44100, .8f, .8f, "{}")

    private fun take(text: String, value: Int, opus: Boolean = false, size: Int = 400): NavigationLibrary.Recording {
        val pcm = folder.newFile().apply { writeBytes(ByteArray(size) { value.toByte() }) }
        val encoded = if (!opus) null else ByteArray(72).also {
            "OggS".toByteArray().copyInto(it)
            it[26] = 1; it[27] = 19; it[37] = 1; it[71] = value.toByte()
            "OpusHead".toByteArray().copyInto(it, 28)
        }.let { bytes -> folder.newFile().apply { writeBytes(bytes) } }
        return NavigationLibrary.Recording(text, NavigationVariations.forText(text).first(), 1, pcm, encoded)
    }

    @Test fun bundledInstructionsAreDistinctAndExact() {
        val sets = NavigationInstructions.parse(File("src/main/assets/${NavigationInstructions.ASSET}").readText())
        assertEquals(listOf("common", "more"), sets.keys.toList())
        val all = sets.values.flatten()
        assertTrue(all.size in 200..600)
        assertTrue("およそ 300 メートル先、、左方向です" in all)
        for (text in all) {
            assertEquals(text, text.trim())
            assertEquals(text, NavigationVariations.forText(text).first().text)
        }
        assertThrows(IllegalArgumentException::class.java) { NavigationInstructions.parse("## a\n右方向です\n## b\n右方向です\n") }
        assertThrows(IllegalArgumentException::class.java) { NavigationInstructions.parse("右方向です\n") }
    }

    @Test fun approvalBelongsToOneExactTakeAndSurvivesRestart() {
        val file = File(folder.root, "review.json")
        val first = "a".repeat(64)
        val second = "b".repeat(64)
        NavigationReview(file).set(first, true)
        val reopened = NavigationReview(file)
        assertTrue(first in reopened)
        assertFalse(second in reopened)
        reopened.set(first, false)
        assertFalse(first in NavigationReview(file))
        file.writeText("damaged")
        assertFalse(first in NavigationReview(file))
    }

    @Test fun onlyApprovedAudioIsReadyAndUnusualLengthsStandOut() {
        val cue = MakerCue("右方向です", File("x"), false, (1.4 * 88_200).toLong(), "a".repeat(64))
        assertTrue(cue.waiting && !cue.ready && !cue.missing && !cue.oddLength)
        assertTrue(cue.copy(approved = true).ready)
        assertFalse(cue.copy(approved = true, installed = true).ready)
        assertTrue(MakerCue("右方向です", File("x"), false).missing)
        assertTrue(cue.copy(bytes = (0.2 * 88_200).toLong()).oddLength)
        assertTrue(cue.copy(bytes = 9L * 88_200).oddLength)
        assertNull(NavigationMaker.estimatedMs(listOf("右方向です"), null))
        assertEquals(188_000L, NavigationMaker.estimatedMs(listOf("右方向です"), 2f))
    }

    @Test fun extendingKeepsInstalledTakesAndReplacesAtomically() {
        val root = folder.newFolder()
        val banks = NavigationBanks(root)
        val right = "右方向です"
        val left = "左方向です"
        assertEquals(1, banks.extend(id, listOf(take(right, 1)), 100_000) {}.recordings)
        val before = banks.scope(id)
        var committed = false
        val details = banks.extend(id, listOf(take(left, 2)), 100_000) { committed = true }
        assertTrue(committed)
        assertEquals(2, details.instructions)
        assertNotEquals(before, banks.scope(id))
        assertEquals(1.toByte(), banks.preview(id, right)!![0])
        assertEquals(2.toByte(), banks.preview(id, left)!![0])

        val current = banks.scope(id)
        assertThrows(IllegalArgumentException::class.java) { banks.extend(id, listOf(take(right, 3)), 100_000) {} }
        assertThrows(IllegalArgumentException::class.java) { banks.extend(id, listOf(take("直進します", 3)), 900) {} }
        assertThrows(IllegalArgumentException::class.java) { banks.extend(id, listOf(take("直進します", 0)), 100_000) {} }
        assertThrows(IllegalArgumentException::class.java) {
            banks.extend(id.copy(transcript = "別"), listOf(take("直進します", 3)), 100_000) {}
        }
        assertEquals(current, banks.scope(id))
        assertEquals(listOf("profile.anv"), root.list()!!.toList())
    }

    @Test fun extendingACompressedPackKeepsItsAudio() {
        val root = folder.newFolder()
        val banks = NavigationBanks(root, { encoded, size -> ByteArray(size) { encoded.last() } })
        val source = folder.newFile().also { NavigationLibrary.write(it, id, listOf(take("右方向です", 7, opus = true))) }
        source.inputStream().use { banks.install(it, id) }
        assertTrue(banks.details(id)!!.compressed)
        val details = banks.extend(id, listOf(take("左方向です", 2)), 100_000) {}
        assertFalse(details.compressed)
        assertEquals(2, details.instructions)
        assertEquals(7.toByte(), banks.preview(id, "右方向です")!![0])
        assertEquals(listOf("profile.anv"), root.list()!!.toList())
    }
}
