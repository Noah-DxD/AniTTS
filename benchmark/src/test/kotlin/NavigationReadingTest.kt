package dev.animetts.tts

import dev.animetts.benchmark.readVoiceSources
import dev.animetts.benchmark.VoiceBatch
import dev.animetts.benchmark.VoiceWorker
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class NavigationReadingTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun headingsAreNotCharactersInNames() {
        for ((kanji, kana) in mapOf("北" to "きた", "東" to "ひがし", "南" to "みなみ", "西" to "にし",
            "北東" to "ほくとう", "北西" to "ほくせい", "南東" to "なんとう", "南西" to "なんせい")) {
            assertEquals(kana, NavigationReading.forFish(kanji))
            for (suffix in listOf("に進みます。", "へ進んでね。", " に 向かってください。", "方向です。")) {
                assertEquals(kana + suffix, NavigationReading.forFish(kanji + suffix))
            }
        }
        for (s in listOf("試験北通りへ進みます。", "北試験駅へ進みます。", "試験北に進みます。",
            "北口です。", "北へ行く例文", "国道００７号", "５１マイル先", "１２３４５車線",
            "1.5車線", "試験七番街", "番地１２３", "試験A5号", "二百百メートル先"))
            assertEquals(s, NavigationReading.forFish(s))
    }

    @Test fun numbersRetainUnitFractionLaneOrdinalExitAndRoadRole() {
        val examples = mapOf(
            "およそ 50 メートル先、、左方向です" to "およそ ごじゅうメートル先、、ひだりほうこうです",
            "北に進みます。８００ｍ先、左折してください。" to "きたに進みます。ハッピャクメートル先、させつしてください。",
            "約１．０５㎞先、右折します。" to "約いちてんぜろごキロメートル先、うせつします。",
            "０．５ km 先" to "ぜろてんごキロメートル 先",
            "六百メートル進んだ後、左折します。" to "ろっぴゃくメートル進んだ後、させつします。",
            "国道９９９号を進んでください。" to "こくどうきゅうひゃくきゅうじゅうきゅうごうを進んでください。",
            "３車線の右から２番目の車線" to "さんしゃせんの右からにばんめの車線",
            "第４番目の出口" to "第よんばんめの出口",
            "１２番出口" to "じゅうにばん出口",
            "300m先、8000m先、3000m先" to "さんびゃくメートル先、はっせんメートル先、さんぜんメートル先"
        )
        for ((written, spoken) in examples) assertEquals(written, spoken, NavigationReading.forFish(written))
    }

    @Test fun phase10ListKeepsSpacesAndRejectsStaleDigestOrDuplicate() {
        val raw = " およそ 50 メートル先、、左方向です　"
        val key = raw.toByteArray().voiceDigest().lowercaseHex().take(16)
        val row = "$key\t$raw"
        val input = folder.newFile()
        for (mode in listOf("prepare", "lookup")) {
            input.writeText("$mode\n$row\n")
            assertEquals(listOf(raw), readVoiceSources(input, "phase10"))
        }
        for (invalid in listOf("lookup\n$row\n$row", "bad\n$row", "lookup\n" + row.trimEnd(),
            "lookup\n" + row.replace("50", "51"), "lookup\n$row\t$raw", "lookup")) {
            input.writeText(invalid)
            assertThrows(IllegalArgumentException::class.java) { readVoiceSources(input, "phase10") }
        }
    }

    @Test fun offlineRenderChangesPromptOnlyAndResumesByReading() {
        val identity = NavigationPackArchive.Identity("test", "a".repeat(64), "テスト", "FISH",
            "model", "config", "ja-JP", 100, 100, 44100, .8f, .8f, "{}")
        val source = "北に進みます。"
        val work = folder.newFolder()
        fun batch() = VoiceBatch(work, identity, listOf(source), 2, 4, "test")
        val batch = batch()
        val prompts = mutableListOf<String>()
        val stats = batch.run(1) {
            object : VoiceWorker {
                override fun render(text: String, seed: Long): ShortArray {
                    prompts.add(text)
                    val rng = Random(seed)
                    return ShortArray(16000) { (rng.nextInt(20000) - 10000).toShort() }
                }
                override fun close() {}
            }
        }
        assertEquals(8, stats.generated)
        assertTrue(prompts.all { it.startsWith("きた") })
        assertTrue(batch.tasks.all { it.text.startsWith("北") && it.reading.startsWith("きた") })
        assertEquals(8, batch().run(1) { error("Fully cached jobs must not initialize inference") }.reused)
        val output = File(folder.root, "test.anv")
        batch.pack(output)
        val banks = NavigationBanks(folder.newFolder())
        output.inputStream().use { banks.install(it, identity) }
        val scope = banks.scope(identity)!!
        assertNull(banks.prefetch("きたに進みます。", identity, scope))
        assertNull(banks.prefetch("南に進みます。", identity, scope))
        val offer = banks.prefetch(source, identity, scope)!!
        assertTrue(banks.played(source, identity, scope, offer.token))
        assertFalse(offer.pcm.contentEquals(banks.prefetch(source, identity, scope)!!.pcm))
    }
}
