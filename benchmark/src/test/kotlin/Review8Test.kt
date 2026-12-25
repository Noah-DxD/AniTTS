package dev.animetts.tts

import dev.animetts.tts.NavigationVariations.Context
import dev.animetts.tts.NavigationVariations.Style
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class Review8Test {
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

    @Test fun lateCueAfterMiss() {
        val p = PredictiveNavigation(NavigationLibrary.open(fixture(), id)) { 1L }
        p.begin(1)
        assertTrue(p.anticipate(1,1,source,100))
        assertFalse(p.anticipate(1,2,"左折してください。",100))
        assertNull(p.confirm(1,2,"左折してください。",id))
        assertNull(p.confirm(1,1,source,id))
    }
    @Test fun shortDistance() {
        assertEquals(Context.URGENT, NavigationVariations.context("およそ 50 メートル先、、左方向です"))
    }
}
