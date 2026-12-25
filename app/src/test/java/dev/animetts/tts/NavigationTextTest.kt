package dev.animetts.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTextTest {
    @Test
    fun contextualStreetClauseRetainsTheExactNameAndDirection() {
        val instruction = requireNotNull(NavigationText.parse("３００ ｍ先，試験甲通りを右折してください．"))
        assertEquals("300メートル先、試験甲通りを右折してください。", instruction.text)
        val (distance, street) = instruction.segments
        assertEquals(NavigationDistance("300", NavigationUnit.METRES), distance.distance)
        assertEquals("300メートル先、", distance.text)
        assertEquals("試験甲通り", (street as NavigationSegment.Dynamic).name)
        assertEquals("試験甲通りを右折してください。", street.text)
        assertEquals(NavigationManeuver.TURN_RIGHT, street.maneuver)
        assertEquals(NavigationNameKind.STREET, street.kind)
        val left = requireNotNull(NavigationText.parse("300メートル先、試験甲通りを左折してください。"))
        assertNotEquals(street.context, (left.segments.last() as NavigationSegment.Dynamic).context)
    }

    @Test
    fun numbersAreExactAndPreserveUnitsAndFractionalDigits() {
        val numericCases = mapOf(
            "十" to "10", "七十六" to "76", "三百二十" to "320", "一千二百三十四" to "1234",
            "五百" to "500", "百一" to "101", "千" to "1000", "零" to "0", "〇" to "0",
            "０．８０" to "0.80", "一・五" to "1.5", "二点〇五" to "2.05", "303.125" to "303.125",
        )
        for ((written, exact) in numericCases) {
            val result = requireNotNull(NavigationText.parse("${written}km先、左折してください。"))
            assertEquals(written, NavigationDistance(exact, NavigationUnit.KILOMETRES), result.segments.first().distance)
            assertEquals("${exact}キロメートル先、左折してください。", result.text)
        }
        val approx = requireNotNull(NavigationText.parse("およそ 1キロメートル 先、左方向です。"))
        assertEquals("およそ1キロメートル先、左方向です。", approx.text)
        assertTrue(requireNotNull(approx.segments.first().distance).approximate)
        assertNotEquals(approx.text, NavigationText.parse("1キロメートル 先、左方向です。")?.text)
        assertNotEquals(
            NavigationText.parse("1キロメートル先、左折してください。")?.text,
            NavigationText.parse("1000メートル先、左折してください。")?.text,
        )
    }

    @Test
    fun keepsBothConsecutiveManeuversAndTheirOriginalBreaks() {
        val names = "この先、試験甲通りを四百五十メートル進み、例示甲交差点で左折して、次の信号を右折してください。"
        val result = requireNotNull(NavigationText.parse(names))
        assertEquals("この先、試験甲通りを450メートル進み、例示甲交差点で左折して、次の信号を右折してください。", result.text)
        assertEquals(
            listOf(NavigationManeuver.STRAIGHT, NavigationManeuver.TURN_LEFT, NavigationManeuver.TURN_RIGHT),
            result.segments.mapNotNull { it.maneuver },
        )
        assertEquals(listOf("試験甲通り", "例示甲交差点"), result.segments.filterIsInstance<NavigationSegment.Dynamic>().map { it.name })
        assertEquals("450", result.segments[1].distance?.value)
        val separate = requireNotNull(NavigationText.parse("右折です。 次の信号を左折してください。"))
        assertEquals(listOf("右折です。", "次の信号を左折してください。"), separate.segments.map { it.text })
        val withConnector = requireNotNull(NavigationText.parse("右折して、続いて、次の信号を左折してください。"))
        assertEquals(3, withConnector.segments.size)
        assertEquals("続いて、", withConnector.segments[1].text)
    }

    @Test
    fun detectsRoadNumbersMotorwaysAndDestinationsWithoutRewritingNames() {
        val original = "右方向です。国道９９９号を進んでください。試験甲高速道路に入ってください。目的地のＡＢ 試験甲駅に到着しました。"
        val result = requireNotNull(NavigationText.parse(original))
        assertEquals(original, result.text)
        val dynamic = result.segments.filterIsInstance<NavigationSegment.Dynamic>()
        assertEquals(listOf("国道９９９号", "試験甲高速道路", "ＡＢ 試験甲駅"), dynamic.map { it.name })
        assertEquals(
            listOf(NavigationNameKind.ROAD_NUMBER, NavigationNameKind.MOTORWAY, NavigationNameKind.DESTINATION),
            dynamic.map { it.kind },
        )
        assertEquals(NavigationManeuver.ENTER_MOTORWAY, dynamic[1].maneuver)
        assertEquals(NavigationManeuver.ARRIVE, dynamic[2].maneuver)
        assertEquals(
            "試験地区",
            (NavigationText.parse("400ｍ先、試験地区方面へ進んでください。")?.segments?.last() as NavigationSegment.Dynamic).name,
        )
    }

    @Test
    fun keepsRoundaboutExitAndItsOriginalWording() {
        for (exit in 1..10) {
            val input = "ラウンドアバウトの第${exit}番目の出口から出てください。"
            val result = requireNotNull(NavigationText.parse(input))
            assertEquals(input, result.text)
            val segment = result.segments.single() as NavigationSegment.Fixed
            assertEquals(exit, segment.exitNumber)
            assertEquals(NavigationManeuver.TAKE_EXIT, segment.maneuver)
        }
        val variant = requireNotNull(NavigationText.parse("環状交差点で十番出口から出てください。"))
        assertEquals("環状交差点で10番出口から出てください。", variant.text)
        assertEquals(10, (variant.segments.single() as NavigationSegment.Fixed).exitNumber)
        val appStyle = requireNotNull(NavigationText.parse("100メートル 先、環状交差点に入って下さい。そのご、出口は 3番目です。"))
        assertEquals(3, (appStyle.segments.last() as NavigationSegment.Fixed).exitNumber)
    }

    @Test
    fun formatsWithoutAnExplicitPauseStayOneClause() {
        val result = requireNotNull(NavigationText.parse("３０ｍ先を左折してください"))
        assertEquals("30メートル先を左折してください。", result.text)
        assertEquals(1, result.segments.size)
        assertEquals(NavigationManeuver.TURN_LEFT, result.segments.single().maneuver)
        val examples = listOf("すぐに左折してください。", "まもなく右折してください。", "200メートル進んでください。")
        for (text in examples) assertEquals(text, NavigationText.parse(text)?.text)
    }

    @Test
    fun uncertainOrMixedContentFallsBackWithoutPartialInterpretation() {
        val unsupported = listOf(
            "", "  ", "会話の途中で、右折してくださいと言いました。", "右折してください。でもこれは例です。",
            "試験甲通りで左折しないでください。", "もし試験甲通りなら右折してください。",
            "300メートル先、右折するか左折してください。", "同じ道を進んでくださいと言われた。",
            "300メートル先、右折してください。明日は雨です。", "その後、右折してください。",
            "300メートル先、", "100メートル先、200メートル先、右折してください。",
            "100メートル先、左折して。", "右折してください。。", "300メートル先、、左折してください。",
            "左折してください。\n右折してください。", "Turn left in 100 metres.",
            "1,000メートル先、右折してください。", "1.2.3km先、右折してください。",
            "1.0001km先、右折してください。", "十百メートル先、左折してください。",
            "-10メートル先、左折してください。", "010メートル先、右折してください。",
            "約300メートル先、左折してください。", "ラウンドアバウトの11番目の出口から出てください。",
            "試験甲通りを例示甲線を450メートル進んでください。", "試験甲通りで例示甲線を左折してください。",
            "試験甲駅から試験乙駅方面へ進んでください。", "目的地の近くに住んでいる人に到着しました。",
            "見知らぬ場所を右折してください。", "学校に到着しました。", "モールのチラシには「右折してください」と書いてあります。",
            "あ".repeat(257),
        )
        for (text in unsupported) assertNull(text, NavigationText.parse(text))
    }

    @Test
    fun acceptsEveryGeneratedCompletePhraseAndKeepsModularCoverageBounded() {
        val categories = NavigationCatalog.Category.entries.toSet()
        val essential = NavigationCatalog.phrases(categories, NavigationCatalog.DistanceCoverage.ESSENTIAL)
        val common = NavigationCatalog.phrases(categories, NavigationCatalog.DistanceCoverage.COMMON)
        val extended = NavigationCatalog.phrases(categories, NavigationCatalog.DistanceCoverage.EXTENDED)
        for (pack in listOf(essential, common, extended)) {
            assertEquals(pack.size, pack.toSet().size)
            for (phrase in pack) assertEquals(phrase, NavigationText.parse(phrase)?.text)
        }
        assertTrue(extended.size in 60..150)
        assertTrue(common.containsAll(essential))
        assertTrue(extended.containsAll(common))
        assertTrue(NavigationCatalog.phrases(emptySet(), NavigationCatalog.DistanceCoverage.COMMON).isEmpty())
        val fragments = NavigationCatalog.fragments(categories, NavigationCatalog.DistanceCoverage.COMMON)
        val modular = requireNotNull(NavigationText.parse("３２０m 先、右折してください。"))
        assertFalse(modular.text in common)
        assertTrue(modular.segments.first().text in fragments)
        assertTrue(modular.segments.last().text in common)
        assertNotNull(NavigationText.parse("200メートル 先、左方向です。"))
    }
}
