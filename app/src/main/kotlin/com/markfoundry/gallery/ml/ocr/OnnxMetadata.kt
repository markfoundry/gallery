package com.markfoundry.gallery.ml.ocr

/**
 * The `metadata_props` of an ONNX model file (field 14 of `ModelProto`, each a `StringStringEntryProto`: key 1, value 2),
 * read straight from the bytes with a few lines of protobuf wire parsing: the graph, which holds nearly all of the file, is
 * skipped by its length. PaddleOCR's ONNX export keeps the recognizer's character list under the key `character`
 * (docs/LIVE-TEXT.md), so the dictionary travels with the model and cannot be the wrong one. A damaged file gives what was
 * read before the damage, never an exception.
 */
object OnnxMetadata {
    private const val METADATA_FIELD = 14

    fun read(model: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        try {
            var i = 0
            while (i < model.size) {
                val (tag, afterTag) = varint(model, i)
                i = afterTag
                val number = (tag ushr 3).toInt()
                when ((tag and 7).toInt()) {
                    0 -> i = varint(model, i).second
                    1 -> i += 8
                    5 -> i += 4
                    2 -> {
                        val (length, start) = varint(model, i)
                        val end = start + length.toInt()
                        if (length < 0 || end > model.size || end < start) return out
                        if (number == METADATA_FIELD) entry(model, start, end)?.let { (k, v) -> out[k] = v }
                        i = end
                    }
                    else -> return out
                }
            }
        } catch (_: IndexOutOfBoundsException) {
            // A truncated file: keep what was read.
        }
        return out
    }

    private fun entry(b: ByteArray, from: Int, to: Int): Pair<String, String>? {
        var key: String? = null
        var value = ""
        var i = from
        while (i < to) {
            val (tag, afterTag) = varint(b, i)
            i = afterTag
            if ((tag and 7).toInt() != 2) return null
            val (length, start) = varint(b, i)
            val end = start + length.toInt()
            if (length < 0 || end > to || end < start) return null
            val text = String(b, start, end - start, Charsets.UTF_8)
            when ((tag ushr 3).toInt()) {
                1 -> key = text
                2 -> value = text
            }
            i = end
        }
        return key?.let { it to value }
    }

    private fun varint(b: ByteArray, from: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var i = from
        while (true) {
            val x = b[i++].toInt()
            result = result or ((x and 0x7f).toLong() shl shift)
            if (x and 0x80 == 0) return result to i
            shift += 7
            if (shift > 63) throw IndexOutOfBoundsException("varint too long")
        }
    }
}
