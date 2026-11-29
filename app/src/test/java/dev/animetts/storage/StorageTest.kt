package dev.animetts.storage

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class StorageTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun modelSizesAndDigestsDetectMissingTruncatedAndChangedFiles() {
        val dir = temporary.newFolder()
        val file = File(dir, "test.onnx").apply { writeText("graph") }
        val pack = ModelPack("""{"repo":"owner/repo","revision":"abc","path":"int8","files":[{"name":"test.onnx","bytes":5,"sha256":"${digestFile(file)}"}]}""")
        var counted = 0
        assertTrue(pack.verify(dir) { counted += it })
        assertEquals(5, counted)
        assertNotNull(pack.stamp(dir))
        file.writeText("grapH")
        assertFalse(pack.verify(dir) {})
        file.writeText("g")
        assertNull(pack.stamp(dir))
        assertFalse(pack.verify(dir) {})
        assertTrue(file.delete())
        assertFalse(pack.verify(dir) {})
    }

    @Test fun conditioningRequiresIntactChecksumMatchingAudioAndModel() {
        val file = temporary.newFile()
        val books = Array(10) { book -> intArrayOf(book, book + 1, if (book == 0) 4095 else 1023) }
        ReferenceTokens.write(file, "revision", "reference", books)
        val loaded = ReferenceTokens.read(file, "revision", "reference")!!
        assertTrue(books.indices.all { books[it].contentEquals(loaded[it]) })
        assertNull(ReferenceTokens.read(file, "new-model", "reference"))
        assertNull(ReferenceTokens.read(file, "revision", "different-audio"))
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes.last() + 1).toByte()
        file.writeBytes(bytes)
        assertNull(ReferenceTokens.read(file, "revision", "reference"))
        file.writeBytes(bytes.copyOf(17))
        assertNull(ReferenceTokens.read(file, "revision", "reference"))
    }

    @Test fun resumedArchiveChecksIncomingBytesBeforeReusingStagedWeight() {
        val staged = temporary.newFile().apply { writeText("known-good-weight") }
        val bytes = staged.readBytes()
        var observed = 0
        assertEquals(digestFile(staged), digestInput(bytes.inputStream(), bytes.size.toLong()) { observed += it })
        assertEquals(bytes.size, observed)
        bytes[0] = 0
        assertNotEquals(digestFile(staged), digestInput(bytes.inputStream(), bytes.size.toLong()) {})
        assertThrows(IllegalArgumentException::class.java) { digestInput(bytes.inputStream(), 2) {} }
    }

    @Test fun profileArchiveRoundTripPreservesOriginalReferenceTranscriptPictureSettingsAndTokens() {
        val source = temporary.newFile().apply { writeBytes(byteArrayOf(0x55, 0x12)) }
        val image = temporary.newFile().apply { writeBytes(byteArrayOf(0x33)) }
        val tokens = temporary.newFile()
        ReferenceTokens.write(tokens, "rev", digestFile(source), Array(10) { intArrayOf(it) })
        val meta = JSONObject().put("format", 1).put("name", "Kaoruko")
            .put("transcript", "ここです。\n次は？").put("audioHash", digestFile(source))
            .put("imageHash", digestFile(image)).put("settings", JSONObject().put("speed", 1.1))
        val packed = ByteArrayOutputStream()
        ProfileBundle.pack(packed, meta, source, image, tokens)
        val dir = temporary.newFolder()
        val imported = ProfileBundle.unpack(ByteArrayInputStream(packed.toByteArray()), dir)
        assertEquals(meta.getString("transcript"), imported.getString("transcript"))
        assertEquals(1.1, imported.getJSONObject("settings").getDouble("speed"), 0.0)
        assertArrayEquals(source.readBytes(), File(dir, "reference.audio").readBytes())
        assertArrayEquals(image.readBytes(), File(dir, "picture").readBytes())
        assertNotNull(ReferenceTokens.read(File(dir, "conditioning.bin"), "rev", imported.getString("audioHash")))
    }

    @Test fun archivesRejectCorruptReferenceAndUnrecognizedPaths() {
        val source = temporary.newFile().apply { writeText("changed") }
        val meta = JSONObject().put("format", 1).put("audioHash", "different")
        val packed = ByteArrayOutputStream()
        ProfileBundle.pack(packed, meta, source, null, null)
        assertThrows(IllegalArgumentException::class.java) {
            ProfileBundle.unpack(packed.toByteArray().inputStream(), temporary.newFolder())
        }
        val invalid = ByteArrayOutputStream()
        ZipOutputStream(invalid).use {
            it.putNextEntry(ZipEntry("../outside"))
            it.write(7)
            it.closeEntry()
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProfileBundle.unpack(invalid.toByteArray().inputStream(), temporary.newFolder())
        }
        assertFalse(File(temporary.root, "outside").exists())
    }

    @Test fun referenceSignalHandlesQuietMonoAndRejectsSilence() {
        val amplified = ReferenceSignal.normalize(floatArrayOf(0f, -0.1f, 0.05f))
        assertArrayEquals(floatArrayOf(0f, -0.95f, 0.475f), amplified, 0.00001f)
        assertThrows(IllegalArgumentException::class.java) { ReferenceSignal.normalize(FloatArray(44100)) }
        assertThrows(IllegalArgumentException::class.java) { ReferenceSignal.normalize(floatArrayOf(Float.NaN)) }
    }

    @Test fun resamplerPreservesDurationAndSuppressesOutOfBandContent() {
        val input = FloatArray(48000) { sin(2 * PI * 220 * it / 48000).toFloat() }
        val result = ReferenceSignal.resample(input, 48000)
        assertEquals(44100, result.size)
        val error = (100 until 44000).map { abs(result[it] - sin(2 * PI * 220 * it / 44100)) }.average()
        assertTrue("Mean error $error", error < 0.001)
        val high = FloatArray(96000) { sin(2 * PI * 38000 * it / 96000).toFloat() }
        val filtered = ReferenceSignal.resample(high, 96000)
        assertTrue((100 until 44000).maxOf { abs(filtered[it]) } < 0.03f)
    }
}
