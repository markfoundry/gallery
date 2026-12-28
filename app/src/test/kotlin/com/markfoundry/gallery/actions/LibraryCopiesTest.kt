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
        // The cloud restore's phone port is stricter than published: its store returns the update's own row count and the port refuses anything but
        // exactly one row. It has no catch-all (published's would also take the kill its tests throw at every step), so it is counted as its own check.
        val exactlyOne = Regex("""if \(changed != 1\) throw""")
        val unchecked = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.filter { file ->
            val text = file.readText()
            clears.findAll(text).count() > checks.findAll(text).count() + exactlyOne.findAll(text).count()
        }.map { it.name }.toList()
        val strict = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" && exactlyOne.containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertTrue("only the restore's port uses the exact-one check: $strict", strict == listOf("AndroidRestorePhone.kt"))
        val port = File("src/main/kotlin/com/markfoundry/gallery/backup/cloud/restore/AndroidRestorePhone.kt").readText()
        assertTrue("its count is the update's own", port.contains("override fun publish(uri: String): Int = resolver.update(") && port.contains("val changed = io { store.publish(uri) }"))
        assertTrue("IS_PENDING cleared without LibraryCopies.published in $unchecked", unchecked.isEmpty())
    }
}
