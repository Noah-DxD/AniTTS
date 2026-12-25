package dev.animetts.tts

import dev.animetts.tts.NavigationVariations.Context
import dev.animetts.tts.NavigationVariations.Style
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class NavigationLibraryTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = NavigationPackArchive.Identity("profile", "a".repeat(64), "参照です。", "FISH",
        "model", "config", "ja-JP", 100, 100, 44100, .8f, .8f, "{}")
    private val source = "右折してください。"

    private fun records(text: String = source) = NavigationVariations.forText(text).flatMap { word ->
        (1..2).map { take ->
            val file = folder.newFile()
            file.writeBytes(ByteArray(200 + word.style.ordinal * 20) { (take + 2 * word.style.ordinal).toByte() })
            NavigationLibrary.Recording(text, word, take, file)
        }
    }

    private fun fixture(): File = folder.newFile().also { NavigationLibrary.write(it, id, records()) }

    @Test fun literalSemanticsAreInvariantAcrossWordings() {
        val cases = listOf(
            "およそ１．５キロメートル先、左折してください。" to "およそ１．５キロメートル先、左折して",
            "あと50m先、右から２番目の車線を使用してランプに進みます。" to "あと50m先、右から２番目の車線を使用してランプに",
            "左車線をキープしてください。" to "左車線をキープして",
            "左折して、続いて、次の信号を右折してください。" to "左折して、続いて、次の信号を右折して",
            "まもなく目的地は右側です。" to "まもなく目的地は右側",
            "試験乙高速道路の１２番出口から出てください。" to "試験乙高速道路の１２番出口から出て",
            "ラウンドアバウトの第３番目の出口から出てください。" to "ラウンドアバウトの第３番目の出口から出て",
            "南東へ進みます。" to "南東へ",
            "すぐに右方向です。" to "すぐに右方向",
            "約300メートル先、Uターンしてください。" to "約300メートル先、Uターンして",
            NavigationCatalog.HERE_OBSERVED to "百五十メートル進んだ後、左折して、再び左車線を通行",
        )
        for ((text, prefix) in cases) {
            val words = NavigationVariations.forText(text)
            assertEquals(text, 4, words.map { it.text }.distinct().size)
            assertTrue(text, words.all { it.text.startsWith(prefix) })
            assertEquals(text, words.first().text)
        }
        for (text in listOf("右折しないでください。", "右折ですか？", "左右どちらかに進んでください。", "Turn left.")) {
            assertEquals(listOf(text), NavigationVariations.forText(text).map { it.text })
        }
    }

    @Test fun encouragementNeverAnnouncesArrivalEarlyAndTurnsKeepDirection() {
        val approach = NavigationVariations.forText("まもなく目的地は左側です。")
        assertTrue(approach.all { "まもなく目的地は左側" in it.text && "お疲れ" !in it.text })
        assertTrue(NavigationVariations.forText("目的地に到着しました。").any { "お疲れさま" in it.text })
        for (side in listOf("右", "左")) {
            val words = NavigationVariations.forText("あと３０m先、${side}折します。")
            assertEquals(4, words.size)
            assertTrue(words.all { it.text.startsWith("あと３０m先、$side") })
            assertTrue(words.any { it.text.endsWith("${side}に曲がってね。") })
        }
    }

    @Test fun exhaustiveDistanceDirectionLaneAndExitMatrix() {
        for (d in listOf("50m", "３００メートル", "1.25km", "０．８キロメートル")) {
            for (q in listOf("", "およそ", "あと", "約")) for (side in listOf("右", "左")) {
                for (n in 1..10) {
                    for (stem in listOf("${side}から${n}番目の車線を使用してランプに進んで",
                        "${side}折して", "ラウンドアバウトの第${n}番目の出口から出て")) {
                        val prefix = "$q${d}先、$stem"
                        val words = NavigationVariations.forText("${prefix}ください。")
                        assertEquals(prefix, 4, words.size)
                        assertTrue(prefix, words.all { it.text.startsWith(prefix) })
                    }
                }
            }
        }
    }

    @Test fun rejectsMislabelledWordingDuplicateAudioAndWrongIdentity() {
        val file = fixture()
        val previous = file.readBytes()
        val rows = records()
        val wrong = rows.first().copy(wording = NavigationVariations.Wording(Style.ORIGINAL, "左折してください。"))
        for (bad in listOf(listOf(wrong), rows + rows.first(), listOf(rows.first(), rows[1].copy(pcm = rows.first().pcm)))) {
            assertThrows(IllegalArgumentException::class.java) { NavigationLibrary.write(file, id, bad) }
            assertArrayEquals(previous, file.readBytes())
        }
        for (bad in listOf(id.copy(profileId = "other"), id.copy(topP = .7f), id.copy(transcript = "別の声"),
            id.copy(speed = 110), id.copy(modelRevision = "other"), id.copy(profileSettings = "{\"x\":1}"))) {
            assertThrows(IllegalArgumentException::class.java) { NavigationLibrary.open(file, bad) }
        }
    }

    @Test fun atomicInstallationBudgetCancellationTamperAndClear() {
        val file = fixture()
        val bytes = file.readBytes()
        val banks = NavigationBanks(folder.newFolder())
        val budget = file.length()
        assertEquals(8, banks.install(bytes.inputStream(), id, budget))
        assertEquals(budget, banks.bytes())
        assertNull(banks.lookup(source, id) { true })
        assertNull(banks.lookup("左折してください。", id) { false })
        assertEquals("右折してね。", banks.lookup(source, id) { false }!!.first)
        assertThrows(IllegalArgumentException::class.java) { banks.install(bytes.inputStream(), id, budget - 1) }
        for (at in listOf(20, 45, bytes.lastIndex)) {
            val bad = bytes.copyOf()
            bad[at] = (bad[at].toInt() xor 1).toByte()
            assertThrows(IllegalArgumentException::class.java) { banks.install(bad.inputStream(), id, budget) }
            assertNotNull(banks.lookup(source, id) { false })
        }
        val library = NavigationLibrary.open(file, id)
        val take = library.candidates(source).last()
        RandomAccessFile(file, "rw").use { it.seek(take.offset); it.write(99) }
        assertThrows(IllegalArgumentException::class.java) { library.read(take) }
        banks.clear(id.profileId)
        assertEquals(0L, banks.bytes())
        assertNull(banks.lookup(source, id) { false })
    }

    @Test fun styleAndTakeRotateWithoutPredictionSideEffects() {
        val bank = NavigationLibrary.open(fixture(), id)
        val choices = bank.candidates(source)
        val delivery = KaorukoDelivery()
        val selected = List(8) { delivery.choose(choices, Context.ROUTINE).also(delivery::delivered) }
        assertEquals(8, selected.map { it.sha256 }.distinct().size)
        assertEquals(4, selected.take(4).map { it.wording.text }.distinct().size)
        assertTrue(selected.zipWithNext().none { it.first.wording.text == it.second.wording.text })
        assertEquals(Style.ENCOURAGING, KaorukoDelivery().choose(choices, Context.ADVANCE).wording.style)
        assertEquals(Style.GENTLE, KaorukoDelivery().choose(choices, Context.ARRIVAL).wording.style)
        assertEquals(Context.URGENT, NavigationVariations.context("５０メートル先、左折します。"))
        val urgent = KaorukoDelivery()
        repeat(15) { assertNotEquals(Style.ENCOURAGING,
            urgent.choose(choices, Context.URGENT).also(urgent::delivered).wording.style) }
    }

    @Test fun predictionsExpireInvalidateAndConfirmOnceInOrder() {
        var now = 100L
        val bank = NavigationLibrary.open(fixture(), id)
        val predictor = PredictiveNavigation(bank) { now }
        predictor.begin(1)
        assertFalse(predictor.anticipate(1, 0, "左折", 200))
        assertTrue(predictor.anticipate(1, 0, source, 200))
        assertTrue(predictor.anticipate(1, 0, source, 200))
        assertNull(predictor.confirm(1, 0, "左折してください。", id))
        assertFalse(predictor.anticipate(1, 0, source, 200))
        assertTrue(predictor.anticipate(1, 1, source, 200))
        now = 200
        assertNull(predictor.confirm(1, 1, source, id))
        assertTrue(predictor.anticipate(1, 2, source, 300))
        predictor.begin(2)
        assertNull(predictor.confirm(1, 2, source, id))
        assertFalse(predictor.anticipate(1, 2, source, 300))
        assertTrue(predictor.anticipate(2, 1, source, 300))
        assertTrue(predictor.anticipate(2, 2, source, 300))
        assertNull(predictor.confirm(2, 2, source, id.copy(audioHash = "b".repeat(64))))
        val hit = predictor.confirm(2, 2, source, id)!!
        assertEquals(Style.GENTLE, hit.first.wording.style)
        assertEquals(1, hit.first.number)
        assertArrayEquals(bank.read(hit.first), hit.second)
        assertNull(predictor.confirm(2, 1, source, id))
        assertNull(predictor.confirm(2, 2, source, id))
    }
}
