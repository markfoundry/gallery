package com.markfoundry.gallery.actions

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A hidden (IS_PENDING) row counts as shown only when clearing IS_PENDING changed it (review 1225b, P2 14 follow-up). */
class LibraryCopiesTest {
    @Test
    fun aPublishThatChangedTheRowIsShown() {
        assertTrue(LibraryCopies.published { 1 })
    }

    @Test
    fun aPublishThatChangedNoRowIsNotShown() {
        // The row is gone, access was lost or the volume went away: MediaStore answers 0, not an error.
        assertFalse(LibraryCopies.published { 0 })
    }

    @Test
    fun aPublishThatThrowsIsNotShown() {
        assertFalse(LibraryCopies.published { throw SecurityException("access lost") })
        assertFalse(LibraryCopies.published { throw IllegalStateException("provider died") })
    }
}
