package com.markfoundry.gallery.ml.smart

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmartInstallTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val a = ByteArray(700_000) { (it * 31).toByte() }
    private val b = "vocab".toByteArray()
    private val pins = listOf(SmartModelFiles.Pin("a.onnx", a.size.toLong(), sha(a)), SmartModelFiles.Pin("b.json", b.size.toLong(), sha(b)))

    private fun src(name: String, bytes: ByteArray, size: Long? = bytes.size.toLong()) = SmartSource(name, size) { ByteArrayInputStream(bytes) }

    private fun dir() = File(tmp.root, "models")

    @Test
    fun theRightFilesAreCopiedWithProgress() {
        val seen = ArrayList<Long>()
        val r = SmartInstall.install(dir(), listOf(src("a.onnx", a), src("b.json", b), src("other.txt", b)), pins = pins) { done, total ->
            assertEquals(a.size + b.size.toLong(), total)
            seen += done
        }
        assertEquals(InstallResult.Ready, r)
        assertTrue(File(dir(), "a.onnx").readBytes().contentEquals(a))
        assertTrue(seen.zipWithNext().all { (x, y) -> y >= x })
        assertEquals(a.size + b.size.toLong(), seen.last())
        assertTrue(dir().list()!!.none { it.endsWith(".part") })
        assertTrue(SmartModelFiles.missing(dir(), pins).isEmpty())
    }

    @Test
    fun aMissingFileIsNamedAndNothingIsCopied() {
        val r = SmartInstall.install(dir(), listOf(src("a.onnx", a)), pins = pins)
        assertEquals(InstallResult.Missing(listOf("b.json")), r)
        assertFalse(File(dir(), "a.onnx").exists())
    }

    @Test
    fun aFileWithOtherContentsIsRefusedAndDeleted() {
        val evil = a.copyOf().also { it[5] = 0 }
        assertEquals(InstallResult.Wrong("a.onnx"), SmartInstall.install(dir(), listOf(src("a.onnx", evil), src("b.json", b)), pins = pins))
        assertFalse(File(dir(), "a.onnx").exists())
        assertFalse(File(dir(), "a.onnx.part").exists())
        // Longer than the pin: refused while reading, even when the provider did not say the size.
        val longer = a + ByteArray(10)
        assertEquals(InstallResult.Wrong("a.onnx"), SmartInstall.install(dir(), listOf(src("a.onnx", longer, size = null), src("b.json", b)), pins = pins))
        // A provider that says another size is refused before reading.
        var opened = false
        val told = SmartSource("a.onnx", 5) { opened = true; ByteArrayInputStream(a) }
        assertEquals(InstallResult.Wrong("a.onnx"), SmartInstall.install(dir(), listOf(told, src("b.json", b)), pins = pins))
        assertFalse(opened)
    }

    @Test
    fun cancellingDeletesThePartialCopy() {
        var reads = 0
        val slow = SmartSource("a.onnx", a.size.toLong()) {
            object : InputStream() {
                val inner = ByteArrayInputStream(a)
                override fun read(): Int = inner.read()
                override fun read(buf: ByteArray, off: Int, len: Int): Int = inner.read(buf, off, minOf(len, 1000)).also { reads++ }
            }
        }
        val r = SmartInstall.install(dir(), listOf(slow, src("b.json", b)), cancelled = { reads > 3 }, pins = pins)
        assertEquals(InstallResult.Cancelled, r)
        assertFalse(File(dir(), "a.onnx").exists())
        assertFalse(File(dir(), "a.onnx.part").exists())
    }

    @Test
    fun filesAlreadyInPlaceAreKeptAndOnlyTheRestCopied() {
        assertEquals(InstallResult.Missing(listOf("a.onnx")), SmartInstall.install(dir(), listOf(src("b.json", b)), pins = pins))
        dir().mkdirs()
        File(dir(), "b.json").writeBytes(b)
        assertEquals(InstallResult.Ready, SmartInstall.install(dir(), listOf(src("a.onnx", a)), pins = pins))
    }

    @Test
    fun aDuplicateNamePrefersThePinnedSize() {
        val (chosen, _) = SmartInstall.choose(dir(), listOf(src("a.onnx", ByteArray(3)), src("a.onnx", a), src("b.json", b)), pins)
        assertEquals(a.size.toLong(), chosen.first { it.first.name == "a.onnx" }.second.size)
    }

    @Test
    fun aProviderThatCannotOpenIsAFailure() {
        val r = SmartInstall.install(dir(), listOf(SmartSource("a.onnx", null) { null }, src("b.json", b)), pins = pins)
        assertTrue(r is InstallResult.Failed)
    }

    @Test
    fun thePinsMatchTheDownloadedFiles() {
        // Checks the five pins in SmartModelFiles against the real files (skipped unless SMART_SEARCH_MODELS is set).
        val real = System.getenv("SMART_SEARCH_MODELS")?.let(::File)
        assumeTrue(real != null && File(real, SmartModelFiles.VISION.name).isFile)
        for (pin in SmartModelFiles.ALL) {
            val f = File(real, pin.name)
            assertEquals(pin.name, pin.bytes, f.length())
            assertEquals(pin.name, pin.sha256, SmartInstall.sha256(f))
        }
        assertEquals(155_008_975L, SmartModelFiles.TOTAL_BYTES)
    }
}
