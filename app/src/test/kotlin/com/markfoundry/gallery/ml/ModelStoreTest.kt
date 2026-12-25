package com.markfoundry.gallery.ml

import com.markfoundry.gallery.net.ModelDownloader
import com.markfoundry.gallery.net.RemoteFile
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val a = ByteArray(1000) { it.toByte() }
    private val b = ByteArray(500) { (it * 3).toByte() }

    private val model = CatalogModel(
        id = "toy", title = "Toy", purpose = "A model for the tests of the store, nothing more.", licenceFile = "licence_apache_2_0", licenceName = "Apache License 2.0",
        dir = "models/toy",
        files = listOf(RemoteFile("a.onnx", a.size.toLong(), sha(a), "https://huggingface.co/a"), RemoteFile("b.json", b.size.toLong(), sha(b), "https://huggingface.co/b")),
        requiredFor = listOf(ModelFeature.CUTOUT),
    )
    private val other = model.copy(id = "other", dir = "models/other")

    private fun store() = ModelStore(tmp.root, listOf(model, other))
    private fun dir() = File(tmp.root, "models/toy").also { it.mkdirs() }

    @Test
    fun nothingOnDiskIsMissing() {
        assertEquals(ModelDisk.Missing(0, 2), store().diskState(model))
        assertNull(store().file(model, "a.onnx"))
        assertEquals(0L, store().bytesOnDisk(model))
        assertFalse(File(tmp.root, "models").exists())
    }

    @Test
    fun allFilesOfTheRightSizeIsReady() {
        File(dir(), "a.onnx").writeBytes(a)
        assertEquals(ModelDisk.Missing(1, 2), store().diskState(model))
        File(dir(), "b.json").writeBytes(b)
        assertEquals(ModelDisk.Ready, store().diskState(model))
        assertEquals(File(dir(), "a.onnx"), store().file(model, "a.onnx"))
        assertEquals(1500L, store().bytesOnDisk(model))
    }

    @Test
    fun aFileOfAnotherSizeIsCorrupt() {
        File(dir(), "a.onnx").writeBytes(a.copyOf(10))
        File(dir(), "b.json").writeBytes(b)
        assertEquals(ModelDisk.Corrupt(listOf("a.onnx")), store().diskState(model))
        assertNull(store().file(model, "a.onnx"))
    }

    @Test
    fun partialDownloadsCountInTheSizeButNeverAsFiles() {
        File(dir(), "a.onnx.dl").writeBytes(a.copyOf(300))
        File(dir(), "a.onnx.dl.json").writeText("{}")
        assertEquals(ModelDisk.Missing(0, 2), store().diskState(model))
        assertNull(store().file(model, "a.onnx"))
        assertEquals(300L + 2, store().bytesOnDisk(model))
        assertEquals(300L + 2, store().partialBytes(model))
    }

    @Test
    fun aSideloadsPartFileIsNeitherCountedNorDeletedAsADownload() {
        // Review 25 Dec, P3: both used `<name>.part`, so clearing a download's leftovers deleted the copy of files being added from a folder.
        File(dir(), "a.onnx.part").writeBytes(a.copyOf(300))
        File(dir(), "a.onnx.dl").writeBytes(a.copyOf(100))
        File(dir(), "a.onnx.dl.json").writeText("{}")
        assertEquals(100L + 2, store().partialBytes(model))
        store().clearPartials(model)
        assertEquals(listOf("a.onnx.part"), dir().list()!!.toList())
    }

    @Test
    fun theDownloaderAndTheSideloadUseDifferentSuffixes() {
        assertEquals(".dl", ModelDownloader.PART)
        assertEquals(".dl.json", ModelDownloader.PART_RECORD)
        assertTrue(File("src/main/kotlin/com/markfoundry/gallery/ml/smart/SmartModelFiles.kt").readText().contains("pin.name + \".part\""))
        assertFalse(ModelDownloader.PART == ".part")
    }

    @Test
    fun verifyHashesEveryFileAndDeletesTheOnesThatDoNotMatch() {
        File(dir(), "a.onnx").writeBytes(a)
        File(dir(), "b.json").writeBytes(ByteArray(b.size) { 7 })
        val v = store().verify(model)
        assertEquals(ModelStore.Verdict.Damaged(listOf("b.json")), v)
        assertFalse(File(dir(), "b.json").exists())
        assertTrue(File(dir(), "a.onnx").exists())
        assertEquals(ModelDisk.Missing(1, 2), store().diskState(model))
        File(dir(), "b.json").writeBytes(b)
        assertEquals(ModelStore.Verdict.Verified, store().verify(model))
    }

    @Test
    fun verifyOfAModelThatIsNotThereIsNotAnError() {
        assertEquals(ModelStore.Verdict.Absent, store().verify(model))
    }

    @Test
    fun deletingOneModelLeavesTheOthersAndReportsWhatWasFreed() {
        File(dir(), "a.onnx").writeBytes(a)
        File(dir(), "b.json.dl").writeBytes(b)
        val o = File(tmp.root, "models/other").also { it.mkdirs() }
        File(o, "a.onnx").writeBytes(a)
        assertEquals(1500L, store().delete(model))
        assertFalse(File(tmp.root, "models/toy").exists())
        assertTrue(File(o, "a.onnx").exists())
        assertEquals(1000L, store().deleteAll())
        assertFalse(File(tmp.root, "models/other").exists())
    }

    @Test
    fun deleteAllNeverTouchesTheConsentFileOrOtherAppData() {
        val consent = File(tmp.root, "model-consent.json").also { it.writeText("{}") }
        val vault = File(tmp.root, "vault").also { it.mkdirs() }
        File(vault, "keys.json").writeText("{}")
        File(dir(), "a.onnx").writeBytes(a)
        store().deleteAll()
        assertTrue(consent.exists())
        assertTrue(File(vault, "keys.json").exists())
    }

    @Test
    fun clearingPartialsKeepsWhatIsInPlace() {
        File(dir(), "a.onnx").writeBytes(a)
        File(dir(), "b.json.dl").writeBytes(b)
        File(dir(), "b.json.dl.json").writeText("{}")
        store().clearPartials(model)
        assertEquals(listOf("a.onnx"), dir().list()!!.toList())
    }

    @Test
    fun theTotalCountsEveryModel() {
        File(dir(), "a.onnx").writeBytes(a)
        File(tmp.root, "models/other").also { it.mkdirs() }.let { File(it, "b.json").writeBytes(b) }
        assertEquals(1500L, store().totalBytes())
    }

    @Test
    fun aBundledFileIsUsedWhenNothingWasDownloaded() {
        val source = BundledOrDownloaded(store()) { name -> if (name == "a.onnx") a else null }
        assertEquals(a.size, source.bytes(model, "a.onnx")!!.size)
        assertNull(source.bytes(model, "b.json"))
        // A downloaded file wins over the bundled one (the integrator drops the bundled copy once the store is the source).
        File(dir(), "a.onnx").writeBytes(a)
        File(dir(), "b.json").writeBytes(b)
        assertTrue(source.bytes(model, "b.json")!!.contentEquals(b))
        assertEquals(ModelDisk.Ready, store().diskState(model))
    }

    @Test
    fun aFileOfTheRightSizeButOtherBytesIsNeitherReadyNorHandedOut() {
        // Review 25 Dec, P2 2: a file was trusted at its final name on size alone, so a wrong or tampered file of the same size was used.
        File(dir(), "a.onnx").writeBytes(ByteArray(a.size) { 9 })
        File(dir(), "b.json").writeBytes(b)
        assertEquals(ModelDisk.Corrupt(listOf("a.onnx")), store().diskState(model))
        assertNull(store().file(model, "a.onnx"))
        assertEquals(File(dir(), "b.json"), store().file(model, "b.json"))
        val source = BundledOrDownloaded(store()) { null }
        assertNull(source.bytes(model, "a.onnx"))
        assertFalse(source.available(model))
    }

    @Test
    fun aFileIsHashedOncePerProcessAndAgainWhenItChanges() {
        File(dir(), "a.onnx").writeBytes(a)
        var hashed = 0
        val store = ModelStore(tmp.root, listOf(model), hash = { hashed++; sha(it.readBytes()) })
        assertEquals(File(dir(), "a.onnx"), store.file(model, "a.onnx"))
        store.file(model, "a.onnx")
        store.diskState(model)
        assertEquals("hashed once, then remembered by path, size and time", 1, hashed)
        // The same path with other bytes (and a later time) is looked at again and refused.
        val f = File(dir(), "a.onnx")
        f.writeBytes(ByteArray(a.size) { 1 })
        f.setLastModified(f.lastModified() + 5_000)
        assertNull(store.file(model, "a.onnx"))
        assertEquals(2, hashed)
    }

    @Test
    fun aRememberedFileThatChangesToWrongBytesOfTheSameSizeAndTimeIsStillCaughtByVerify() {
        File(dir(), "a.onnx").writeBytes(a)
        val s = store()
        assertEquals(File(dir(), "a.onnx"), s.file(model, "a.onnx"))
        val f = File(dir(), "a.onnx")
        val at = f.lastModified()
        f.writeBytes(ByteArray(a.size) { 2 })
        f.setLastModified(at)
        // verify always hashes (it is the explicit check before a model is loaded) and removes the file.
        assertEquals(ModelStore.Verdict.Damaged(listOf("a.onnx")), s.verify(model))
        assertNull(s.file(model, "a.onnx"))
    }
}
