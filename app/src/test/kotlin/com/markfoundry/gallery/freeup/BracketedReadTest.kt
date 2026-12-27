package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The bracketed read of design 1.3: the row before and after must agree with each other and with the bytes. */
class BracketedReadTest {
    private val lib = FakeLibrary()
    private val ref = LocalRef(1, video = false, untyped = false)

    @Test
    fun aQuietFileIsReadOnceWhole() {
        lib.add(1)
        val r = BracketedRead.read(lib, ref) as LocalRead.Read
        assertEquals(Fingerprint.of(lib.bytes(1).inputStream()), r.print)
        assertEquals(1, lib.opens.size)
        assertEquals(listOf(1L to false), lib.opens)
    }

    @Test
    fun aWriteDuringTheReadThrowsTheHashAwayAndReadsAgain() {
        lib.add(1)
        lib.onOpen[1] = { lib.edit(1) }
        val r = BracketedRead.read(lib, ref) as LocalRead.Read
        assertEquals(2, lib.opens.size)
        assertEquals(Fingerprint.of(lib.bytes(1).inputStream()), r.print)
    }

    @Test
    fun aFileThatKeepsChangingIsNotRead() {
        lib.add(1)
        val rowOnly = object : LocalPort by lib {
            override fun row(ref: LocalRef): LocalRow? = lib.row(ref)?.let { it.copy(generation = it.generation + lib.opens.size) }
        }
        assertEquals(LocalRead.Changing, BracketedRead.read(rowOnly, ref))
        assertEquals(BracketedRead.TRIES, lib.opens.size)
    }

    @Test
    fun aRowWhoseSizeIsNotTheFilesIsNotBelieved() {
        lib.add(1)
        lib.entries.getValue(1).row = lib.entries.getValue(1).row.copy(sizeBytes = 99)
        assertEquals(LocalRead.Changing, BracketedRead.read(lib, ref))
    }

    @Test
    fun goneOrInTheOtherPlaceOrUnreadable() {
        assertEquals(LocalRead.Gone, BracketedRead.read(lib, ref))
        lib.add(1)
        lib.trash(1)
        assertEquals(LocalRead.Gone, BracketedRead.read(lib, ref, trashed = false))
        assertTrue(BracketedRead.read(lib, ref, trashed = true) is LocalRead.Read)
        lib.rowsFail = true
        assertEquals(LocalRead.NotRead, BracketedRead.read(lib, ref, trashed = true))
        lib.rowsFail = false
        lib.unreadable = setOf(1L)
        assertEquals(LocalRead.NotRead, BracketedRead.read(lib, ref, trashed = true))
    }

    @Test
    fun locationAccessTakenBackEndsTheReadInsteadOfARedactedOne() {
        lib.add(1)
        lib.canReadOriginals = false
        try {
            BracketedRead.read(lib, ref)
            fail("must not read without the original")
        } catch (e: LocationAccessLost) {
            assertTrue(lib.opens.isEmpty())
        }
    }
}
