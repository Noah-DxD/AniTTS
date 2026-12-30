package dev.animetts.tts

import dev.animetts.tts.NavigationVariations.Context
import dev.animetts.tts.NavigationVariations.Style
import dev.animetts.tts.NavigationVariations.Variety
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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

    private fun compressedFixture(): File {
        val rows = records().take(2).map { r ->
            val payload = ByteArray(72)
            "OggS".toByteArray().copyInto(payload)
            payload[26] = 1
            payload[27] = 19
            "OpusHead".toByteArray().copyInto(payload, 28)
            payload[37] = 1
            payload[payload.lastIndex] = r.number.toByte()
            r.copy(opus = folder.newFile().apply { writeBytes(payload) })
        }
        return folder.newFile().also { NavigationLibrary.write(it, id, rows) }
    }

    @Test fun playbackScopeChangesOnRestartAndIdenticalReplacementButNeverOnFailedImport() {
        val pack = fixture()
        val root = folder.newFolder()
        val first = NavigationBanks(root)
        pack.inputStream().use { first.install(it, id) }
        val digest = first.scope(id)!!
        val session = first.playbackScope(id)!!
        val issued = first.prefetch(source, id, digest)!!
        assertEquals(session, first.playbackScope(id))

        val restarted = NavigationBanks(root)
        val reopened = restarted.playbackScope(id)!!
        assertEquals(digest, restarted.scope(id))
        assertNotEquals(session, reopened)
        assertFalse(restarted.played(source, id, digest, issued.token))
        assertNull(restarted.prefetch(source, id, digest, issued.token))
        val valid = restarted.prefetch(source, id, digest)!!
        assertThrows(IllegalArgumentException::class.java) {
            pack.inputStream().use { restarted.install(it, id, pack.length() - 1) }
        }
        assertEquals(reopened, restarted.playbackScope(id))
        assertEquals(valid.token, restarted.prefetch(source, id, digest, valid.token)!!.token)
        pack.inputStream().use { restarted.install(it, id) }
        assertEquals(digest, restarted.scope(id))
        assertNotEquals(reopened, restarted.playbackScope(id))
        assertNull(restarted.prefetch(source, id, digest, valid.token))
        assertFalse(restarted.played(source, id, digest, valid.token))
    }

    @Test fun invalidConsumedAndExpiredUrisDoNotDecodeOrReserveAudio() {
        var decodes = 0
        var now = 123L
        val banks = NavigationBanks(folder.newFolder(), OpusDecoder { data, n ->
            decodes++
            ByteArray(n) { data.last() }
        }) { now }
        compressedFixture().inputStream().use { banks.install(it, id) }
        val digest = banks.scope(id)!!
        val issued = banks.prefetch(source, id, digest)!!
        val reads = decodes
        assertNull(banks.prefetch(source, id, digest, "wrong"))
        assertEquals(reads, decodes)
        assertTrue(banks.played(source, id, digest, issued.token))
        assertNull(banks.prefetch(source, id, digest, issued.token))
        assertEquals(reads, decodes)
        val next = banks.prefetch(source, id, digest)!!
        assertFalse(issued.pcm.contentEquals(next.pcm))
        now = next.expiresAtMs
        assertNull(banks.prefetch(source, id, digest, next.token))
        assertEquals(reads + 1, decodes)
        assertNotEquals(next.token, banks.prefetch(source, id, digest)!!.token)
    }

    @Test fun askingAgainExtendsTheSameOfferButOpeningItDoesNot() {
        var now = 123L
        val banks = NavigationBanks(folder.newFolder(), OpusDecoder { data, n -> ByteArray(n) { data.last() } }) { now }
        compressedFixture().inputStream().use { banks.install(it, id) }
        val digest = banks.scope(id)!!
        val first = banks.prefetch(source, id, digest)!!
        now += 550_000L
        assertEquals(first.expiresAtMs, banks.prefetch(source, id, digest, first.token)!!.expiresAtMs)
        val again = banks.prefetch(source, id, digest)!!
        assertEquals(first.token, again.token)
        assertArrayEquals(first.pcm, again.pcm)
        assertEquals(now + 600_000L, again.expiresAtMs)
        now = first.expiresAtMs + 1
        assertTrue(banks.played(source, id, digest, first.token))
    }

    @Test fun inFlightDecodeDoesNotBlockMissOrReviveAReplacedBank() {
        val opus = compressedFixture()
        val root = folder.newFolder()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val banks = NavigationBanks(root, OpusDecoder { data, n ->
            if (Thread.currentThread().name == "cold-decoder") {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            ByteArray(n) { data.last() }
        })
        fun install() = opus.inputStream().use { banks.install(it, id) }
        install()
        val scope = banks.scope(id)!!
        val pool = Executors.newSingleThreadExecutor { Thread(it,"cold-decoder") }
        val control = Executors.newSingleThreadExecutor()
        try {
            val cold = pool.submit<LibraryOffer?> { banks.prefetch(source,id,scope) }
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            control.submit {
                assertNull(banks.prefetch(source+"?",id,scope))
                val ticket = banks.prefetch(source,id,scope)!!
                assertTrue(banks.played(source,id,scope,ticket.token))
                install()
                assertEquals(scope,banks.scope(id))
                assertFalse(banks.played(source,id,scope,ticket.token))
            }.get(3,TimeUnit.SECONDS)
            release.countDown()
            assertNull(cold.get(3,TimeUnit.SECONDS))
            assertNotNull(banks.prefetch(source,id,scope))
        } finally {
            release.countDown()
            pool.shutdownNow()
            control.shutdownNow()
        }
    }

    @Test fun decodePastTicketDeadlineCannotBeDelivered() {
        val opus = compressedFixture()
        var now = 100L
        val banks = NavigationBanks(folder.newFolder(), OpusDecoder { data, n ->
            now += 600_000L
            ByteArray(n) { data.last() }
        }) { now }
        opus.inputStream().use { banks.install(it,id) }
        assertNull(banks.prefetch(source,id,banks.scope(id)!!))
    }

    @Test fun compressedBankRequiresDecoderPreservesBudgetAndSurvivesRestart() {
        val opus = compressedFixture()
        val root = folder.newFolder()
        val decoder = OpusDecoder { data, n -> ByteArray(n) { data.last() } }
        val banks = NavigationBanks(root, decoder)
        val old = fixture()
        old.inputStream().use { banks.install(it, id) }
        val scope = banks.scope(id)
        for (invalid in listOf<OpusDecoder?>(null, OpusDecoder { _, _ -> ByteArray(0) })) {
            assertThrows(IllegalArgumentException::class.java) {
                opus.inputStream().use { NavigationBanks(root, invalid).install(it, id) }
            }
        }
        val broken = opus.readBytes().also { it[it.lastIndex] = 42 }
        assertThrows(IllegalArgumentException::class.java) { banks.install(broken.inputStream(), id) }
        assertEquals(scope, NavigationBanks(root).scope(id))
        assertEquals(2, opus.inputStream().use { banks.install(it, id, opus.length()) })
        val restarted = NavigationBanks(root, decoder)
        val predicted = PredictiveNavigation(NavigationLibrary.open(opus, id), decoder) { 1L }
        predicted.begin(1L)
        assertTrue(predicted.anticipate(1L, 1L, source, 20L))
        assertNotNull(predicted.confirm(1L, 1L, source, id))
        val next = restarted.scope(id)!!
        assertNotEquals(scope, next)
        assertTrue(restarted.details(id)!!.compressed)
        assertNull(restarted.prefetch(source, id, scope!!))
        assertNull(restarted.preview(id, "別の案内"))
        val preview = restarted.preview(id, source)
        val hit = restarted.prefetch(source, id, next)!!
        assertArrayEquals(preview, hit.pcm)
        assertEquals(hit.token, restarted.prefetch(source, id, next)!!.token)
        assertTrue(restarted.played(source, id, next, hit.token))
        assertFalse(hit.pcm.contentEquals(restarted.prefetch(source, id, next)!!.pcm))
        restarted.clear(id.profileId)
        assertNull(restarted.scope(id))
    }

    @Test fun recoveryDropsOnlyStagedFilesAndReopensTheLastPublishedPackOffline() {
        val root = folder.newFolder()
        val first = NavigationBanks(root)
        val installed = fixture()
        installed.inputStream().use { first.install(it, id) }
        val before = first.scope(id)!!
        val pcm = first.preview(id, source)!!
        val stream = object : java.io.FilterInputStream(installed.inputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (available() <= pcm.size) throw java.io.IOException("Interrupted import")
                return super.read(b, off, minOf(len, available() - pcm.size))
            }
        }
        assertThrows(java.io.IOException::class.java) {
            stream.use { first.install(it, id) }
        }
        assertEquals(1, root.listFiles()!!.size)
        val staged = File.createTempFile(".bank-", ".part", root)
        staged.writeBytes(installed.readBytes().copyOf(31))
        val unpublished = File(root, ".bank--123.part").also { installed.copyTo(it) }
        val unrelated = File(root, ".bank-note.part").apply { writeText("keep") }
        val directory = File(root, ".bank-1.part").apply { mkdir() }
        val restart = NavigationBanks(root)
        repeat(2) { restart.discardInterruptedImports() }
        assertFalse(staged.exists())
        assertFalse(unpublished.exists())
        assertEquals("keep", unrelated.readText())
        assertTrue(directory.isDirectory)
        assertEquals(installed.length(), restart.bytes())
        assertEquals(before, restart.scope(id))
        assertArrayEquals(pcm, restart.preview(id, source))
    }

    @Test fun smallerEditionsRetainEveryExactKeyAndMatchTheDisplayedSize() {
        val pack = fixture()
        val choices = pack.inputStream().use { NavigationLibrary.choices(id, it) }
        assertEquals(listOf(1,2,3,8), choices.map { it.recordings })
        assertEquals(pack.length(), choices.last().bytes)
        val root = folder.newFolder()
        val banks = NavigationBanks(root)
        for (option in choices.reversed() + choices) {
            pack.inputStream().use { assertEquals(option.recordings, banks.install(it, id, option.bytes, option)) }
            assertEquals(option.bytes, banks.bytes())
            val saved = NavigationLibrary.open(File(root, "profile.anv"), id, verifyAll = true)
            assertEquals(listOf(source), saved.sources)
            assertTrue(saved.candidates(source).take(2).all { it.wording.style == Style.ORIGINAL })
            assertEquals(option.recordings, saved.candidates(source).size)
            val before = banks.scope(id)
            assertThrows(IllegalArgumentException::class.java) {
                pack.inputStream().use { banks.install(it, id, option.bytes - 1, option) }
            }
            assertEquals(before, banks.scope(id))
        }
    }

    @Test fun compactImportRejectsAChangedFileAndCorruptEvenDiscardedAudio() {
        val pack = compressedFixture()
        val choice = pack.inputStream().use { NavigationLibrary.choices(id, it).first() }
        val banks = NavigationBanks(folder.newFolder(), OpusDecoder { data, n -> ByteArray(n) { data.last() } })
        fun install(bytes: ByteArray) = banks.install(bytes.inputStream(), id, choice.bytes, choice)
        val raw = pack.readBytes()
        assertEquals(1, install(raw))
        val scope = banks.playbackScope(id)!!
        assertEquals(choice.bytes, banks.bytes())
        val corrupt = raw.copyOf().also { it[it.lastIndex] = 4 }
        for (bad in listOf(corrupt, raw + byteArrayOf(1), fixture().readBytes())) {
            assertThrows(IllegalArgumentException::class.java) { install(bad) }
            assertEquals(scope, banks.playbackScope(id))
        }
        assertThrows(java.io.EOFException::class.java) { install(raw.copyOf(raw.size - 1)) }
        assertEquals(scope, banks.playbackScope(id))
    }

    @Test fun combineDisjointPacksPreservesPayloadsAndRejectsOverlapsAndMixedFormats() {
        val first = NavigationLibrary.open(fixture(), id)
        val alternate = "左折してください。"
        val other = folder.newFile()
        val changed = records(alternate).take(1).onEach { it.pcm.writeBytes(ByteArray(202) { 43 }) }
        NavigationLibrary.write(other, id, changed)
        val second = NavigationLibrary.open(other, id)
        val combined = folder.newFile()
        NavigationLibrary.combine(combined, listOf(first,second))
        val full = NavigationLibrary.open(combined, id, verifyAll = true)
        assertEquals(9, full.recordings)
        assertArrayEquals(changed.single().pcm.readBytes(), full.read(full.candidates(alternate).single()))
        val original = combined.readBytes()
        for (bad in listOf(first,NavigationLibrary.open(compressedFixture(),id))) {
            assertThrows(IllegalArgumentException::class.java) { NavigationLibrary.combine(combined,listOf(first,bad)) }
            assertArrayEquals(original, combined.readBytes())
        }
        val option = combined.inputStream().use { NavigationLibrary.choices(id,it).first() }
        val compact = combined.inputStream().use { NavigationLibrary.stage(folder.newFile(), id, it, option.bytes, option) }
        assertEquals(full.sources, compact.sources)
        assertEquals(2, compact.recordings)
    }

    @Test fun combineKeepsOnlyApprovedRecordingsAndNeedsEveryOneOfThem() {
        val pack = NavigationLibrary.open(fixture(), id)
        val source = pack.sources.first()
        val kept = pack.candidates(source).first()
        val chosen = folder.newFile()
        NavigationLibrary.combine(chosen, listOf(pack), setOf(kept.sha256))
        val result = NavigationLibrary.open(chosen, id, verifyAll = true)
        assertTrue(source in result.sources)
        for (text in result.sources) assertTrue(result.candidates(text).all { it.sha256 == kept.sha256 })
        assertArrayEquals(pack.read(kept), result.read(result.candidates(source).first()))
        val before = chosen.readBytes()
        for (bad in listOf(setOf(kept.sha256, "0".repeat(64)), emptySet()))
            assertThrows(Exception::class.java) { NavigationLibrary.combine(chosen, listOf(pack), bad) }
        assertArrayEquals(before, chosen.readBytes())
    }

    @Test fun globalBudgetSubtractsOtherProfilesAndDoesNotEvictThem() {
        val root = folder.newFolder()
        val banks = NavigationBanks(root)
        val first = fixture()
        val other = id.copy(profileId = "other")
        val second = folder.newFile().also { NavigationLibrary.write(it, other, records()) }
        val total = first.length() + second.length()
        first.inputStream().use { banks.install(it, id, total) }
        assertThrows(IllegalArgumentException::class.java) {
            second.inputStream().use { banks.install(it, other, total - 1) }
        }
        second.inputStream().use { banks.install(it, other, total) }
        first.inputStream().use { banks.install(it, id, total) }
        assertEquals(total, banks.bytes())
        banks.clear(id.profileId)
        assertEquals(second.length(), banks.bytes())
        assertNotNull(banks.scope(other))
    }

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

    private val lanes = Regex("(右|左|中央)の?車線|(右|左)側の? ([2-9]) 車線|(右|左)から ([2-9]) 番目の車線")
    private fun distances(text: String) = Regex("([0-9.]+) ?(m|メートル|キロ)").findAll(text)
        .map { it.groupValues[1] + it.groupValues[2].replace("メートル", "m") }.toList()
    private fun lanes(text: String) = lanes.findAll(text).map { it.value.replace("の車線", "車線") }.toList()
    /** Sides, headings and exits of the actions themselves, in the order they are spoken. */
    private fun actions(text: String) = Regex("[東西南北]+|右|左|([1-9]) つ目").findAll(lanes.replace(text, "")).map { it.value }.toList()

    @Test fun phrasesKeepDistanceSideLanesAndOrder() {
        val sides = listOf("右", "左")
        val all = sides.flatMap { s ->
            listOf("${s}車線", "${s}側 2 車線", "${s}側 3 車線", "${s}から 2 番目の車線")
        } + "中央車線"
        val targets = sides.flatMap { listOf("${it}方向です", "斜め${it}方向に曲がります", "斜め${it}方向に曲がりランプにはいります") } +
            listOf("出口を出ます", "ランプに進みます", "その道路にはいります", "直進します")
        val actions = targets + all.flatMap { lane -> targets.map { "${lane}を使用して$it" } + "ジャンクションで、${lane}を使用" } +
            sides.flatMap { listOf("${it}折してランプにはいります", "${it}車線を進みます", "${it}側のランプを進みます") } +
            listOf("北", "北東", "東", "南東", "南", "南西", "西", "北西").map { "${it}に進みます" } +
            (1..9).map { "ロータリーの$it つ目の出口を出ます" } +
            listOf("ロータリーから直進します", "ロータリーを出ます", "道なりに進みます", "U ターンします", "左車線を使用、直進します")
        val sources = actions + actions.flatMap { a -> actions.filterIndexed { i, _ -> i % 7 == 0 }.map { "$a、続いて $it" } } +
            listOf("200 メートル", "800 メートル", "1 キロ", "1.5 キロ").flatMap { d -> actions.map { "およそ ${d}先、、$it" } } +
            listOf("1.5キロ", " 800 m", " 1 キロ", " 106 キロ").map { "そのまま$it 進みます".replace("キロ 進", if (it.startsWith(" ")) "キロ 進" else "キロ進") }
        for (source in sources) {
            val words = NavigationVariations.forText(source).map { it.text }
            assertEquals(source, 5, words.distinct().size)
            assertEquals(source, words.first())
            for (text in words) {
                assertEquals(text, distances(source), distances(text))
                assertEquals(text, lanes(source), lanes(text))
                assertEquals(text, actions(source), actions(text))
                if (source.startsWith("およそ")) assertTrue(text, text.startsWith("およそ") || text.startsWith("約 ") || "くらいで" in text)
            }
        }
    }

    @Test fun phrasesNeverAnnounceArrivalEarlyAndIgnoreUnknownSentences() {
        for (side in listOf("右", "左")) {
            for (ending in listOf("目的地です。", "目的地は${side}側です。")) for (lead in listOf("およそ 200 メートル先、、", "${side}方向です、続いて ")) {
                val words = NavigationVariations.forText(lead + ending)
                assertEquals(5, words.size)
                assertTrue(words.all { "目的地" in it.text && "お疲れ" !in it.text && "着いた" !in it.text && "到着" !in it.text })
            }
            val arrived = NavigationVariations.forText("目的地は${side}側です。お疲れ様でした。")
            assertEquals(5, arrived.size)
            assertTrue(arrived.all { side in it.text && "お疲れ" in it.text })
        }
        for (text in listOf("右方向ですか", "右方向です、続いて", "およそ 200 メートル先、、", "そのまま 進みます", "右方向です、続いて 左方向です、続いて 右方向です",
            "国道 1 号線を右方向です", "目的地は左側です、続いて 右方向です", "左側 1 車線を使用して左方向です")) {
            assertTrue(text, NavigationPhrases.forText(text).isEmpty())
        }
    }

    @Test fun acceptsEarlierWordingsButOnlyForTheirOwnInstruction() {
        val straight = "右方向です"
        assertEquals("右の方ですよ", NavigationVariations.find(straight, "WARM", "右の方ですよ")!!.text)
        assertEquals(Style.GENTLE, NavigationVariations.find(straight, "GENTLE", "右方向ですよ。")!!.style)
        assertNull(NavigationVariations.find(straight, "WARM", "左の方ですよ"))
        assertNull(NavigationVariations.find(straight, "DIRECT", "右の方ですよ"))
        assertNull(NavigationVariations.find(straight, "ORIGINAL", "左方向です"))
        assertNull(NavigationVariations.find(straight, "OTHER", "右だよ"))
    }

    private fun mixed(vararg texts: String) = folder.newFile().also { file ->
        NavigationLibrary.write(file, id, texts.flatMap { text ->
            NavigationVariations.forText(text).map { word ->
                val pcm = folder.newFile()
                pcm.writeBytes((id.profileId + word.text).toByteArray().voiceDigest().copyOf(28) + ByteArray(172 + word.style.ordinal * 2))
                NavigationLibrary.Recording(text, word, 1, pcm)
            }
        })
    }

    @Test fun varietyLimitsTheWordingsAndAppliesImmediately() {
        val turn = "右方向です"
        val banks = NavigationBanks(folder.newFolder())
        mixed(turn, "その他です").inputStream().use { banks.install(it, id) }
        assertEquals(1, banks.details(id)!!.varied)
        fun heard(times: Int) = List(times) { banks.lookup(turn, id) { false }!!.first }
        assertEquals(5, heard(5).distinct().size)
        val rich = banks.playbackScope(id)!!
        val held = banks.prefetch(turn, id, banks.scope(id)!!)!!
        banks.variety = Variety.VARIED
        assertNotEquals(rich, banks.playbackScope(id))
        assertFalse(banks.played(turn, id, banks.scope(id)!!, held.token))
        assertEquals(setOf(turn, "右の方ですよ", "右方向に進んでね"), heard(6).toSet())
        val three = heard(6)
        assertEquals(three.take(3), three.drop(3))
        banks.variety = Variety.SIMPLE
        assertEquals(setOf(turn), heard(4).toSet())
        assertEquals(turn, banks.example(id, 3)!!.first)
        banks.variety = Variety.RICH
        assertEquals(rich, banks.playbackScope(id))
        assertEquals(5, List(5) { banks.example(id, it)!!.first }.distinct().size)
    }

    @Test fun preparedInstructionsAheadUseDifferentWordings() {
        val ahead = listOf("200", "300", "400", "500", "600").map { "およそ $it メートル先、、右方向です" }
        val banks = NavigationBanks(folder.newFolder())
        val file = mixed(*ahead.toTypedArray())
        file.inputStream().use { banks.install(it, id) }
        val bank = NavigationLibrary.open(file, id)
        val chosen = ahead.map { source ->
            val pcm = banks.prefetch(source, id, banks.scope(id)!!)!!.pcm
            bank.candidates(source).single { bank.read(it).contentEquals(pcm) }.wording.style
        }
        assertEquals(Style.entries.toSet(), chosen.toSet())
    }

    @Test fun urgentInstructionsStayCloseToTheUsualLength() {
        val takes = NavigationVariations.forText("右方向です、続いて 左方向です").mapIndexed { i, word ->
            NavigationLibrary.Take(word, 1, "$i", if (word.style == Style.GENTLE) 1300 else 1000 + i, 0)
        }
        val delivery = KaorukoDelivery()
        val heard = List(12) { delivery.choose(takes, Context.URGENT).also(delivery::delivered).wording.style }
        assertEquals(Style.entries.toSet() - Style.GENTLE, heard.toSet())
        assertEquals(Style.GENTLE, KaorukoDelivery().choose(takes, Context.ROUTINE).wording.style)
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
