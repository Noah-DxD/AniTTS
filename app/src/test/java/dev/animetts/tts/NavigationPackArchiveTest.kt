package dev.animetts.tts

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class NavigationPackArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    private val identity = NavigationPackArchive.Identity(
        profileId = "193e044b-6ec6-4dfd-899c-4872ce41c473",
        audioHash = "9b9af69f2d5e995226dba47c323852b030a8bec93ccdfaf557d3ed08ebcc4aa3",
        transcript = "この先、五百メートルほど直進してください。",
        backend = "FISH",
        modelRevision = "d4190d8a5741586f4e4253ff358e8d5e90c33bb5",
        synthesisConfig = "s1mini-d4190d8-v1-stateful-dac-v1-shared-slow-kv-v1-vocoder-arena-v1",
        language = "ja-JP",
        speed = 100,
        pitch = 100,
        sampleRate = 44100,
        temperature = 0.8f,
        topP = 0.8f,
        profileSettings = "{\"temperature\":0.8,\"topP\":0.8}",
    )

    private fun pcm(magnitude: Int = 1200, count: Int = 800): ByteArray =
        ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (i in 0 until count) putShort((if (i % 2 == 0) magnitude else -magnitude).toShort())
        }.array()

    private fun wave(pcm: ByteArray, rate: Int): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(pcm.size + 36)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
            putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray(Charsets.US_ASCII)); putInt(pcm.size)
        }.array()
        return header + pcm
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun pack(clips: List<Pair<String, ByteArray>> = listOf(
        "南へ進んでね。" to pcm(900),
        "右に曲がって、ランプに進んでね。" to pcm(1500),
    )): ByteArray = ByteArrayOutputStream().also { NavigationPackArchive.write(it, identity, clips) }.toByteArray()

    private fun entries(archive: ByteArray): LinkedHashMap<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                result[entry.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        return result
    }

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray =
        ByteArrayOutputStream().also { buffer ->
            ZipOutputStream(buffer).use { zip ->
                for ((name, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                }
            }
        }.toByteArray()

    private fun rawZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val all = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        for ((name, bytes) in entries) {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val crc = CRC32().apply { update(bytes) }.value.toInt()
            val offset = all.size()
            val local = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x04034b50); putShort(20); putShort(0); putShort(0); putShort(0); putShort(0)
                putInt(crc); putInt(bytes.size); putInt(bytes.size); putShort(nameBytes.size.toShort()); putShort(0)
            }.array()
            all.write(local); all.write(nameBytes); all.write(bytes)
            val header = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x02014b50); putShort(20); putShort(20); putShort(0); putShort(0); putShort(0); putShort(0)
                putInt(crc); putInt(bytes.size); putInt(bytes.size); putShort(nameBytes.size.toShort())
                putShort(0); putShort(0); putShort(0); putShort(0); putInt(0); putInt(offset)
            }.array()
            central.write(header); central.write(nameBytes)
        }
        val centralOffset = all.size()
        all.write(central.toByteArray())
        val end = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06054b50); putShort(0); putShort(0); putShort(entries.size.toShort())
            putShort(entries.size.toShort()); putInt(central.size()); putInt(centralOffset); putShort(0)
        }.array()
        all.write(end)
        return all.toByteArray()
    }

    private fun manualArchive(
        wav: ByteArray,
        pcmBytes: ByteArray,
        fileName: String = "clips/0001.wav",
        id: NavigationPackArchive.Identity = identity,
        manifestMutation: (JSONObject) -> Unit = {},
        extraEntries: List<Pair<String, ByteArray>> = emptyList(),
    ): ByteArray {
        val clip = JSONObject()
            .put("text", "右に曲がって、ランプに進んでね。")
            .put("file", fileName)
            .put("sha256", sha(wav))
            .put("pcmSha256", sha(pcmBytes))
            .put("bytes", wav.size)
            .put("audioMs", pcmBytes.size * 500.0 / id.sampleRate)
        val manifest = JSONObject()
            .put("format", NavigationPackArchive.FORMAT)
            .put("identity", id.json())
            .put("clips", JSONArray().put(clip))
        manifestMutation(manifest)
        return zip(listOf("manifest.json" to manifest.toString().toByteArray(Charsets.UTF_8), fileName to wav) + extraEntries)
    }

    @Test fun roundtripValidatesAndMaterializesExactPcm() {
        val archive = pack()
        val rows = entries(archive)
        assertEquals(setOf("manifest.json", "clips/0001.wav", "clips/0002.wav"), rows.keys)
        val manifest = JSONObject(rows.getValue("manifest.json").toString(Charsets.UTF_8))
        assertEquals(NavigationPackArchive.FORMAT, manifest.getString("format"))
        assertEquals(identity.audioHash, manifest.getJSONObject("identity").getString("audioHash"))
        assertEquals(2, manifest.getJSONArray("clips").length())

        val root = folder.newFolder("imported")
        val count = NavigationPackArchive.materialize(ByteArrayInputStream(archive), identity, 1_000_000) {
            File(root, "entry-${it.hashCode()}.pcm")
        }
        assertEquals(2, count)
        val all = root.listFiles().orEmpty().map(File::readBytes)
        assertEquals(2, all.size)
        assertTrue(all.any { it.contentEquals(pcm(900)) })
        assertTrue(all.any { it.contentEquals(pcm(1500)) })
        assertFalse(root.listFiles().orEmpty().any { it.name.endsWith(".part") || it.name.startsWith(".prepared-backup-") })
    }

    @Test fun everyIdentityFieldIsBoundBeforeMaterialization() {
        val archive = pack()
        val variants = listOf(
            identity.copy(profileId = "other-profile"),
            identity.copy(audioHash = "0".repeat(64)),
            identity.copy(transcript = "別の文章"),
            identity.copy(backend = "QWEN"),
            identity.copy(modelRevision = "other-model"),
            identity.copy(synthesisConfig = "other-config"),
            identity.copy(language = "nl-NL"),
            identity.copy(speed = 120),
            identity.copy(pitch = 110),
            identity.copy(sampleRate = 24000),
            identity.copy(temperature = 0.7f),
            identity.copy(topP = 0.9f),
            identity.copy(profileSettings = "{\"temperature\":0.8,\"topP\":0.7}"),
        )
        for (expected in variants) {
            val root = folder.newFolder()
            val target = File(root, "never-written.pcm")
            val error = assertThrows(IllegalArgumentException::class.java) {
                NavigationPackArchive.materialize(ByteArrayInputStream(archive), expected, 1_000_000) { target }
            }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("mismatch"))
            assertFalse(target.exists())
        }
    }

    @Test fun wavAndPcmChecksumsAreBothVerified() {
        val original = entries(pack())
        val manifest = original.getValue("manifest.json").toString(Charsets.UTF_8)
        val tamperedWave = original.getValue("clips/0001.wav").copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        val badWave = zip(original.map { (name, bytes) ->
            name to if (name == "clips/0001.wav") tamperedWave else bytes
        })
        val waveError = assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.read(ByteArrayInputStream(badWave), identity)
        }
        assertTrue(waveError.message.orEmpty().contains("checksum"))

        val validWave = original.getValue("clips/0001.wav")
        val parsed = JSONObject(manifest)
        val clip = parsed.getJSONArray("clips").getJSONObject(0)
        clip.put("sha256", sha(validWave))
        clip.put("pcmSha256", "0".repeat(64))
        val badPcm = zip(listOf("manifest.json" to parsed.toString().toByteArray(Charsets.UTF_8)) +
            original.filterKeys { it != "manifest.json" }.toList())
        val pcmError = assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.read(ByteArrayInputStream(badPcm), identity)
        }
        assertTrue(pcmError.message.orEmpty().contains("PCM checksum"))
    }

    @Test fun malformedSilentTruncatedAndWrongRateWavesFailClosed() {
        val goodPcm = pcm()
        val noSignal = ByteArray(goodPcm.size)
        val silent = manualArchive(wave(noSignal, identity.sampleRate), noSignal)
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.read(ByteArrayInputStream(silent), identity)
        }.message.orEmpty().contains("silent"))

        val truncated = wave(goodPcm, identity.sampleRate).let { it.copyOf(it.size - 20) }
        assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.read(ByteArrayInputStream(manualArchive(truncated, goodPcm)), identity)
        }
        val wrongRate = wave(goodPcm, 48000)
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.read(ByteArrayInputStream(manualArchive(wrongRate, goodPcm)), identity)
        }.message.orEmpty().contains("sample rate"))
        assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.write(ByteArrayOutputStream(), identity, listOf("phrase" to noSignal))
        }
    }

    @Test fun duplicateTraversalUnexpectedAndUnreferencedEntriesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.write(ByteArrayOutputStream(), identity,
                listOf("同じ文" to pcm(1), "同じ文" to pcm(2)))
        }
        val wav = wave(pcm(), identity.sampleRate)
        val traversal = manualArchive(wav, pcm(), fileName = "clips/../escape.wav")
        assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.read(ByteArrayInputStream(traversal), identity)
        }
        val unreferenced = manualArchive(wav, pcm(), extraEntries = listOf("clips/extra.wav" to wav))
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.read(ByteArrayInputStream(unreferenced), identity)
        }.message.orEmpty().contains("unreferenced"))
        val base = manualArchive(wav, pcm())
        val original = entries(base)
        val duplicated = rawZip(listOf(
            "manifest.json" to original.getValue("manifest.json"),
            "clips/0001.wav" to wav,
            "clips/0001.wav" to wav,
        ))
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.read(ByteArrayInputStream(duplicated), identity)
        }.message.orEmpty().contains("Duplicate"))
    }

    @Test fun failedPublishRestoresEveryPreviousCacheEntry() {
        val archive = pack()
        val root = folder.newFolder("rollback")
        val first = File(root, "first.pcm").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val second = File(root, "second.pcm").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
        val oldFirst = first.readBytes()
        val oldSecond = second.readBytes()
        val firstText = "南へ進んでね。"
        var calls = 0
        val error = assertThrows(IOException::class.java) {
            NavigationPackArchive.materialize(ByteArrayInputStream(archive), identity, 1_000_000,
                destinationFor = { if (it == firstText) first else second },
                publishFile = { from, to ->
                    calls++
                    if (calls == 2) throw IOException("simulated publish failure")
                    Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                })
        }
        assertEquals("simulated publish failure", error.message)
        assertArrayEquals(oldFirst, first.readBytes())
        assertArrayEquals(oldSecond, second.readBytes())
        assertFalse(root.listFiles().orEmpty().any { it.name.endsWith(".part") || it.name.startsWith(".prepared-backup-") })
    }

    @Test fun storageLimitAndInvalidMetadataAreRejectedBeforeWrites() {
        val archive = pack()
        val root = folder.newFolder("limited")
        val target = File(root, "target.pcm")
        assertThrows(IllegalArgumentException::class.java) {
            NavigationPackArchive.materialize(ByteArrayInputStream(archive), identity, 100) { target }
        }
        assertFalse(target.exists())
        assertThrows(IllegalArgumentException::class.java) { identity.copy(temperature = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { identity.copy(profileSettings = "not json") }
        assertThrows(IllegalArgumentException::class.java) { identity.copy(sampleRate = 1000) }
    }
}
