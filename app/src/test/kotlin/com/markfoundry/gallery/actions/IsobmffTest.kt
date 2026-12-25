package com.markfoundry.gallery.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The ISOBMFF box reader and the HEIF layout: hand-built files, then damaged ones (docs/ROTATE.md). */
class IsobmffTest {
    private fun boxes(b: ByteArray) = Isobmff.boxes(ArraySource(b), 0, b.size.toLong())

    private fun refused(b: ByteArray): String = try {
        HeifLayout.read(ArraySource(b))
        fail("expected the file to be refused")
        ""
    } catch (e: HeifUnsupported) {
        e.message.orEmpty()
    }

    @Test
    fun boxesAreReadWithTheirTypesAndSizes() {
        val a = Isobmff.box("free", ByteArray(5))
        val b = Isobmff.box("mdat", ByteArray(20))
        val list = boxes(a + b)
        assertEquals(listOf("free", "mdat"), list.map { it.type })
        assertEquals(13L, list[0].size)
        assertEquals(13L, list[1].start)
        assertEquals(8, list[0].headerLen)
    }

    @Test
    fun aSizeOfZeroRunsToTheEnd() {
        val b = byteArrayOf(0, 0, 0, 0) + "mdat".toByteArray() + ByteArray(30)
        val list = boxes(b)
        assertEquals(1, list.size)
        assertEquals(b.size.toLong(), list[0].end)
    }

    @Test
    fun aSixtyFourBitSizeIsRead() {
        val body = ByteArray(10)
        val b = Isobmff.be32(1) + "mdat".toByteArray() + Isobmff.be32(0) + Isobmff.be32(16L + body.size) + body
        val list = boxes(b)
        assertEquals(16, list[0].headerLen)
        assertEquals(26L, list[0].end)
    }

    @Test
    fun aSixtyFourBitSizeThatIsHugeIsRefusedNotTrusted() {
        val b = Isobmff.be32(1) + "mdat".toByteArray() + Isobmff.be32(0x7FFFFFFF) + Isobmff.be32(0) + ByteArray(8)
        try {
            boxes(b)
            fail()
        } catch (_: HeifUnsupported) {
        }
    }

    @Test
    fun aBoxLargerThanItsContainerIsRefused() {
        val b = Isobmff.box("mdat", ByteArray(20)).copyOf(15)
        try {
            boxes(b)
            fail()
        } catch (_: HeifUnsupported) {
        }
    }

    @Test
    fun aSizeSmallerThanItsHeaderIsRefused() {
        val b = Isobmff.be32(4) + "free".toByteArray() + ByteArray(8)
        try {
            boxes(b)
            fail()
        } catch (_: HeifUnsupported) {
        }
    }

    @Test
    fun zeroPaddingAfterTheLastBoxIsNotABox() {
        assertEquals(1, boxes(Isobmff.box("free", ByteArray(2)) + ByteArray(5)).size)
    }

    @Test
    fun aTypicalFileIsLaidOut() {
        val built = HeifBuilder.phone().build()
        val h = HeifLayout.read(ArraySource(built.bytes))
        assertEquals(1L, h.primary)
        assertEquals(listOf(1L, 2L, 3L), h.items.keys.toList())
        assertEquals("Exif", h.items.getValue(3).type)
        assertEquals(listOf("thmb", "cdsc"), h.refs.map { it.type })
        assertEquals(listOf("ispe", "hvcC", "irot", "ispe"), h.props.map { it.type })
        assertEquals(listOf("hvcC", "ispe", "irot"), h.propsOf(1).map { it.second.type })
        assertEquals(built.metaStart.toLong(), h.metaStart)
        assertEquals(built.metaEnd.toLong(), h.metaEnd)
    }

    @Test
    fun itemDataIsFoundThroughIlocInEveryVersionAndWidth() {
        for (version in 0..2) for (offsetSize in intArrayOf(4, 8)) for (base in intArrayOf(0, 4, 8)) for (metaFirst in listOf(true, false)) {
            val b = HeifBuilder.phone().apply {
                ilocVersion = version
                this.offsetSize = offsetSize
                baseSize = base
                this.metaFirst = metaFirst
                ipmaVersion = if (version == 2) 1 else 0
            }
            val built = b.build()
            val h = HeifLayout.read(ArraySource(built.bytes))
            for (item in b.items) {
                val r = h.dataRanges(item.id.toLong())!!.single()
                assertEquals("v$version off$offsetSize base$base first=$metaFirst item ${item.id}", built.dataAt.getValue(item.id).toLong(), r.start)
                assertTrue(item.data.contentEquals(built.bytes.copyOfRange(r.start.toInt(), r.end.toInt())))
            }
        }
    }

    @Test
    fun dataInIdatIsFoundInsideTheMetaBox() {
        val b = HeifBuilder.phone(exifOrientation = null).apply {
            ilocVersion = 1
            exifItem(3, 6, inIdat = true)
        }
        val built = b.build()
        val h = HeifLayout.read(ArraySource(built.bytes))
        val r = h.dataRanges(3)!!.single()
        assertEquals(built.dataAt.getValue(3).toLong(), r.start)
        assertTrue(r.start >= built.metaStart && r.end <= built.metaEnd)
    }

    @Test
    fun anItemSplitInTwoExtentsReadsAsOneStream() {
        val b = HeifBuilder().apply {
            item(1, "hvc1", ByteArray(100) { it.toByte() }, listOf(ispe(8, 8)), twoExtents = true)
        }
        val built = b.build()
        val h = HeifLayout.read(ArraySource(built.bytes))
        assertEquals(2, h.dataRanges(1)!!.size)
        assertEquals(h.digest(ArraySource(built.bytes), 1), HeifLayout.read(ArraySource(built.bytes)).digest(ArraySource(built.bytes), 1))
        assertNotNull(h.digest(ArraySource(built.bytes), 1))
    }

    @Test
    fun wideAndNarrowPropertyIndexesAndBothIdWidthsRead() {
        for (wide in listOf(false, true)) for (version in 0..1) {
            val b = HeifBuilder.phone().apply {
                ipmaWide = wide
                ipmaVersion = version
                infeVersion = if (version == 1) 3 else 2
            }
            val h = HeifLayout.read(ArraySource(b.build().bytes))
            assertEquals(listOf("hvcC", "ispe", "irot"), h.propsOf(1).map { it.second.type })
            assertTrue(h.ipma.entries[0].assoc[2].essential)
            assertEquals(3, h.ipma.entries[0].assoc[2].index)
        }
    }

    @Test
    fun aFileWithoutMetaOrWithTwoIsRefused() {
        val ftyp = Isobmff.box("ftyp", "heic".toByteArray(), ByteArray(4))
        assertTrue(refused(ftyp).contains("0 meta"))
        val built = HeifBuilder.phone().build().bytes
        val meta = built.copyOfRange(HeifBuilder.phone().build().metaStart, HeifBuilder.phone().build().metaEnd)
        assertTrue(refused(built + meta).contains("2 meta"))
    }

    @Test
    fun anImageSequenceIsRefused() {
        val b = HeifBuilder.phone().apply { extraTopBoxes += Isobmff.box("moov", ByteArray(8)) }
        assertTrue(refused(b.build().bytes).contains("sequence"))
    }

    @Test
    fun aMissingPrimaryItemIsRefused() {
        val b = HeifBuilder.phone().apply { primary = 9 }
        assertTrue(refused(b.build().bytes).contains("primary"))
    }

    @Test
    fun aPropertyIndexPastIpcoIsRefusedWhenReadingTheItem() {
        val b = HeifBuilder.phone().apply { items[0] = HeifBuilder.Item(1, "hvc1", ByteArray(10), listOf(1, 2, 9)) }
        val h = HeifLayout.read(ArraySource(b.build().bytes))
        try {
            h.propsOf(1)
            fail()
        } catch (_: HeifUnsupported) {
        }
    }

    @Test
    fun dataInAnotherFileOrByConstructionMethodTwoIsRefused() {
        assertTrue(refused(HeifBuilder.phone().apply { ilocVersion = 1; methodOverride = 2 }.build().bytes).contains("construction method 2"))
        assertTrue(refused(HeifBuilder.phone().apply { dataRefOverride = 1 }.build().bytes).contains("another file"))
    }

    @Test
    fun anExtentThatLeavesTheFileIsRefused() {
        val built = HeifBuilder.phone().build()
        val short = built.bytes.copyOf(built.bytes.size - 100)
        // The mdat box now claims more than the file holds, and an item's data is cut.
        assertTrue(refused(short).contains("leaves the file"))
    }

    @Test
    fun bytesAfterTheLastBoxAreLeftAlone() {
        val built = HeifBuilder.phone().build().bytes
        val withTrailer = built + ByteArray(37) { (it + 1).toByte() } + "SEFT".toByteArray()
        val h = HeifLayout.read(ArraySource(withTrailer))
        assertEquals(1L, h.primary)
        // And the rotate works on it, patching bytes that are all before the trailer.
        val plan = HeifRotate.plan(ArraySource(withTrailer), 90)
        assertTrue(plan is HeifRotate.Plan.InPlace)
    }

    @Test
    fun everyTruncationAndEveryBitFlipEndsInARefusalOrAReadNeverAnException() {
        val built = HeifBuilder.phone().build().bytes
        var refusals = 0
        for (cut in 0 until built.size step 7) {
            val b = built.copyOf(cut)
            try {
                HeifLayout.read(ArraySource(b))
            } catch (_: HeifUnsupported) {
                refusals++
            }
        }
        assertTrue(refusals > 10)
        val rnd = java.util.Random(7)
        val metaEnd = HeifBuilder.phone().build().metaEnd
        repeat(4000) {
            val b = built.copyOf()
            repeat(1 + rnd.nextInt(3)) { b[rnd.nextInt(metaEnd)] = rnd.nextInt(256).toByte() }
            try {
                HeifLayout.read(ArraySource(b))
            } catch (_: HeifUnsupported) {
            }
        }
    }

    @Test
    fun readsNeverGoPastTheEndOfTheSource() {
        val built = HeifBuilder.phone().build().bytes
        val source = object : ByteSource {
            override val size: Long = built.size.toLong()
            override fun read(offset: Long, length: Int): ByteArray {
                if (offset < 0 || length < 0) throw AssertionError("read($offset, $length)")
                if (offset >= size || length == 0) return ByteArray(0)
                return built.copyOfRange(offset.toInt(), minOf(size, offset + length).toInt())
            }
        }
        assertNotNull(HeifLayout.read(source))
    }
}
