package com.markfoundry.gallery.ml

import com.markfoundry.gallery.ml.smart.SmartModelFiles
import com.markfoundry.gallery.ml.smart.SmartRuntime
import com.markfoundry.gallery.net.HostPolicy
import com.markfoundry.gallery.net.ModelDownloader
import com.markfoundry.gallery.net.RemoteFile
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ModelCatalogTest {
    private val all = ModelCatalog.all
    private val policy = HostPolicy.production()

    @Test
    fun theCatalogueListsTheThreeModelsTheFeaturesNeed() {
        assertEquals(listOf("clip-vit-b32", "ppocr-v4", "u2netp"), all.map { it.id })
        assertEquals(
            listOf(setOf(ModelFeature.SMART_SEARCH), setOf(ModelFeature.LIVE_TEXT), setOf(ModelFeature.CUTOUT)),
            all.map { it.requiredFor.toSet() },
        )
        assertEquals(ModelCatalog.CLIP, ModelCatalog.forFeature(ModelFeature.SMART_SEARCH))
        assertEquals(ModelCatalog.OCR, ModelCatalog.forFeature(ModelFeature.LIVE_TEXT))
        assertEquals(ModelCatalog.CUTOUT, ModelCatalog.forFeature(ModelFeature.CUTOUT))
        // The face models stay inside the app: nothing downloads them.
        assertTrue(all.none { m -> m.files.any { "yunet" in it.name.lowercase() || "sface" in it.name.lowercase() } })
    }

    @Test
    fun everyFileHasAnHttpsAddressOnTheAllowList() {
        for (m in all) for (f in m.files) {
            assertTrue("${m.id}/${f.name}: ${f.url}", f.url.startsWith("https://"))
            assertTrue("${m.id}/${f.name}: ${f.url} is not on the host list", policy.allows(f.url))
            assertFalse(f.url.contains('@'))
        }
    }

    @Test
    fun everyFileIsPinnedBySizeAndSha256() {
        for (m in all) for (f in m.files) {
            assertTrue("${m.id}/${f.name} size", f.bytes > 0)
            assertTrue("${m.id}/${f.name} sha256 ${f.sha256}", Regex("[0-9a-f]{64}").matches(f.sha256))
            assertTrue("${f.name} must be a plain file name", '/' !in f.name && '\\' !in f.name && f.name.isNotBlank())
        }
        for (m in all) assertEquals(m.id, m.files.map { it.name }.size, m.files.map { it.name }.toSet().size)
        assertEquals(all.map { it.id }.size, all.map { it.id }.toSet().size)
    }

    @Test
    fun theTotalsAddUp() {
        assertEquals(155_008_975L, ModelCatalog.CLIP.totalBytes)
        assertEquals(SmartModelFiles.TOTAL_BYTES, ModelCatalog.CLIP.totalBytes)
        assertEquals(4_745_517L + 10_857_958L, ModelCatalog.OCR.totalBytes)
        assertEquals(4_574_861L, ModelCatalog.CUTOUT.totalBytes)
        assertEquals(all.sumOf { it.totalBytes }, all.sumOf { m -> m.files.sumOf { it.bytes } })
    }

    @Test
    fun clipUsesTheSmartSearchPinsAndTheXenovaExportAddresses() {
        assertEquals(SmartModelFiles.ALL.map { Triple(it.name, it.bytes, it.sha256) }, ModelCatalog.CLIP.files.map { Triple(it.name, it.bytes, it.sha256) })
        val base = "https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/main/"
        assertEquals(
            mapOf(
                "vision_model_quantized.onnx" to base + "onnx/vision_model_quantized.onnx",
                "text_model_quantized.onnx" to base + "onnx/text_model_quantized.onnx",
                "vocab.json" to base + "vocab.json",
                "merges.txt" to base + "merges.txt",
                "preprocessor_config.json" to base + "preprocessor_config.json",
            ),
            ModelCatalog.CLIP.files.associate { it.name to it.url },
        )
        assertEquals(SmartRuntime.MODELS_DIR, ModelCatalog.CLIP.dir)
    }

    @Test
    fun ocrAndCutoutMatchTheFilesTheOwnerApproved() {
        val det = ModelCatalog.OCR.files.single { it.name == "ocr_det.onnx" }
        val rec = ModelCatalog.OCR.files.single { it.name == "ocr_rec.onnx" }
        assertEquals(4_745_517L, det.bytes)
        assertEquals("d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9", det.sha256)
        assertEquals("https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_det_infer.onnx", det.url)
        assertEquals(10_857_958L, rec.bytes)
        assertEquals("48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b", rec.sha256)
        assertEquals("https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_rec_infer.onnx", rec.url)
        val cut = ModelCatalog.CUTOUT.files.single()
        assertEquals("u2netp.onnx", cut.name)
        assertEquals(4_574_861L, cut.bytes)
        assertEquals("309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8", cut.sha256)
        assertEquals("https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx", cut.url)
    }

    @Test
    fun theSourceHostsAreWhatTheConsentSheetNames() {
        assertEquals(listOf("huggingface.co"), ModelCatalog.CLIP.hosts)
        assertEquals(listOf("huggingface.co"), ModelCatalog.OCR.hosts)
        assertEquals(listOf("github.com"), ModelCatalog.CUTOUT.hosts)
        // Every host of the catalogue, and every CDN host it names, is an entry of the allow-list.
        val listed = policy.describe()
        for (h in all.flatMap { it.hosts + it.cdnHosts }.toSet()) assertTrue(h, h in listed)
        assertEquals(listOf("*.hf.co", "*.huggingface.co"), ModelCatalog.CLIP.cdnHosts)
    }

    @Test
    fun foldersAreOwnedByOneModelEach() {
        val dirs = all.map { it.dir }
        assertEquals(dirs.size, dirs.toSet().size)
        for (a in dirs) for (b in dirs) if (a != b) assertFalse("$a is inside $b", a.startsWith("$b/"))
        for (m in all.filter { it !== ModelCatalog.CLIP }) assertEquals("models/${m.id}", m.dir)
        assertTrue(all.none { it.dir.startsWith("/") || ".." in it.dir })
    }

    @Test
    fun everyModelNamesItsLicenceAndItsTextExists() {
        for (m in all) {
            val text = File("src/main/res/raw/${m.licenceFile}.txt")
            assertTrue("${m.id}: ${text.path} is missing", text.isFile)
            assertTrue(m.licenceName.isNotBlank() && m.title.isNotBlank() && m.purpose.isNotBlank())
        }
    }

    @Test
    fun nothingTheCatalogueSaysIsEmptyOrContradictsTheConsentRules() {
        for (m in all) {
            assertTrue(m.purpose, m.purpose.length in 20..160)
            assertFalse(m.purpose.contains("internet", ignoreCase = true))
        }
    }

    @Test
    fun theConsentKeyIsTheIdPlusADigestOfWhatWouldBeFetched() {
        // Review 25 Dec, P3: consent was keyed by the id alone, so a catalogue change (another address, another hash) kept
        // an old "yes". The key now changes with every address and pin, so a changed catalogue asks again.
        for (m in all) assertTrue(m.consentKey, Regex("${m.id}@[0-9a-f]{16}").matches(m.consentKey))
        assertEquals(all.size, all.map { it.consentKey }.toSet().size)
        val m = ModelCatalog.OCR
        assertEquals(m.consentKey, m.copy(title = "Other", purpose = "Other words, same files here", dir = "elsewhere").consentKey)
        val first = m.files.first()
        val changes = mapOf<String, (RemoteFile) -> RemoteFile>(
            "address" to { it.copy(url = it.url.replace("huggingface.co", "hf.co")) },
            "hash" to { it.copy(sha256 = "0".repeat(64)) },
            "size" to { it.copy(bytes = it.bytes + 1) },
            "name" to { it.copy(name = "other.onnx") },
        )
        for ((what, change) in changes) {
            val changed = m.copy(files = listOf(change(first)) + m.files.drop(1))
            assertNotEquals(what, m.consentKey, changed.consentKey)
        }
        assertNotEquals("a file added", m.consentKey, m.copy(files = m.files + first.copy(name = "more.onnx")).consentKey)
        assertNotEquals("a file removed", m.consentKey, m.copy(files = m.files.drop(1)).consentKey)
        // Names and fields cannot run into each other: moving a character between two fields is another key.
        val a = m.copy(files = listOf(RemoteFile("ab", 1, "c", "https://x"), RemoteFile("d", 2, "e", "https://y")))
        val b = m.copy(files = listOf(RemoteFile("a", 1, "bc", "https://x"), RemoteFile("d", 2, "e", "https://y")))
        assertNotEquals(a.consentKey, b.consentKey)
    }

    @Test
    fun theCheckedInPreprocessorFileMatchesItsPinInCi() {
        // A real catalogue entry checked against a real (520 byte) file that is checked in, so the size + SHA-256 check is run
        // against a real pin on every build, not only when the big files happen to be on the machine.
        val pin = ModelCatalog.CLIP.files.single { it.name == "preprocessor_config.json" }
        val file = File("src/test/resources/model-pins/preprocessor_config.json")
        assertTrue("${file.path} is missing", file.isFile)
        assertEquals(pin.bytes, file.length())
        assertEquals(pin.sha256, ModelDownloader.sha256(file))
        assertEquals(SmartModelFiles.PREPROCESSOR.sha256, pin.sha256)
    }

    /**
     * MANUAL: with `MODEL_FILES_DIR` pointing at folders holding the real files (the CLIP ones and tmp/models/dl), every pin is
     * checked against them. Not part of CI (the files are 155 MB and not in the repository): without the variable it is skipped
     * and says so. The checked-in preprocessor file above is the part that runs everywhere.
     */
    @Test
    fun thePinsMatchTheRealFilesWhenTheyAreAround() {
        val dir = System.getenv("MODEL_FILES_DIR")
        assumeTrue("MODEL_FILES_DIR is not set", !dir.isNullOrBlank())
        val roots = dir!!.split(File.pathSeparator).map(::File)
        var checked = 0
        for (m in all) for (f in m.files) {
            val file = roots.map { File(it, f.name) }.firstOrNull { it.isFile } ?: continue
            assertEquals("${f.name} size", f.bytes, file.length())
            assertEquals("${f.name} sha256", f.sha256, sha(file))
            checked++
        }
        assertTrue("no file of the catalogue was found in $dir", checked > 0)
    }

    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val r = i.read(buf)
                if (r < 0) break
                d.update(buf, 0, r)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}
