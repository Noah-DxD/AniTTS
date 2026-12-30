package dev.animetts.tts

import dev.animetts.tts.NavigationVariations.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.io.SequenceInputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Phase10LibraryTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = NavigationPackArchive.Identity("profile", "a".repeat(64), "参照です。", "FISH",
        "model", "config", "ja-JP", 100, 100, 44100, .8f, .8f, "{}")
    private val raw = "およそ 50 メートル先、、左方向です"
    private val changed = id.copy(temperature = .5f)
    private var clock = 10L

    private fun fixture(source: String = raw, shift: Int = 0) = folder.newFile().also { f ->
        val word = NavigationVariations.forText(source).first()
        NavigationLibrary.write(f, id, (1..2).map { n ->
            NavigationLibrary.Recording(source, word, n,
                folder.newFile().apply { writeBytes(ByteArray(200) { (n + shift).toByte() }) })
        })
    }

    @Test fun cueProgressRequiresActualEventOfCurrentRouteAndIdentity() {
        val p = PredictiveNavigation(NavigationLibrary.open(fixture(), id)) { clock }
        p.begin(3)
        assertTrue(p.anticipate(3, 1, raw, 90))
        assertFalse(p.anticipate(3, 2, "missing", 90))
        assertNull(p.confirm(2, 2, raw, id))
        assertNull(p.confirm(3, 2, raw, changed))
        assertNotNull(p.confirm(3, 1, raw, id))
        assertTrue(p.anticipate(3, 2, raw, 90))
        assertTrue(p.anticipate(3, 4, raw, 90))
        assertNull(p.confirm(3, 3, raw, id)) // no reservation even though present in bank
        assertFalse(p.anticipate(3, 3, raw, 90))
        assertNull(p.confirm(3, 2, raw, id))
        assertNotNull(p.confirm(3, 4, raw, id))
        p.begin(4)
        assertTrue(p.anticipate(4, 1, raw, 90))
        assertTrue(p.anticipate(4, 2, raw, 20))
        clock = 21
        assertNull(p.confirm(4, 2, raw, id))
        assertNull(p.confirm(4, 1, raw, id))
    }

    @Test fun contextHasAnExactMetricBoundaryWithoutChangingRawKeys() {
        for (distance in listOf("約５０ｍ", " あと　５０　メートル ", "およそ 50 m ", "五十㍍", "0.05 km",
                "０．０５０ ＫＭ", "0.049㎞", "０．０５ キロメートル", "およそ\u00a05\u00a0メートル")) {
            assertEquals(distance, Context.URGENT, NavigationVariations.context(distance + "先、、左方向です"))
        }
        for (distance in listOf("約 51 ｍ", "５０．１メートル", "0.051km", "1㎞", "５１ Ｍ", "50 キロ", "50 マイル", "５０")) {
            assertEquals(distance, Context.ADVANCE, NavigationVariations.context(distance + "先、右折します"))
        }
        val lib = NavigationLibrary.open(fixture(), id)
        assertEquals(2, lib.candidates(raw).size)
        assertTrue(lib.candidates(raw.replace(" ", "")).isEmpty())
        assertTrue(lib.candidates(raw.replace("50", "５０")).isEmpty())
        assertTrue(lib.candidates(raw.replace("、、", "、")).isEmpty())
    }

    @Test fun preRouteOffersAreExactScopeBoundAndRotateOnlyAfterPlayback() {
        val banks = NavigationBanks(folder.newFolder()) { clock }
        assertNull(banks.scope(id))
        val file = fixture()
        file.inputStream().use { banks.install(it, id) }
        val scope = banks.scope(id)!!
        assertNull(banks.prefetch(raw.replace("50", "51"), id, scope))
        assertNull(banks.prefetch(raw, changed, scope))
        assertNull(banks.prefetch(raw, id, "wrong"))
        val one = banks.prefetch(raw, id, scope)!!
        assertEquals(44100, one.rate)
        assertEquals(200L, one.bytes)
        assertEquals(scope, one.scope)
        repeat(5) {
            val again = banks.prefetch(raw, id, scope)!!
            assertEquals(one.token, again.token)
            assertArrayEquals(one.pcm, again.pcm)
        }
        assertFalse(banks.played(raw, changed, scope, one.token))
        assertFalse(banks.played(raw, id, "wrong", one.token))
        assertFalse(banks.played(raw + "。", id, scope, one.token))
        assertFalse(banks.played(raw, id, scope, "forged"))
        assertTrue(banks.played(raw, id, scope, one.token))
        assertFalse(banks.played(raw, id, scope, one.token))
        val two = banks.prefetch(raw, id, scope)!!
        assertFalse(one.pcm.contentEquals(two.pcm))
        clock += 600_001
        assertFalse(banks.played(raw, id, scope, two.token))
        val next = banks.prefetch(raw, id, scope)!!
        assertArrayEquals(two.pcm, next.pcm)
        fixture(shift = 3).inputStream().use { banks.install(it, id) }
        assertNotEquals(scope, banks.scope(id))
        assertFalse(banks.played(raw, id, scope, next.token))
        assertNull(banks.prefetch(raw, id, scope))
        banks.clear()
        assertNull(banks.prefetch(raw, id, scope))
    }

    // On a long leg Maps asks again before the end. An offer nobody asks for still ends after ten minutes.
    @Test fun askingAgainExtendsTheOfferWithoutRotatingUnplayedAudio() {
        val banks = NavigationBanks(folder.newFolder()) { clock }
        fixture().inputStream().use { banks.install(it, id) }
        val scope = banks.scope(id)!!
        val first = banks.prefetch(raw, id, scope)!!
        assertEquals(clock + 600_000L, first.expiresAtMs)
        clock = first.expiresAtMs - 1
        val copy = banks.prefetch(raw, id, scope)!!
        assertEquals(first.token, copy.token)
        assertArrayEquals(first.pcm, copy.pcm)
        assertEquals(clock + 600_000L, copy.expiresAtMs)
        clock = copy.expiresAtMs
        assertNull(banks.prefetch(raw, id, scope, copy.token))
        assertFalse(banks.played(raw, id, scope, copy.token))
        val renewed = banks.prefetch(raw, id, scope)!!
        assertNotEquals(first.token, renewed.token)
        assertArrayEquals(first.pcm, renewed.pcm)
        assertTrue(banks.played(raw, id, scope, renewed.token))
    }

    @Test fun invalidOrUnfinishedReplacementPreservesOldBank() {
        val root = folder.newFolder()
        val banks = NavigationBanks(root)
        val bytes = fixture().readBytes()
        banks.install(bytes.inputStream(), id)
        val scope = banks.scope(id)!!
        for (bad in listOf(bytes.copyOf(bytes.size - 1), bytes + 1.toByte(),
                bytes.clone().also { it[it.lastIndex] = 0 }, bytes.clone().also { it[40] = 1 })) {
            assertThrows(IllegalArgumentException::class.java) { banks.install(bad.inputStream(), id) }
            assertNotNull(banks.prefetch(raw, id, scope))
            assertEquals(1, root.listFiles()!!.size)
        }
        val short = bytes.inputStream()
        assertThrows(IllegalArgumentException::class.java) { banks.install(short, id, bytes.size - 1L) }
        assertEquals(400, short.available()) // fails before writing PCM
    }

    @Test fun preparationTimeoutIsBoundedAndSeparateFromOtherSkips() {
        val item = NavigationPreparationItem(raw)
        assertTrue(item.timeoutMs() > 90_000)
        assertEquals(300_000L, item.copy(text = raw.repeat(100)).timeoutMs())
        assertEquals(45_000L, item.copy(context = "turn").timeoutMs())
        val stats = NavigationPreparationProgress().checked(wasSkipped = true, timedOut = true)
            .checked(wasSkipped = true).checked()
        assertEquals(2, stats.skipped)
        assertEquals(1, stats.timeouts)
    }

    /** Opt in for a real, fully verified >4 GiB stream. No sparse files or large in-memory bank. */
    @Test fun importedPcmCrossesBoth32BitBoundaries() {
        assumeTrue(System.getenv("ANV2_LARGE_TEST") == "1")
        val count = 1650
        val clip = ByteArray(44100 * 60)
        fun sample(n: Int): ByteArray {
            ByteBuffer.wrap(clip).putInt(n)
            return clip
        }
        val index = ByteArrayOutputStream()
        DataOutputStream(index).use { out ->
            val json = id.json().toString().toByteArray()
            out.writeInt(json.size)
            out.write(json)
            out.writeInt(count)
            for (n in 1..count) {
                val text = "試験$n"
                out.writeUTF(text)
                out.writeInt(1)
                out.writeUTF("ORIGINAL")
                out.writeUTF(text)
                out.writeInt(1)
                out.writeInt(clip.size)
                out.write(sample(n).voiceDigest())
            }
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use { out ->
            out.writeInt(NavigationLibrary.MAGIC)
            out.writeInt(index.size())
            out.write(index.toByteArray().voiceDigest())
            index.writeTo(out)
        }
        val bulk = object : InputStream() {
            var n = 1
            var pos = 0
            override fun read(): Int = error("Bulk read expected")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (n > count) return -1
                if (pos == 0) sample(n)
                val size = minOf(len, clip.size - pos)
                clip.copyInto(b, off, pos, pos + size)
                pos += size
                if (pos == clip.size) { pos = 0; n++ }
                return size
            }
        }
        val root = folder.newFolder()
        val bank = NavigationBanks(root)
        val start = System.nanoTime()
        SequenceInputStream(ByteArrayInputStream(header.toByteArray()), bulk).use {
            assertEquals(count, bank.install(it, id))
        }
        val actual = bank.bytes()
        assertEquals(header.size() + count.toLong() * clip.size, actual)
        val reopened = NavigationBanks(root)
        for (n in listOf(1, 820, count)) {
            val item = reopened.prefetch("試験$n", id, reopened.scope(id)!!)!!
            assertArrayEquals(sample(n), item.pcm)
        }
        println("Verified $actual bytes in " + (System.nanoTime() - start) / 1e9 + " s")
    }
}
