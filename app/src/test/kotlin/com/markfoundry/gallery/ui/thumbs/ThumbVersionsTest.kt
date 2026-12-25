package com.markfoundry.gallery.ui.thumbs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A replaced original keeps its uri: its thumbnail key must change, or the grid shows the old picture from memory. */
class ThumbVersionsTest {
    @Test
    fun aReplacedFileGetsANewKeyAndOthersKeepTheirs() {
        val uri = "content://media/external/images/media/9001"
        val other = "content://media/external/images/media/9002"
        val before = ThumbVersions.key(uri, 320, ThumbVersions.of(uri))
        assertEquals("$uri@320", before)
        val v = ThumbVersions.bump(uri)
        val after = ThumbVersions.key(uri, 320, ThumbVersions.of(uri))
        assertNotEquals(before, after)
        assertEquals("$uri@320#$v", after)
        assertEquals(v + 1, ThumbVersions.bump(uri))
        assertEquals("$other@320", ThumbVersions.key(other, 320, ThumbVersions.of(other)))
    }

    @Test
    fun theOldKeysOfThatUriAreFoundForEvictionAndNoOthers() {
        val uri = "content://media/external/images/media/12"
        assertTrue(ThumbVersions.isKeyOf("$uri@320", uri))
        assertTrue(ThumbVersions.isKeyOf("$uri@640#2", uri))
        assertTrue(ThumbVersions.isKeyOf(uri, uri))
        assertFalse(ThumbVersions.isKeyOf("${uri}3@320", uri))
        assertFalse(ThumbVersions.isKeyOf("content://media/external/images/media/1@320", uri))
    }
}
