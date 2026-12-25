package com.markfoundry.gallery.ml.ocr

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class OnnxMetadataTest {
    private fun varint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v >= 0x80) {
            out.write(((v and 0x7f) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun field(out: ByteArrayOutputStream, number: Int, payload: ByteArray) {
        varint(out, (number.toLong() shl 3) or 2)
        varint(out, payload.size.toLong())
        out.write(payload)
    }

    private fun entry(key: String, value: String): ByteArray {
        val e = ByteArrayOutputStream()
        field(e, 1, key.toByteArray())
        field(e, 2, value.toByteArray())
        return e.toByteArray()
    }

    @Test
    fun readsTheMetadataPropsOfAHandBuiltModel() {
        val model = ByteArrayOutputStream()
        varint(model, (1L shl 3) or 0) // ir_version
        varint(model, 8)
        field(model, 7, ByteArray(300) { 7 }) // the graph is skipped, whatever it holds
        field(model, 14, entry("character", "a\nb\nc"))
        field(model, 14, entry("other", "x"))
        val props = OnnxMetadata.read(model.toByteArray())
        assertEquals("a\nb\nc", props["character"])
        assertEquals("x", props["other"])
        assertEquals(2, props.size)
    }

    @Test
    fun aDamagedOrEmptyFileGivesNothingInsteadOfCrashing() {
        assertTrue(OnnxMetadata.read(ByteArray(0)).isEmpty())
        assertTrue(OnnxMetadata.read(byteArrayOf(0x72, 0x7f, 1, 2)).isEmpty()) // field 14 claiming 127 bytes
        assertNull(OnnxMetadata.read(ByteArray(40) { 0x7f.toByte() })["character"])
    }

    /**
     * MANUAL: with `MODEL_FILES_DIR` pointing at the folder that holds the approved `ocr_rec.onnx` (the model is downloaded by the
     * app and is not in the repository), the recognizer really carries its dictionary. Without the variable it is skipped and says so.
     */
    @Test
    fun theRecognizerHasItsDictionaryWhenTheFileIsAround() {
        val dir = System.getenv("MODEL_FILES_DIR")
        assumeTrue("MODEL_FILES_DIR is not set", !dir.isNullOrBlank())
        val file = dir!!.split(File.pathSeparator).map { File(it, OcrFiles.RECOGNIZER) }.firstOrNull { it.isFile }
        assumeTrue("no ${OcrFiles.RECOGNIZER} in $dir", file != null)
        val bytes = file!!.readBytes()
        val character = OnnxMetadata.read(bytes)["character"]
        assertTrue("the recognizer has no `character` metadata", character != null)
        val entries = character!!.split('\n')
        // 6,623 characters; the model's 6,625 classes are blank + these + a space.
        assertEquals(6623, entries.size)
        assertEquals("'", entries.first())
        assertTrue("　" in entries)
        assertTrue(entries.all { it.codePointCount(0, it.length) == 1 })
        assertEquals(entries.size, entries.toSet().size)
        for (c in "abcxyzABCXYZ0123789") assertTrue("$c missing", c.toString() in entries)
        for (c in "你好中文密码") assertTrue("$c missing", c.toString() in entries)
    }
}
