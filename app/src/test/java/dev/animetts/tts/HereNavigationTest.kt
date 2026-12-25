package dev.animetts.tts

import dev.animetts.tts.NavigationCatalog.Category
import dev.animetts.tts.NavigationCatalog.DistanceCoverage
import dev.animetts.tts.NavigationCatalog.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HereNavigationTest {
    private val observed = "百五十メートル進んだ後、左折して、再び左車線を通行します。"
    private fun parse(text: String) = requireNotNull(NavigationText.parse(text)) { text }

    @Test
    fun observedRequestIsFirstAndRetainsEveryElement() {
        val pack = NavigationCatalog.phrases(Profile.HERE.categories, DistanceCoverage.ESSENTIAL, Profile.HERE)
        assertEquals(observed, pack.first())
        val parsed = parse(observed)
        assertEquals(observed, parsed.text)
        assertEquals(listOf("百五十メートル進んだ後、", "左折して、", "再び左車線を通行します。"), parsed.segments.map { it.text })
        assertEquals(NavigationDistance("150", NavigationUnit.METRES), parsed.segments.first().distance)
        assertEquals(listOf(NavigationManeuver.TURN_LEFT, NavigationManeuver.LANE_LEFT), parsed.segments.mapNotNull { it.maneuver })
    }

    @Test
    fun matchingFormattingVariantsDoNotInventOrDeleteWords() {
        for (text in listOf(
            "150m進んだ後,左折して,再び左車線を通行します.",
            " １５０　ｍ 進んだ後， 左折して， 再び　左車線を通行します． ",
            "一百五十メートル進んだ後、左折して、再び左車線を通行します",
            "一五〇㍍進んだ後、左折して、再び左車線を通行します。",
        )) assertEquals(text, parse(observed), parse(text))

        for (text in listOf(
            observed.replace("百五十", "十五"),
            observed.replace("メートル", "キロメートル"),
            observed.replace("進んだ後", "先"),
            observed.replace("左折", "右折"),
            observed.replace("左車線", "右車線"),
            observed.replace("再び", ""),
            "およそ$observed",
        )) assertNotEquals(text, parse(observed).text, parse(text).text)
        assertEquals("150メートル先、左折してください。", parse("百五十メートル先、左折してください。").text)
        assertEquals("百五十メートル進んだ後、左折します。", parse("150m進んだ後、左折します。").text)
        assertEquals("百五十メートル進んだ後、左折してください。", parse("150m進んだ後、左折してください。").text)
    }

    @Test
    fun decimalAndPlaceValuesRoundTripWithoutRoundingOrUnitConversion() {
        val written = mapOf(
            "0" to "零", "０．０１" to "零点零一", "1.50" to "一点五零", "三・五" to "三点五",
            "１２３４．１２５" to "千二百三十四点一二五", "1010" to "千十", "1111" to "千百十一",
            "9009" to "九千九", "9999" to "九千九百九十九",
        )
        for ((value, kanji) in written) {
            val parsed = parse("${value}km進んだ後、右折します。")
            assertEquals("${kanji}キロメートル進んだ後、右折します。", parsed.text)
            assertEquals(parsed, parse(parsed.text))
        }
        assertEquals(
            NavigationDistance("1.50", NavigationUnit.KILOMETRES, true),
            parse("およそ 1.50㎞進んだ後、左車線を通行します。").segments.first().distance,
        )
        assertNotEquals(parse("1.5km進んだ後、右折します。").text, parse("1.50km進んだ後、右折します。").text)
    }

    @Test
    fun chainedDirectionsRetainOrderAndContext() {
        val chain = parse("１．５km進んだ後、右折して、再び左折して、右車線を通行します．左折します.")
        assertEquals("一点五キロメートル進んだ後、右折して、再び左折して、右車線を通行します。左折します。", chain.text)
        assertEquals(
            listOf(NavigationManeuver.TURN_RIGHT, NavigationManeuver.TURN_LEFT,
                NavigationManeuver.LANE_RIGHT, NavigationManeuver.TURN_LEFT),
            chain.segments.mapNotNull { it.maneuver },
        )
        val compact = parse("３００ｍ進んだ後右折します")
        assertEquals("三百メートル進んだ後右折します。", compact.segments.single().text)
        assertEquals(NavigationManeuver.TURN_RIGHT, compact.segments.single().maneuver)
    }

    @Test
    fun completePreparedManeuverChainUsesOneJoinOnlyWhenAvailable() {
        val parsed = parse(observed)
        val preferred = parsed.preferPreparedTail { it == "左折して、再び左車線を通行します。" }
        assertEquals(2, preferred.segments.size)
        assertEquals(parsed.segments.first(), preferred.segments.first())
        assertEquals(observed, preferred.segments.joinToString("") { it.text })
        assertSame(parsed, parsed.preferPreparedTail { it == "左折して、再び右車線を通行します。" })
        assertSame(parsed, parsed.preferPreparedTail { false })
        assertEquals(3, parsed.segments.size)
    }

    @Test
    fun roadNumbersAndNamesCannotBypassClipReview() {
        val first = parse("国道９９９号を１５０メートル進んだ後、試験甲通りで左折して、再び左車線を通行します。")
        assertEquals("国道９９９号を百五十メートル進んだ後、試験甲通りで左折して、再び左車線を通行します。", first.text)
        val roads = first.segments.filterIsInstance<NavigationSegment.Dynamic>()
        assertEquals(listOf("国道９９９号", "試験甲通り"), roads.map { it.name })
        assertEquals(listOf(NavigationNameKind.ROAD_NUMBER, NavigationNameKind.STREET), roads.map { it.kind })
        assertEquals(NavigationDistance("150", NavigationUnit.METRES), roads.first().distance)
        val second = parse("150メートル進んだ後、試験甲通りを右折して、再び右車線を通行します。")
        assertNotEquals(roads.last().context, (second.segments[1] as NavigationSegment.Dynamic).context)
        for (parsed in listOf(first, second)) {
            assertSame(parsed, parsed.preferPreparedTail { error("A name must go through review") })
        }
    }

    @Test
    fun incompleteAmbiguousAndUnrelatedRequestsFallBackAsAWhole() {
        val unsupported = listOf(
            "150メートル進んだ後。", "右折して、再び。", "150メートル進んだ後、右折して。",
            "１５０ｍ進んだ後、１５ｍ進んだ後、左折します。", "国道１号を150メートル進んだ後。",
            "右折して、再び左車線を通行しません。", "右折して、再び左車線を通行するか決めてください。",
            "右折して、左か右車線を通行します。", "右折して、再び再び右折します。",
            "150メートル進んだ後、右折しますか。", "百五十メートル進んだ後、右折しないで、左折します。",
            "右折して、再び右車線を通行しますと彼は言った。", "再び試験甲通りを左折します。",
            "150メートル進んだ後試験甲通りで左折します。", "百百メートル進んだ後、左折します。",
            "一五十メートル進んだ後、左折します。", "一5〇メートル進んだ後、右折します。",
            "一万メートル進んだ後、左折します。", "１．２．５km進んだ後、左折します。",
            "1,5km進んだ後、右折します。", "1.0010km進んだ後、左折します。",
            "１５０マイル進んだ後、左折します。", "右折して、、再び右車線を通行します。",
        )
        for (text in unsupported) assertNull(text, NavigationText.parse(text))
    }

    @Test
    fun stationaryWeGoShapesKeepImmediateTurnAndNamedRelation() {
        val here = NavigationCatalog.phrases(Profile.HERE.categories, DistanceCoverage.ESSENTIAL, Profile.HERE)
        for (text in listOf("ここで右折します。", "一キロメートル進んだ後、左折します。")) {
            assertTrue(text in here)
            assertEquals(text, parse(text).text)
        }
        val text = "三百メートル進んだ後、Example Streetへ左折します。"
        val named = parse(text).segments.last() as NavigationSegment.Dynamic
        assertEquals("Example Street", named.name)
        assertEquals("Example Streetへ左折します。", named.text)
        assertEquals(NavigationManeuver.TURN_LEFT, named.maneuver)
        assertFalse(named.context == (parse(text.replace("左折", "右折")).segments.last() as NavigationSegment.Dynamic).context)
        assertNull(NavigationText.parse(text.replace("左折します", "左折しないでください")))
    }

    @Test
    fun allProfileTiersAreBoundedReusableAndParseable() {
        for (profile in Profile.entries) {
            var previous = emptyList<String>()
            for (tier in DistanceCoverage.entries) {
                val phrases = NavigationCatalog.phrases(profile.categories, tier, profile)
                val fragments = NavigationCatalog.fragments(profile.categories, tier, profile)
                val all = phrases + fragments
                val pack = NavigationCatalog.items(profile.categories, tier, profile)
                assertEquals(all, pack.map { it.text })
                assertTrue(pack.take(phrases.size).all { it.context == null })
                assertTrue(pack.drop(phrases.size).all { it.context == NavigationSynthesis.FIXED_CONTEXT })
                assertEquals(all.size, all.distinct().size)
                assertTrue(all.containsAll(previous))
                assertEquals(profile == Profile.CUSTOM, all.isEmpty())
                for (phrase in phrases) assertEquals(phrase, parse(phrase).text)
                for (fragment in fragments) {
                    val preceding = if (fragment == "続いて、") "左折して、" else ""
                    val parsed = parse(preceding + fragment + "右折します。")
                    assertEquals(fragment, parsed.segments[parsed.segments.lastIndex - 1].text)
                }
                assertTrue(NavigationCatalog.phrases(emptySet(), tier, profile).isEmpty())
                assertTrue(NavigationCatalog.fragments(emptySet(), tier, profile).isEmpty())
                if (profile == Profile.HERE && tier == DistanceCoverage.ESSENTIAL) assertTrue(all.size <= 32)
                previous = all
            }
        }
        val tier = DistanceCoverage.COMMON
        val all = Category.entries.toSet()
        val osmand = NavigationCatalog.phrases(all, tier, Profile.OSMAND)
        assertTrue(parse("300メートル 先、左方向です。").text in osmand)
        val osmandFragments = NavigationCatalog.fragments(all, tier, Profile.OSMAND)
        assertTrue(parse("およそ 2キロメートル 先、右方向です。").segments.first().text in osmandFragments)
        assertFalse(parse("2キロメートル 先、右方向です。").segments.first().text in osmandFragments)
        assertEquals(NavigationCatalog.phrases(all, tier), NavigationCatalog.phrases(all, tier, Profile.GENERIC))
        assertTrue("右折して、" in NavigationCatalog.fragments(all, tier, Profile.HERE))
        assertTrue("右折して、" in NavigationCatalog.fragments(all, tier, Profile.GENERIC))
    }
}
