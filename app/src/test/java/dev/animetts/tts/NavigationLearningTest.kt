package dev.animetts.tts

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NavigationLearningTest {
    @get:Rule val folder = TemporaryFolder()
    private val prompt = "百五十メートル進んだ後、左折して、再び左車線を通行します。"
    private val identity = NavigationClipStore.Identity("private-voice", "reference", "FISH", "revision",
        "shared", "ja-JP", 100, 100, 44100, "generation")
    private val key = NavigationLearning.key(identity, prompt, "settings")
    private val pcm = byteArrayOf(21, 0, 5, 0)
    private fun row() = RequestRecord(77, "com.here.app.maps", "ja-JP", "active", "FISH", 100, 100, "FULL",
        prompt, voice = "private-voice", scope = "secret-scope", firstMs = 7, totalMs = 10, source = "Full inference")

    @Test fun cacheKeyEncodingIsByteForByteCompatibleWithLegacyNames() {
        val values = ByteArray(256) { it.toByte() }
        assertEquals(values.joinToString("") { "%02x".format(it) }, values.lowercaseHex())
    }

    @Test fun onlyKnownClientsAreEligibleForDetailedText() {
        assertTrue(NavigationCallers.accepted("com.here.app.maps", false))
        assertTrue(NavigationCallers.accepted("net.osmand.plus", false))
        assertTrue(NavigationCallers.accepted("com.google.android.apps.maps", false))
        assertTrue(NavigationCallers.accepted("app.morphe.android.apps.maps", false))
        assertFalse(NavigationCallers.accepted(null, true))
        assertFalse(NavigationCallers.accepted("com.here.app.maps.spoof", true))
        assertFalse(NavigationCallers.accepted("dev.animetts.probe", false))
        assertTrue(NavigationCallers.accepted("dev.animetts.probe", true))
    }

    @Test fun patchedMapsPackageVisibilityMatchesAllowedCaller() {
        val manifest = listOf(java.io.File("src/main/AndroidManifest.xml"),
            java.io.File("app/src/main/AndroidManifest.xml")).first { it.isFile }.readText()
        assertTrue(manifest.contains("<package android:name=\"app.morphe.android.apps.maps\" />"))
        assertTrue(NavigationCallers.accepted("app.morphe.android.apps.maps", false))
    }

    @Test fun defaultReportOmitsVoiceIdentityTextAndScope() {
        val record = row()
        val exported = record.json().toString()
        listOf(prompt, record.voice, record.scope).forEach { assertFalse(exported.contains(it)) }
        assertEquals(record, RequestRecord.read(JSONObject(record.json(true).toString())))
        assertNull(RequestRecord.read(record.copy(text = null).json(true)).text)
    }

    @Test fun historyPersistsAndClearRevokesInflightAppends() {
        val root = folder.newFolder()
        val history = RequestHistory(root, 2)
        val before = history.epoch
        val rows = List(3) { row().copy(time = it.toLong()) }
        rows.forEach { assertTrue(history.append(it, before)) }
        assertEquals(rows.takeLast(2).reversed(), RequestHistory(root).all())
        history.delete(rows.last().id)
        assertEquals(listOf(rows[1]), history.all())
        history.clear()
        assertFalse(history.append(row(), before))
        assertTrue(RequestHistory(root).all().isEmpty())
    }

    @Test fun preparationRequiresExactTextRateScopeAndDefaultPitch() {
        val a = row()
        val b = a.copy(scope = "faster", speed = 125)
        val distinct = listOf(a, b, a.copy(text = prompt.replace("左折", "右折")))
        val rows = distinct + a + a.copy(text = null) + a.copy(pitch = 75) + a.copy(scope = "")
        assertEquals(distinct, RequestHistory.candidates(rows))
        assertEquals(listOf(a), RequestHistory.candidates(rows, 2))
    }

    @Test fun cancellationFallbackFailureAndOverflowAreNeverLearned() {
        val clips = NavigationClipStore(folder.newFolder())
        val a = row()
        for (r in listOf(a.copy(cancelled = true), a.copy(source = "Offline fallback"), a.copy(error = "PCM"),
            a.copy(firstMs = -1))) {
            val capture = NavigationLearning(key)
            capture.offer(pcm)
            assertFalse(capture.finish(clips, r, 1024) { false })
        }
        val capture = NavigationLearning(key)
        capture.offer(pcm)
        capture.offer(ByteArray(44100 * 60))
        assertFalse(capture.finish(clips, a, Long.MAX_VALUE) { false })
        val revoked = NavigationLearning(key)
        revoked.offer(pcm)
        assertFalse(revoked.finish(clips, a, 4096) { true })
        assertNull(clips.read(key))
    }

    @Test fun learnedPcmIsExactScopedAndContainsNoTextMetadata() {
        val root = folder.newFolder()
        val clips = NavigationClipStore(root)
        val capture = NavigationLearning(key)
        capture.offer(pcm)
        capture.offer(pcm)
        assertTrue(capture.finish(clips, row(), 4096) { false })
        assertFalse(capture.finish(clips, row(), 4096) { false })
        assertArrayEquals(pcm + pcm, clips.read(key))
        assertFalse(root.walk().single { it.extension == "clip" }.readText().contains(prompt))
        for (id in listOf(identity.copy(modelRevision = "other"), identity.copy(profileId = "other"),
                identity.copy(referenceId = "other"), identity.copy(speed = 120), identity.copy(synthesisConfig = "other"),
                identity.copy(settings = "other"), identity.copy(language = "nl-NL"), identity.copy(pitch = 110))) {
            assertNull(clips.read(NavigationLearning.key(id, prompt, "settings")))
        }
        assertNull(clips.read(NavigationLearning.key(identity, prompt, "other")))
        assertNull(clips.read(NavigationLearning.key(identity, prompt.replace("百五十", "五十"), "settings")))
    }

    @Test fun mismatchExplanationsRequireEvidence() {
        val a = row()
        assertNull(RequestHistory.mismatch(a.copy(text = "other"), a))
        assertNull(RequestHistory.mismatch(a.copy(cancelled = true, scope = "other"), a))
        assertEquals("different voice", RequestHistory.mismatch(a, a.copy(scope = "2", voice = "2")))
        assertEquals("different speech speed", RequestHistory.mismatch(a, a.copy(scope = "2", speed = 110)))
        assertEquals("different inference configuration", RequestHistory.mismatch(a, a.copy(scope = "2", config = "arena")))
        val parts = requireNotNull(NavigationText.parse(prompt)).segments
        assertEquals("missing distance clause", navigationMiss(parts.first()))
        assertEquals("missing maneuver clause", navigationMiss(parts.last()))
        val street = NavigationSegment.Dynamic("試験甲通りを右折します。", "試験甲通り", "turn")
        assertEquals("missing named clause", navigationMiss(street))
        assertEquals("unapproved named recording", navigationMiss(street, true))
    }
}
