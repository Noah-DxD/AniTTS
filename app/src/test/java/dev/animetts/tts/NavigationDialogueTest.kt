package dev.animetts.tts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NavigationDialogueTest {
    @get:Rule val folder = TemporaryFolder()

    private val actualMaps = listOf(
        "南に進みます",
        "オンラインに戻ったので、経路が更新されました。",
        "およそ 300 メートル先、、右から 2 番目の車線を使用してランプに進みます",
        "右から 2 番目の車線を使用してランプに進みます",
        "およそ 600 メートル先、、左車線を使用、その道路にはいります",
        "右から2番目の車線を使用してランプに進んでください。",
        "300メートル先、左折してください。",
    )

    @Test fun originalProfileIsByteForByteUnchanged() {
        for (text in actualMaps + listOf("", "  そのまま進む ", "未知の案内です。")) {
            val result = NavigationDialogue.transform(text, "original")
            assertEquals(text, result.text)
            assertFalse(result.changed)
            assertEquals("original profile", result.reason)
        }
    }

    @Test fun actualMapsPhrasesKeepContextInKaorukoDialogue() {
        val expected = mapOf(
            actualMaps[0] to "南へ進んでね。",
            actualMaps[1] to "オンラインに戻ったから、経路を更新したよ。",
            actualMaps[2] to "およそ300メートル先、右から2番目の車線に入って、ランプに進んでね。",
            actualMaps[3] to "右から2番目の車線に入って、ランプに進んでね。",
            actualMaps[4] to "およそ600メートル先、左車線を使って、その道路に入ってね。",
            actualMaps[5] to "右から2番目の車線に入って、ランプに進んでね。",
            actualMaps[6] to "あと300メートルで左に曲がってね。",
        )
        for ((original, dialogue) in expected) {
            val result = NavigationDialogue.transform(original, "kaoruko")
            assertTrue(result.changed)
            assertEquals(dialogue, result.text)
            assertEquals("kaoruko", result.profile)
        }
        val lane = NavigationDialogue.transform(actualMaps[2], "kaoruko")
        assertEquals("lane_ramp_advance", lane.kind)
        for (token in listOf("およそ300", "メートル", "右", "2", "車線", "ランプ")) {
            assertTrue(token, token in lane.text)
        }
    }

    @Test fun profilesTransformIndependentlyWithoutChangingSafetyFields() {
        val laneAdvance = NavigationDialogue.transform(actualMaps[2], "vladilena")
        val laneReminder = NavigationDialogue.transform(actualMaps[3], "vladilena")
        val roadAdvance = NavigationDialogue.transform(actualMaps[4], "vladilena")
        assertEquals("およそ300メートル先、右から2番目の車線を維持し、ランプへ進みます。", laneAdvance.text)
        assertEquals("右から2番目の車線を維持し、ランプへ進みます。", laneReminder.text)
        assertEquals("およそ600メートル先、左車線を使用し、その道路へ進入します。", roadAdvance.text)

        assertEquals("南へ進みますね。", NavigationDialogue.transform(actualMaps[0], "rem").text)
        assertEquals(
            "およそ300メートル先、右から2番目の車線に入ってランプに進んでくださいね。",
            NavigationDialogue.transform(actualMaps[2], "rem").text,
        )
        assertEquals(
            "およそ600メートル先、左車線を使ってその道路に入りましょうね。",
            NavigationDialogue.transform(actualMaps[4], "rem").text,
        )

        assertEquals(
            "およそ600メートル先、左車線を使用してその道路に入ります。",
            NavigationDialogue.transform(actualMaps[4], "custom").text,
        )
        for (profile in listOf("kaoruko", "vladilena", "rem", "custom")) {
            val result = NavigationDialogue.transform(actualMaps[2], profile)
            assertTrue(profile, result.changed)
            for (token in listOf("300", "メートル", "右", "2", "車線", "ランプ")) {
                assertTrue("$profile missing $token: ${result.text}", token in result.text)
            }
        }
    }

    @Test fun coversCoreInstructionCategoriesAndChains() {
        val cases = mapOf(
            "すぐに右折してください。" to ("turn_immediate" to "すぐに右に曲がってね。"),
            "300メートル先、まっすぐ進んでください。" to ("continue_advance" to "あと300メートルまっすぐ進んでね。"),
            "右側をキープしてください。" to ("keep" to "右側をキープして進んでね。"),
            "左に分かれて進んでください。" to ("fork" to "左へ分かれて進んでね。"),
            "ラウンドアバウトの第十番目の出口から出てください。" to ("roundabout" to "ラウンドアバウトの十番目の出口から出てね。"),
            "右折して、続いて、次の信号を左折してください。" to ("turn_chain" to "右に曲がって、続いて左に曲がって。"),
            "右方向です。その先、目的地は右側です" to ("turn_arrival_chain" to "右方向だよ。続いて目的地は右側。"),
            "目的地は右側です。お疲れ様でした" to ("arrival" to "目的地は右側だよ。お疲れ様。"),
            "目的地に到着しました。" to ("arrival_plain" to "目的地に着いたよ。お疲れ様。"),
            "Uターンしてください。" to ("uturn" to "Uターンしてね。"),
            "300メートル先でUターンしてください。" to ("uturn_advance" to "あと300メートルでUターンしてね。"),
            "約300メートル先、左折してください。" to ("turn_advance" to "あと約300メートルで左に曲がってね。"),
        )
        for ((original, expectation) in cases) {
            val result = NavigationDialogue.transform(original, "kaoruko")
            assertEquals(original, expectation.first, result.kind)
            assertEquals(original, expectation.second, result.text)
        }
    }

    @Test fun motorwayRoadAndExitArePreservedOrFallBackWithoutLoss() {
        assertEquals(
            "試験甲高速道路の3番出口を出てね。",
            NavigationDialogue.transform("試験甲高速道路の3番出口を出てください。", "kaoruko").text,
        )
        assertEquals(
            "試験甲高速道路に入って進んでね。",
            NavigationDialogue.transform("試験甲高速道路に入ってください。", "kaoruko").text,
        )
        assertEquals(
            "高速道路を出てね。",
            NavigationDialogue.transform("高速道路を出てください。", "kaoruko").text,
        )
        val distanceWithExit = "300メートル先、高速道路の3番出口を出てください。"
        val result = NavigationDialogue.transform(distanceWithExit, "kaoruko")
        assertEquals(distanceWithExit, result.text)
        assertFalse(result.changed)
        assertTrue(result.reason, result.reason.contains("omitted distance"))

        val rich = listOf(
            "試験甲高速道路を試験甲料金所で出て、その先は一般道です。",
            "高速道路を出ずにそのまま進んでください。",
            "有料道路の料金所を通過してから出口を出てください。",
        )
        for (text in rich) {
            val fallback = NavigationDialogue.transform(text, "kaoruko")
            assertEquals(text, fallback.text)
            assertFalse(fallback.changed)
            assertEquals("unsupported instruction", fallback.reason)
        }
    }

    @Test fun unsupportedOrAmbiguousTextFailsClosedToOriginal() {
        val unsupported = listOf(
            "", "  ", "会話の途中で、右折してくださいと言いました。", "右折してください。でもこれは例です。",
            "300メートル先、右折するか左折してください。", "その後、右折してください。",
            "300メートル先、", "100メートル先、200メートル先、右折してください。",
            "右折してください。。", "左折してください。\n右折してください。",
            "100メートル先、左折して。", "Turn left in 100 metres.",
            "1,000メートル先、右折してください。", "1.2.3km先、右折してください。",
            "ラウンドアバウトの11番目の出口から出てください。",
            "あ".repeat(401),
        )
        for (text in unsupported) {
            val result = NavigationDialogue.transform(text, "kaoruko")
            assertEquals(text, result.text)
            assertFalse(result.changed)
        }
    }

    @Test fun validatorRejectsDroppedOrAddedNavigationInformation() {
        val original = "300メートル先、右から2番目の車線を使用してランプに進みます。"
        val parsed = NavigationDialogue.Parsed(
            "lane_ramp_advance",
            mapOf("distance" to "300", "unit" to "メートル", "lane_side" to "右", "lane" to "2"),
            "ordinal",
        )
        assertEquals(
            "unsafe template omitted ランプ",
            NavigationDialogue.validate(original, "300メートル先、右から2番目の車線に入ってね。", parsed),
        )
        assertEquals(
            "unsafe template changed lane position",
            NavigationDialogue.validate(original, "300メートル先、右の2番目車線を使ってランプに進んでね。", parsed),
        )
        assertEquals(
            "unsafe template added direction",
            NavigationDialogue.validate(original, "300メートル先、右から2番目の車線に入って、左のランプに進んでね。", parsed),
        )
        assertEquals(
            "unsafe template added number",
            NavigationDialogue.validate(original, "300メートル先、右から2番目の車線に入って、3つ目のランプに進んでね。", parsed),
        )
        assertEquals(
            "unsafe template omitted distance",
            NavigationDialogue.validate(original, "右から2番目の車線に入って、ランプに進んでね。", parsed),
        )
    }

    @Test fun normalizationIsBoundedToKnownProfiles() {
        for (profile in listOf("original", "kaoruko", "vladilena", "rem", "custom")) {
            assertEquals(profile, NavigationDialogue.normalizeProfile("  ${profile.uppercase()} "))
        }
        assertEquals("original", NavigationDialogue.normalizeProfile(null))
        assertEquals("original", NavigationDialogue.normalizeProfile("unknown"))
        assertEquals("original", NavigationDialogue.transform("右折してください。", "unknown").profile)
    }

    @Test fun preparedCacheIdentityMustMatchVoiceTextContextAndSettings() {
        val store = NavigationClipStore(folder.newFolder())
        val identity = NavigationClipStore.Identity(
            "private-voice", "reference", "FISH", "revision", "shared", "ja-JP", 100, 100, 44100, "generation",
        )
        val text = "右から2番目の車線に入って、ランプに進んでね。"
        val key = NavigationLearning.key(identity, text, "settings")
        val pcm = byteArrayOf(17, 0, -9, 0)
        assertTrue(store.put(key, NavigationClipStore.Kind.PREPARED, pcm, 4096, "speech", text))
        assertArrayEquals(pcm, store.read(key))
        for (other in listOf(
            identity.copy(profileId = "other"),
            identity.copy(referenceId = "other"),
            identity.copy(modelRevision = "other"),
            identity.copy(synthesisConfig = "other"),
            identity.copy(language = "nl-NL"),
            identity.copy(speed = 120),
            identity.copy(pitch = 110),
            identity.copy(sampleRate = 24000),
            identity.copy(settings = "other"),
        )) {
            assertNull(store.read(NavigationLearning.key(other, text, "settings")))
        }
        assertNull(store.read(NavigationLearning.key(identity, text.replace("右", "左"), "settings")))
        assertNull(store.read(NavigationLearning.key(identity, text, "other-context")))
        assertNotNull(store.read(key))
    }
}
