package com.markfoundry.gallery.actions

import java.io.File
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

    @Test
    fun everyPublishInTheAppGoesThroughTheCheck() {
        // An update that clears IS_PENDING and ignores its row count let Move out delete the Vault's only copy and the
        // editor say "Saved" for a file that never appeared: every such update must sit in LibraryCopies.published (or the
        // Vault writer's requirePublished, built on it).
        val clears = Regex("""IS_PENDING,\s*0\)""")
        val checks = Regex("""published\s*\{|requirePublished\([^)]*\)\s*\{""")
        val unchecked = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.filter { file ->
            val text = file.readText()
            clears.findAll(text).count() > checks.findAll(text).count()
        }.map { it.name }.toList()
        assertTrue("IS_PENDING cleared without LibraryCopies.published in $unchecked", unchecked.isEmpty())
    }
}
