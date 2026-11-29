package dev.animetts.engine.pocket

import org.junit.Assert.assertEquals
import org.junit.Test

class PocketTextTest {
    @Test fun keepsDistancesDirectionsAndStreetNames() {
        assertEquals("320メートル先,右折してください.", PocketText.normalize("３２０メートル先、右折してください。"))
        assertEquals("3.2 km先,左折してroute A12へ.", PocketText.normalize("３．２　ｋｍ先、左折してｒｏｕｔｅ Ａ１２へ"))
        assertEquals("m57号へ.", PocketText.normalize("ｍ５７号へ"))
    }

    @Test fun appliesCheckpointPunctuationAndWhitespaceRules() {
        assertEquals("スーパー! 次の交差点へ?", PocketText.normalize("『ス～パ〜！』、\n次の交差点へ？"))
        assertEquals("a,b,c.", PocketText.normalize("a;b；c、"))
        assertEquals("駅 西口.", PocketText.normalize("  駅\u0085\t（西口）　"))
        assertEquals("止まれ…", PocketText.normalize("【止まれ…】"))
        assertEquals("次へ.»", PocketText.normalize("次へ、 »"))
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsAnEmptyPreparedPrompt() {
        PocketText.normalize("　『♪』 ＃")
    }
}
