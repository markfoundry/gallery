package com.markfoundry.gallery.actions

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lossless HEIC rotate: which case a file falls in, what changes, and that nothing else does (docs/ROTATE.md). */
class HeifRotateTest {
    private fun plan(b: ByteArray, degrees: Int) = HeifRotate.plan(ArraySource(b), degrees)

    private fun ok(b: ByteArray, degrees: Int): HeifRotate.Plan.Ok = plan(b, degrees) as? HeifRotate.Plan.Ok
        ?: throw AssertionError("refused: " + (plan(b, degrees) as HeifRotate.Plan.Refused).reason)

    private fun refusal(b: ByteArray, degrees: Int = 90): String = (plan(b, degrees) as? HeifRotate.Plan.Refused)?.reason
        ?: throw AssertionError("expected a refusal")

    /** The file after the plan: patches over a copy, or the rebuilt file. */
    private fun apply(b: ByteArray, plan: HeifRotate.Plan.Ok): ByteArray = when (plan) {
        is HeifRotate.Plan.InPlace -> b.copyOf().also { out -> plan.patches.forEach { it.bytes.copyInto(out, it.offset.toInt()) } }
        is HeifRotate.Plan.Copy -> ByteArrayOutputStream().also { plan.write(ArraySource(b), it) }.toByteArray()
    }

    private fun rotated(b: ByteArray, degrees: Int): ByteArray {
        val p = ok(b, degrees)
        val out = apply(b, p)
        assertNull("verify", HeifRotate.verify(ArraySource(b), ArraySource(out), p))
        return out
    }

    private fun angle(b: ByteArray, id: Long): Int = HeifRotate.angleOf(HeifLayout.read(ArraySource(b)), id)

    private fun exifOrientation(b: ByteArray, id: Long = 3): Int? {
        val src = ArraySource(b)
        val r = HeifLayout.read(src).dataRanges(id)!!.single()
        val tiff = r.start + 4 + Isobmff.u32(src.read(r.start, 4), 0)
        return JpegOrientation.inTiff(src, tiff, r.end)?.value
    }

    /** Every item's own bytes, as the builder made them, still read through the new file's iloc. */
    private fun assertDataIntact(b: HeifBuilder, file: ByteArray, except: Set<Int> = emptySet()) {
        val h = HeifLayout.read(ArraySource(file))
        for (item in b.items) {
            if (item.id in except) continue
            val got = h.dataRanges(item.id.toLong())!!.flatMap { r -> file.copyOfRange(r.start.toInt(), r.end.toInt()).toList() }
            assertTrue("item ${item.id}", item.data.toList() == got)
        }
    }

    @Test
    fun anIrotSharedOnlyWithTheThumbnailIsPatchedInPlace() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6)
        val built = b.build()
        val p = ok(built.bytes, 90) as HeifRotate.Plan.InPlace
        // The shared irot, and the Exif orientation: nothing else.
        assertEquals(2, p.patches.size)
        assertEquals(built.propAt.getValue(3) + 8L, p.patches[0].offset)
        assertEquals(1, p.patches[0].bytes.size)
        val after = rotated(built.bytes, 90)
        assertEquals(built.bytes.size, after.size)
        assertEquals(2, angle(after, 1))
        assertEquals(2, angle(after, 2))
        assertEquals(3, exifOrientation(after))
    }

    @Test
    fun turningRightTwiceAndLeftTwiceMakeAHalfTurnBothWays() {
        val built = HeifBuilder.phone(angle = 0, exifOrientation = 1).build().bytes
        val right = rotated(rotated(built, 90), 90)
        val left = rotated(rotated(built, -90), -90)
        assertEquals(2, angle(right, 1))
        assertEquals(2, angle(left, 1))
        assertEquals(0, angle(rotated(rotated(rotated(rotated(built, 90), 90), 90), 90), 1))
        // The picture of a clockwise turn is irot 3 (270 anticlockwise).
        assertEquals(3, angle(rotated(built, 90), 1))
        assertEquals(1, angle(rotated(built, -90), 1))
    }

    @Test
    fun theExifOrientationFollowsTheNewRotationTheWayPhonesWriteIt() {
        // irot 3 (a quarter turn to the right) goes with Exif 6; after one more turn right it is 180 degrees: Exif 3.
        val built = HeifBuilder.phone(angle = 3, exifOrientation = 6).build().bytes
        assertEquals(3, exifOrientation(rotated(built, 90)))
        assertEquals(1, exifOrientation(rotated(built, -90)))
        val upside = HeifBuilder.phone(angle = 2, exifOrientation = 3).build().bytes
        // A half turn plus a quarter to the right is three quarters (irot 1, Exif 8); plus one to the left, one quarter (irot 3, Exif 6).
        assertEquals(8, exifOrientation(rotated(upside, 90)))
        assertEquals(6, exifOrientation(rotated(upside, -90)))
    }

    @Test
    fun anExifOrientationOfOneFollowsTheTurnToo() {
        // A file turned only in irot (Exif 1) must not keep Exif 1: the system thumbnail follows Exif alone.
        val normal = HeifBuilder.phone(angle = 3, exifOrientation = 1).build().bytes
        val p = ok(normal, 90) as HeifRotate.Plan.InPlace
        assertEquals("the shared irot and the Exif orientation", 2, p.patches.size)
        assertEquals(3, exifOrientation(rotated(normal, 90)))
        val upright = HeifBuilder.phone(angle = 0, exifOrientation = 1).build().bytes
        assertEquals(6, exifOrientation(rotated(upright, 90)))
        assertEquals(8, exifOrientation(rotated(upright, -90)))
    }

    @Test
    fun aMirroredExifOrientationIsRefused() {
        val mirrored = HeifBuilder.phone(angle = 3, exifOrientation = 5).build().bytes
        assertTrue(refusal(mirrored).contains("mirror"))
    }

    @Test
    fun aFileWithAThumbnailAndNoExifOrientationIsTurnedByIrotAlone() {
        // Measured on the emulator (docs/ROTATE.md): with no Exif item, or an Exif item without an Orientation tag, the system
        // thumbnail follows irot, so the irot patch is the whole turn.
        val none = HeifBuilder.phone(angle = 3, exifOrientation = null).build().bytes
        val noTag = HeifBuilder.phone(angle = 3, exifOrientation = null).apply { exifItem(3, null) }.build().bytes
        for (bytes in listOf(none, noTag)) {
            val p = ok(bytes, 90) as HeifRotate.Plan.InPlace
            assertEquals(1, p.patches.size)
            val out = rotated(bytes, 90)
            assertEquals(2, angle(out, 1))
            assertEquals(2, angle(out, 2))
            assertEquals(null, p.expect.exifOrientation)
        }
    }

    @Test
    fun aThumbnailWithoutAnExifOrientationAlsoTurnsInACopyWithoutAnIrotYet() {
        val b = HeifBuilder().apply {
            val hvc = hvcC()
            val ispe = ispe(60, 40)
            item(1, "hvc1", ByteArray(500) { (it * 7).toByte() }, listOf(hvc, ispe))
            item(2, "hvc1", ByteArray(120) { (it * 3).toByte() }, listOf(hvc, ispe(15, 10)))
            ref("thmb", 2, 1)
        }.build().bytes
        assertTrue(ok(b, 90) is HeifRotate.Plan.Copy)
        val out = rotated(b, 90)
        assertEquals(3, angle(out, 1))
        assertEquals(3, angle(out, 2))
    }

    @Test
    fun aThumbnailWithAnOrientationValueOutsideOneToEightIsNotKnownAndIsRefused() {
        // Only "no tag" was measured. A tag that holds 0 or 9 is not a value the thumbnail is known to treat as "absent".
        for (odd in intArrayOf(0, 9)) {
            val b = HeifBuilder.phone(angle = 3, exifOrientation = odd).build().bytes
            assertTrue("value $odd", refusal(b).contains("Orientation"))
        }
        // Without a thumbnail the thumbnail question does not arise: irot alone turns it.
        val noThumb = HeifBuilder.phone(angle = 3, exifOrientation = 9, thumbnail = false).build().bytes
        assertTrue(ok(noThumb, 90) is HeifRotate.Plan.InPlace)
    }

    /** Big-endian TIFF blocks (as [HeifBuilder.exifItem] writes them) whose Orientation cannot be read, each by a different fault. */
    private val unreadableOrientation: Map<String, (ByteArray) -> Unit> = mapOf(
        "LONG type" to { t -> t[24] = 0; t[25] = 4 },
        "count 2" to { t -> t[29] = 2 },
        "IFD past the item" to { t -> t[4] = 0x10 },
        "byte order" to { t -> t[0] = 'X'.code.toByte(); t[1] = 'X'.code.toByte() },
        "magic" to { t -> t[3] = 43 },
    )

    @Test
    fun anOrientationTheReaderCannotReadIsNotTakenForMissingWhenThereIsAThumbnail() {
        for ((name, damage) in unreadableOrientation) {
            val b = HeifBuilder.phone(angle = 3, exifOrientation = null).apply { exifItem(3, 6, damage = damage) }.build().bytes
            assertTrue("$name: ${(plan(b, 90) as? HeifRotate.Plan.Refused)?.reason}", plan(b, 90) is HeifRotate.Plan.Refused)
            assertTrue(name, refusal(b).contains("Exif Orientation"))
        }
    }

    @Test
    fun anOrientationTheReaderCannotReadLeavesTheExifAloneWhenThereIsNoThumbnail() {
        for ((name, damage) in unreadableOrientation) {
            val b = HeifBuilder.phone(angle = 3, exifOrientation = null, thumbnail = false).apply { exifItem(3, 6, damage = damage) }.build().bytes
            val p = ok(b, 90) as HeifRotate.Plan.InPlace
            assertEquals(name, 1, p.patches.size)
            assertNull(name, p.expect.exifOrientation)
        }
    }

    @Test
    fun anExifItemTooShortForATiffBlockIsUnreadableToo() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = null).apply {
            item(3, "Exif", byteArrayOf(0, 0, 0, 6, 'E'.code.toByte(), 'x'.code.toByte()))
            ref("cdsc", 3, primary)
        }.build().bytes
        assertTrue(refusal(b).contains("Exif Orientation"))
    }

    @Test
    fun anExifOrientationAlreadyRightIsLeftAlone() {
        // irot 0 with Exif 1 turned a whole way round again is the same picture.
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6).build().bytes
        val out = rotated(rotated(rotated(rotated(b, 90), 90), 90), 90)
        assertEquals(6, exifOrientation(out))
        assertTrue(out.contentEquals(b))
    }

    @Test
    fun aLittleEndianExifBlockIsPatchedToo() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = null).apply { exifItem(3, 6, little = true) }
        assertEquals(3, exifOrientation(rotated(b.build().bytes, 90)))
    }

    @Test
    fun anIrotSharedWithAnImageThatMustNotTurnBecomesARotatedCopy() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6)
        // A second, independent picture uses the same irot property (index 3).
        b.item(4, "hvc1", ByteArray(90) { (it + 1).toByte() }, listOf(1, 2, 3))
        val built = b.build()
        val p = ok(built.bytes, 90)
        assertTrue(p is HeifRotate.Plan.Copy)
        val out = rotated(built.bytes, 90)
        assertTrue(out.size > built.bytes.size)
        assertEquals(2, angle(out, 1))
        assertEquals(2, angle(out, 2))
        assertEquals("the other picture keeps its turn", 3, angle(out, 4))
        assertEquals(3, exifOrientation(out))
        assertDataIntact(b, out, except = setOf(3))
        // A property for the new angle was added at the end: every old index still means the same thing.
        val h = HeifLayout.read(ArraySource(out))
        assertEquals(5, h.props.size)
        assertEquals("irot", h.props.last().type)
    }

    @Test
    fun anExistingIrotOfTheRightAngleIsReusedInsteadOfAddingOne() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6)
        val other = b.irot(2)
        b.item(4, "hvc1", ByteArray(90), listOf(1, 2, 3))
        b.item(5, "hvc1", ByteArray(50), listOf(1, other))
        val out = rotated(b.build().bytes, 90)
        val h = HeifLayout.read(ArraySource(out))
        // Index 5 (angle 2) was there already.
        assertEquals(5, h.props.size)
        assertEquals(other, h.propsOf(1).first { it.second.type == "irot" }.first.index)
    }

    @Test
    fun aFileWithoutIrotGetsOneOnThePrimaryAndTheThumbnail() {
        val b = HeifBuilder().apply {
            val ispe = ispe(4000, 3000)
            val hvc = hvcC()
            val ispeT = ispe(320, 240)
            item(1, "hvc1", ByteArray(500) { (it * 7).toByte() }, listOf(hvc, ispe))
            item(2, "hvc1", ByteArray(120) { (it * 3).toByte() }, listOf(hvc, ispeT))
            ref("thmb", 2, 1)
            exifItem(3, 1)
        }
        val built = b.build()
        assertTrue(ok(built.bytes, 90) is HeifRotate.Plan.Copy)
        val out = rotated(built.bytes, 90)
        assertEquals(3, angle(out, 1))
        assertEquals(3, angle(out, 2))
        assertEquals("Exif 1 follows the turn: a quarter turn right is 6", 6, exifOrientation(out))
        assertDataIntact(b, out, except = setOf(3))
        assertEquals(built.bytes.size + 9 + 2, out.size)
    }

    @Test
    fun theAssociationIsEssentialAndTheIrotBoxIsNineBytes() {
        val b = HeifBuilder().apply { item(1, "hvc1", ByteArray(40), listOf(ispe(8, 8))) }
        val out = rotated(b.build().bytes, -90)
        val h = HeifLayout.read(ArraySource(out))
        val assoc = h.ipma.entries.single().assoc.last()
        assertTrue(assoc.essential)
        assertEquals(9L, h.props[assoc.index - 1].box.size)
        assertEquals(1, angle(out, 1))
    }

    @Test
    fun dataAfterMetaMovesByTheGrowthInEveryIlocShape() {
        for (version in 0..2) for (offsetSize in intArrayOf(4, 8)) for (base in intArrayOf(0, 4, 8)) for (two in listOf(false, true)) for (wide in listOf(false, true)) {
            val b = HeifBuilder().apply {
                ilocVersion = version
                this.offsetSize = offsetSize
                baseSize = base
                ipmaWide = wide
                ipmaVersion = if (version == 2) 1 else 0
                val ispe = ispe(64, 48)
                item(1, "hvc1", ByteArray(300) { (it * 5).toByte() }, listOf(ispe), twoExtents = two)
                item(2, "hvc1", ByteArray(60) { (it * 9).toByte() }, listOf(ispe), twoExtents = two)
                ref("thmb", 2, 1)
                exifItem(3, 8)
            }
            val built = b.build()
            val label = "v$version off$offsetSize base$base two=$two wide=$wide"
            val out = try {
                rotated(built.bytes, 90)
            } catch (e: Throwable) {
                throw AssertionError(label, e)
            }
            assertEquals(label, 3, angle(out, 1))
            assertDataIntact(b, out, except = setOf(3))
            assertEquals(label, 6, exifOrientation(out))
        }
    }

    @Test
    fun dataBeforeMetaStaysWhereItIs() {
        val b = HeifBuilder().apply {
            metaFirst = false
            val ispe = ispe(64, 48)
            item(1, "hvc1", ByteArray(300) { (it * 5).toByte() }, listOf(ispe))
            exifItem(3, 8)
        }
        val built = b.build()
        val p = ok(built.bytes, 90) as HeifRotate.Plan.Copy
        assertEquals("the Exif item is before meta", 1, p.headPatches.size)
        val out = rotated(built.bytes, 90)
        assertEquals(built.dataAt.getValue(1), HeifLayout.read(ArraySource(out)).dataRanges(1)!!.single().start.toInt())
        assertDataIntact(b, out, except = setOf(3))
        assertEquals(6, exifOrientation(out))
    }

    @Test
    fun dataInIdatDoesNotMoveAndItsExifIsPatchedInsideTheNewMeta() {
        val b = HeifBuilder().apply {
            ilocVersion = 1
            val ispe = ispe(64, 48)
            item(1, "hvc1", ByteArray(300) { (it * 5).toByte() }, listOf(ispe))
            exifItem(3, 8, inIdat = true)
        }
        val built = b.build()
        val p = ok(built.bytes, 90) as HeifRotate.Plan.Copy
        assertEquals(1, p.metaPatches.size)
        val out = rotated(built.bytes, 90)
        assertEquals(6, exifOrientation(out))
        assertDataIntact(b, out, except = setOf(3))
    }

    @Test
    fun exifInIdatIsPatchedInPlaceWhenNothingElseNeedsToChange() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = null).apply {
            ilocVersion = 1
            exifItem(3, 6, inIdat = true)
        }
        val out = rotated(b.build().bytes, 90)
        assertEquals(3, exifOrientation(out))
        assertEquals(2, angle(out, 1))
    }

    @Test
    fun anAuxiliaryImageThatTurnsLikeThePrimaryTurnsWithIt() {
        val b = HeifBuilder().apply {
            val ispe = ispe(64, 48)
            val irot = irot(3)
            val ispeG = ispe(32, 24)
            item(1, "hvc1", ByteArray(200), listOf(ispe, irot))
            item(2, "hvc1", ByteArray(80), listOf(ispeG, irot)) // a gain map with the same turn
            ref("auxl", 2, 1)
        }
        val built = b.build()
        assertTrue(ok(built.bytes, 90) is HeifRotate.Plan.InPlace)
        val out = rotated(built.bytes, 90)
        assertEquals(2, angle(out, 1))
        assertEquals("the gain map turns with the picture it belongs to", 2, angle(out, 2))
    }

    @Test
    fun aThumbnailOfTheThumbnailAndTwoAuxiliariesAllTurn() {
        val b = HeifBuilder().apply {
            val i = ispe(64, 48)
            val r = irot(1)
            item(1, "hvc1", ByteArray(200), listOf(i, r))
            item(2, "hvc1", ByteArray(80), listOf(i, r))
            item(3, "hvc1", ByteArray(60), listOf(i, r))
            item(4, "hvc1", ByteArray(40), listOf(i, r))
            ref("thmb", 2, 1)
            ref("auxl", 3, 1)
            ref("thmb", 4, 3)
            exifItem(5, 1)
        }
        val out = rotated(b.build().bytes, 90)
        for (id in 1L..4L) assertEquals(0, angle(out, id))
    }

    @Test
    fun aPictureThatIsNotTheThumbnailOrAuxiliaryOfThePrimaryIsLeftAlone() {
        val b = HeifBuilder().apply {
            val i = ispe(64, 48)
            item(1, "hvc1", ByteArray(200), listOf(i, irot(1)))
            item(2, "hvc1", ByteArray(80), listOf(i, irot(2)))
        }
        val out = rotated(b.build().bytes, 90)
        assertEquals(0, angle(out, 1))
        assertEquals(2, angle(out, 2))
    }

    @Test
    fun tilesOfAGridAreNotTurnedOnlyTheGridIs() {
        val b = HeifBuilder().apply {
            val i = ispe(1024, 512)
            val t = ispe(512, 512)
            val hv = hvcC()
            item(1, "grid", ByteArray(8), listOf(i, irot(3)))
            item(2, "hvc1", ByteArray(100), listOf(t, hv))
            item(3, "hvc1", ByteArray(100) { 1 }, listOf(t, hv))
            ref("dimg", 1, 2, 3)
        }
        val out = rotated(b.build().bytes, 90)
        assertEquals(2, angle(out, 1))
        assertEquals(0, angle(out, 2))
        assertEquals(0, angle(out, 3))
    }

    @Test
    fun aMirroredCroppedOrDoublyTurnedPrimaryIsRefused() {
        val mirror = HeifBuilder().apply { item(1, "hvc1", ByteArray(40), listOf(ispe(8, 8), imir())) }
        assertTrue(refusal(mirror.build().bytes).contains("mirrored"))
        val cropAfter = HeifBuilder().apply { item(1, "hvc1", ByteArray(40), listOf(ispe(8, 8), irot(1), clap())) }
        assertTrue(refusal(cropAfter.build().bytes).contains("crops after"))
        val two = HeifBuilder().apply { item(1, "hvc1", ByteArray(40), listOf(ispe(8, 8), irot(1), irot(2))) }
        assertTrue(refusal(two.build().bytes).contains("2 irot"))
        val cropBefore = HeifBuilder().apply { item(1, "hvc1", ByteArray(40), listOf(ispe(8, 8), clap(), irot(1))) }
        assertEquals(0, angle(rotated(cropBefore.build().bytes, 90), 1))
    }

    @Test
    fun aMirroredPictureElsewhereInTheFileDoesNotStopTheRotate() {
        val b = HeifBuilder().apply {
            val i = ispe(8, 8)
            item(1, "hvc1", ByteArray(40), listOf(i, irot(1)))
            item(2, "hvc1", ByteArray(40), listOf(i, imir()))
        }
        assertEquals(0, angle(rotated(b.build().bytes, 90), 1))
    }

    @Test
    fun anItemWithoutPropertiesAndAnIrotOfTheWrongSizeAreRefused() {
        val none = HeifBuilder().apply { item(1, "hvc1", ByteArray(40), emptyList()) }
        assertTrue(refusal(none.build().bytes).contains("no properties"))
        val odd = HeifBuilder().apply { item(1, "hvc1", ByteArray(40), listOf(ispe(8, 8), prop(Isobmff.box("irot", byteArrayOf(1, 2))))) }
        assertTrue(refusal(odd.build().bytes).contains("irot"))
    }

    @Test
    fun aPropertyIndexThatDoesNotFitSevenBitsIsRefusedNotWrapped() {
        val b = HeifBuilder().apply {
            val i = ispe(8, 8)
            repeat(126) { colr() }
            item(1, "hvc1", ByteArray(40), listOf(i))
        }
        // 127 properties exist; the new irot would be number 128 and the 7-bit index tops out at 127.
        assertTrue(refusal(b.build().bytes).contains("does not fit"))
        val wide = HeifBuilder().apply {
            ipmaWide = true
            val i = ispe(8, 8)
            repeat(126) { colr() }
            item(1, "hvc1", ByteArray(40), listOf(i))
        }
        assertEquals(3, angle(rotated(wide.build().bytes, 90), 1))
    }

    @Test
    fun aWholeTurnOrAnOddAngleIsNotARotate() {
        val built = HeifBuilder.phone().build().bytes
        assertTrue(refusal(built, 0).contains("not a quarter turn"))
        assertTrue(refusal(built, 360).contains("not a quarter turn"))
        assertTrue(refusal(built, 45).contains("not a quarter turn"))
        assertEquals(1, angle(rotated(HeifBuilder.phone(angle = 0, exifOrientation = 1).build().bytes, 270), 1))
    }

    @Test
    fun dataOnBothSidesOfMetaIsRefusedBecauseItCannotBeMovedRight() {
        val b = HeifBuilder().apply {
            val i = ispe(8, 8)
            item(1, "hvc1", ByteArray(40), listOf(i), twoExtents = true)
        }
        val built = b.build()
        // Move the second extent in front of the meta box by editing the iloc entry: offset 0 (inside ftyp) is before meta.
        val bytes = built.bytes.copyOf()
        val h = HeifLayout.read(ArraySource(bytes))
        val second = h.iloc.items[0].extents[1]
        Isobmff.putUint(bytes, h.metaStart.toInt() + second.offsetAt, 4, 0L)
        assertTrue(refusal(bytes).contains("both sides"))
    }

    @Test
    fun verifyCatchesAWrongAngleAChangedItemAndAStrayByte() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6)
        b.item(4, "hvc1", ByteArray(90) { (it + 1).toByte() }, listOf(1, 2, 3))
        val built = b.build().bytes
        val p = ok(built, 90)
        val good = apply(built, p)
        assertNull(HeifRotate.verify(ArraySource(built), ArraySource(good), p))
        val h = HeifLayout.read(ArraySource(good))
        // An item's picture bytes changed.
        val damaged = good.copyOf().also { it[h.dataRanges(1)!!.single().start.toInt() + 3] = 0x55 }
        assertNotNull(HeifRotate.verify(ArraySource(built), ArraySource(damaged), p))
        // The file is the original, not rotated.
        assertNotNull(HeifRotate.verify(ArraySource(built), ArraySource(built), p))
        // A byte changed in the last item's data.
        val stray = good.copyOf().also { it[it.size - 2] = (it[it.size - 2] + 1).toByte() }
        assertNotNull(HeifRotate.verify(ArraySource(built), ArraySource(stray), p))
        // A file cut short.
        assertNotNull(HeifRotate.verify(ArraySource(built), ArraySource(good.copyOf(good.size - 30)), p))
    }

    @Test
    fun verifyCatchesAnInPlacePatchThatTouchedSomethingElse() {
        val built = HeifBuilder.phone(angle = 3, exifOrientation = 6).build().bytes
        val p = ok(built, 90) as HeifRotate.Plan.InPlace
        val good = apply(built, p)
        assertNull(HeifRotate.verify(ArraySource(built), ArraySource(good), p))
        // A free byte inside the hvcC property changed too.
        val h = HeifLayout.read(ArraySource(good))
        val hvc = h.props.first { it.type == "hvcC" }
        val bad = good.copyOf().also { it[(h.metaStart + hvc.box.body).toInt() + 5] = 0x7E }
        assertNotNull(HeifRotate.verify(ArraySource(built), ArraySource(bad), p))
    }

    @Test
    fun nothingIsReadPastTheEndOfTheFileWhilePlanning() {
        val built = HeifBuilder.phone().build().bytes
        val src = object : ByteSource {
            override val size: Long = built.size.toLong()
            override fun read(offset: Long, length: Int): ByteArray {
                if (offset < 0 || length < 0) throw AssertionError("read($offset, $length)")
                if (offset >= size || length == 0) return ByteArray(0)
                return built.copyOfRange(offset.toInt(), minOf(size, offset + length).toInt())
            }
        }
        assertTrue(HeifRotate.plan(src, 90) is HeifRotate.Plan.Ok)
    }

    @Test
    fun planningNeverThrowsOnDamagedFiles() {
        val builders = listOf(
            HeifBuilder.phone(),
            HeifBuilder.phone(angle = 0, exifOrientation = 6).apply { ipmaWide = true },
            HeifBuilder.phone().apply { ilocVersion = 2; baseSize = 4; offsetSize = 8; ipmaVersion = 1 },
        )
        val rnd = java.util.Random(11)
        for (b in builders) {
            val built = b.build()
            val bytes = built.bytes
            for (cut in 0 until bytes.size step 5) HeifRotate.plan(ArraySource(bytes.copyOf(cut)), 90)
            repeat(6000) {
                val x = bytes.copyOf()
                repeat(1 + rnd.nextInt(4)) { x[rnd.nextInt(built.metaEnd)] = rnd.nextInt(256).toByte() }
                val p = HeifRotate.plan(ArraySource(x), if (rnd.nextBoolean()) 90 else -90)
                // A plan that comes back is always a verifiable one.
                if (p is HeifRotate.Plan.Ok) {
                    val out = ByteArrayOutputStream()
                    if (p is HeifRotate.Plan.Copy) p.write(ArraySource(x), out) else apply(x, p).let { out.write(it) }
                    HeifRotate.verify(ArraySource(x), ArraySource(out.toByteArray()), p)
                }
            }
        }
    }

    @Test
    fun anOversizedFieldCannotMakeTheShiftWrap() {
        // 4-byte offsets that would pass 2^32 once shifted: refused, not truncated.
        val b = HeifBuilder().apply {
            item(1, "hvc1", ByteArray(40), listOf(ispe(8, 8)))
        }
        val built = b.build()
        val bytes = built.bytes.copyOf()
        val h = HeifLayout.read(ArraySource(bytes))
        val e = h.iloc.items[0].extents[0]
        Isobmff.putUint(bytes, h.metaStart.toInt() + e.offsetAt, 4, 0xFFFFFFF8L)
        // The iloc now points past the file: refused at the read.
        assertTrue(plan(bytes, 90) is HeifRotate.Plan.Refused)
    }

    // ---- review fixes: boxes with a 16-byte header, derived and grouped items, items that do not turn alike, bounds ----

    private fun metaHeaderLen(b: ByteArray): Int = Isobmff.boxes(ArraySource(b), 0, b.size.toLong(), lenient = true).first { it.type == "meta" }.headerLen

    @Test
    fun aMetaIprpAndIpmaWithA16ByteHeaderArePatchedInPlace() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply { largeMeta = true; largeIprp = true; largeIpma = true }
        val built = b.build().bytes
        assertEquals(16, metaHeaderLen(built))
        assertTrue(ok(built, 90) is HeifRotate.Plan.InPlace)
        val out = rotated(built, 90)
        assertEquals(2, angle(out, 1))
        assertEquals(2, angle(out, 2))
        assertEquals(3, exifOrientation(out))
        assertEquals(built.size, out.size)
    }

    @Test
    fun aRebuiltMetaKeepsTheSixteenByteHeadersSoTheOffsetsAreRight() {
        // No irot yet: the meta box is rebuilt. Meta, iprp and ipma each keep their 16-byte header, so meta grows by exactly 9 + 2.
        val b = HeifBuilder().apply {
            largeMeta = true; largeIprp = true; largeIpma = true
            val ispe = ispe(4000, 3000)
            val hvc = hvcC()
            val ispeT = ispe(320, 240)
            item(1, "hvc1", ByteArray(500) { (it * 7).toByte() }, listOf(hvc, ispe))
            item(2, "hvc1", ByteArray(120) { (it * 3).toByte() }, listOf(hvc, ispeT))
            ref("thmb", 2, 1)
            exifItem(3, 1)
        }
        val built = b.build()
        assertTrue(ok(built.bytes, 90) is HeifRotate.Plan.Copy)
        val out = rotated(built.bytes, 90)
        assertEquals(built.bytes.size + 9 + 2, out.size)
        assertEquals(16, metaHeaderLen(out))
        assertEquals(3, angle(out, 1))
        assertEquals(3, angle(out, 2))
        assertDataIntact(b, out, except = setOf(3))
    }

    @Test
    fun aToneMapItemIsRefusedEvenWhenNothingIsDerivedFromTheFamily() {
        // A tmap whose dimg points only at an image outside the family: only the tmap rule can refuse it.
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply {
            item(4, "hvc1", ByteArray(60) { 5 }, listOf(1, 2))
            item(5, "tmap", ByteArray(20) { 6 })
            ref("dimg", 5, 4)
        }
        val reason = refusal(b.build().bytes)
        assertTrue(reason, reason.contains("tone-map"))
    }

    @Test
    fun anItemMadeFromAFamilyMemberIsRefusedWhateverItsType() {
        // An identity or overlay item over a family member, with no tmap in the file: only the dimg rule can refuse it.
        for (type in listOf("iden", "iovl")) {
            val b = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply {
                item(5, type, ByteArray(1))
                ref("dimg", 5, 2)
            }
            val reason = refusal(b.build().bytes)
            assertTrue("$type: $reason", reason.contains("derived (dimg)"))
        }
        // The same item over a picture outside the family is nobody's business.
        val outside = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply {
            item(4, "hvc1", ByteArray(60) { 5 }, listOf(1, 2))
            item(5, "iden", ByteArray(1))
            ref("dimg", 5, 4)
        }
        assertTrue(ok(outside.build().bytes, 90) is HeifRotate.Plan.InPlace)
    }

    @Test
    fun aGroupBoxMakesTheFileRefused() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply {
            extraMetaChildren += Isobmff.box("grpl", Isobmff.box("altr", ByteArray(4), Isobmff.be32(1), Isobmff.be32(1), Isobmff.be32(2)))
        }
        assertTrue(refusal(b.build().bytes).contains("group"))
    }

    @Test
    fun aGridPrimaryWhoseTilesAreNotTheFamilyStillTurns() {
        // The grid is the primary; its tiles are the target of its own dimg reference and are not turned.
        val b = HeifBuilder().apply {
            val i = ispe(128, 64)
            val r = irot(0)
            item(1, "grid", ByteArray(8), listOf(i, r))
            item(2, "hvc1", ByteArray(100), listOf(hvcC(), ispe(64, 64)))
            item(3, "hvc1", ByteArray(100) { 1 }, listOf(hvcC(), ispe(64, 64)))
            ref("dimg", 1, 2, 3)
        }
        val out = rotated(b.build().bytes, 90)
        assertEquals(3, angle(out, 1))
        assertEquals(0, angle(out, 2))
    }

    @Test
    fun aFamilyItemThatDoesNotTurnLikeThePrimaryIsRefusedNotGivenAnIrot() {
        val b = HeifBuilder().apply {
            val i = ispe(64, 48)
            item(1, "hvc1", ByteArray(200), listOf(i, irot(3)))
            item(2, "hvc1", ByteArray(80), listOf(i))
            ref("thmb", 2, 1)
            exifItem(3, 6)
        }
        assertTrue(refusal(b.build().bytes).contains("turned differently"))
        val other = HeifBuilder().apply {
            val i = ispe(64, 48)
            item(1, "hvc1", ByteArray(200), listOf(i, irot(3)))
            item(2, "hvc1", ByteArray(80), listOf(i, irot(1)))
            ref("auxl", 2, 1)
            exifItem(3, 6)
        }
        assertTrue(refusal(other.build().bytes).contains("turned differently"))
    }

    @Test
    fun verifyNoticesWhenAFamilyItemLosesOrReordersAPropertyOtherThanIrot() {
        val before = HeifBuilder.phone(angle = 3, exifOrientation = 6).build().bytes
        val plan = ok(before, 90)
        // The expected result but for the thumbnail's own properties swapped (hvcC and ispe): a writer bug the angles alone do not show.
        val after = HeifBuilder().apply {
            val ispe = ispe(4000, 3000)
            val hvc = hvcC()
            val irot = irot(2)
            val ispeT = ispe(320, 240)
            item(1, "hvc1", ByteArray(500) { (it * 7).toByte() }, listOf(hvc, ispe, irot))
            item(2, "hvc1", ByteArray(120) { (it * 3).toByte() }, listOf(ispeT, hvc, irot))
            ref("thmb", 2, 1)
            exifItem(3, 3)
        }.build().bytes
        val why = HeifRotate.verify(ArraySource(before), ArraySource(after), plan)
        assertNotNull(why)
        assertTrue(why!!, why.contains("properties"))
        // The same file with the properties in order is fine as far as the family goes (only the layout of the file differs).
        val fine = HeifBuilder().apply {
            val ispe = ispe(4000, 3000)
            val hvc = hvcC()
            val irot = irot(2)
            val ispeT = ispe(320, 240)
            item(1, "hvc1", ByteArray(500) { (it * 7).toByte() }, listOf(hvc, ispe, irot))
            item(2, "hvc1", ByteArray(120) { (it * 3).toByte() }, listOf(hvc, ispeT, irot))
            ref("thmb", 2, 1)
            exifItem(3, 3)
        }.build().bytes
        val whyNot = HeifRotate.verify(ArraySource(before), ArraySource(fine), plan)
        assertTrue(whyNot, whyNot == null || !whyNot.contains("properties"))
    }

    @Test
    fun anIpmaThatListsAnItemTwiceIsRefused() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply { duplicateIpmaFor = 1 }
        assertTrue(refusal(b.build().bytes).contains("twice"))
    }

    @Test
    fun anIlocWithNoLengthFieldIsRefusedBeforeItsExtentsAreCounted() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply { lengthSize = 0 }
        assertTrue(refusal(b.build().bytes).contains("no length field"))
        // Nor with no offset field either: zero-width entries are what a hostile count could multiply for free.
        val none = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply { lengthSize = 0; offsetSize = 0; baseSize = 4 }
        assertTrue(refusal(none.build().bytes).contains("no length field"))
    }

    @Test
    fun anIlocThatClaimsMoreExtentsThanItsBoxCanHoldIsRefusedWithoutAllocatingThem() {
        val built = HeifBuilder.phone(angle = 3, exifOrientation = 6).build().bytes
        val h = HeifLayout.read(ArraySource(built))
        // The extent count of the first item (a u16 before its first extent) becomes 65535.
        val countAt = h.metaStart.toInt() + h.iloc.items[0].extents[0].offsetAt - 2
        val bad = built.copyOf()
        bad[countAt] = 0xFF.toByte()
        bad[countAt + 1] = 0xFF.toByte()
        assertTrue(refusal(bad), refusal(bad).contains("extents past the end of its box"))
    }

    @Test
    fun anInfeThatEndsBeforeItsItemIdIsRefusedNotReadIntoTheNextBox() {
        val b = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply { truncatedInfe = true }
        assertTrue(refusal(b.build().bytes).contains("before its item id"))
    }
}
