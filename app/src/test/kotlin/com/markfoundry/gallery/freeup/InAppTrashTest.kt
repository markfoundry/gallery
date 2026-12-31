package com.markfoundry.gallery.freeup

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The one time kept of the app's other Trash requests: it only goes forward, and anything unsure claims nothing. */
class InAppTrashTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dir by lazy { File(tmp.root, FreeUpStore.DIR) }

    @Before
    fun clean() = InAppTrash.forget()

    @After
    fun after() = InAppTrash.forget()

    @Test
    fun withNoTimeKeptTheFirstLookKeepsNowSoNothingAskedBeforeIsEverClaimed() {
        // An update from a build that kept none: its Vault may have trashed something an hour ago.
        assertEquals(3_000L, InAppTrash.lastAt(dir, 3_000))
        InAppTrash.forget() // a new process
        assertEquals(3_000L, InAppTrash.lastAt(dir, 9_000))
    }

    @Test
    fun aTimeIsKeptAcrossARestart() {
        assertTrue(InAppTrash.sent(dir, 5_000))
        InAppTrash.forget() // a new process
        assertEquals(5_000L, InAppTrash.lastAt(dir, 9_000))
    }

    @Test
    fun theTimeNeverGoesBackWhenTheClockDoes() {
        InAppTrash.sent(dir, 9_000)
        InAppTrash.sent(dir, 4_000)
        InAppTrash.forget()
        assertEquals(9_000L, InAppTrash.lastAt(dir, 1_000))
    }

    @Test
    fun aDamagedFileOrAWriteThatNeverFinishedClaimsNothing() {
        InAppTrash.sent(dir, 5_000)
        InAppTrash.forget()
        File(dir, InAppTrash.FILE).writeText("{")
        assertEquals(6_000L, InAppTrash.lastAt(dir, 6_000)) // not known: now, so nothing asked before it is claimed
        File(dir, InAppTrash.FILE).delete()
        File(dir, "${InAppTrash.FILE}.tmp").writeText("""{"at":1}""")
        assertEquals(6_500L, InAppTrash.lastAt(dir, 6_500))
        // Written whole again, so a restart is not stuck on it.
        assertFalse(File(dir, "${InAppTrash.FILE}.tmp").exists())
        InAppTrash.forget()
        assertEquals(6_500L, InAppTrash.lastAt(dir, 6_600))
        // The next request writes it whole again.
        assertTrue(InAppTrash.sent(dir, 7_000))
        InAppTrash.forget()
        assertEquals(7_000L, InAppTrash.lastAt(dir, 8_000))
    }

    @Test
    fun aWriteThatNeverFinishedKeepsTheLaterOfNowAndWhatItHeld() {
        assertTrue(InAppTrash.sent(dir, 5_000))
        InAppTrash.forget()
        // Its time was written whole, then the process died before the rename; the clock was set back since.
        File(dir, "${InAppTrash.FILE}.tmp").writeText("""{"at":9000}""")
        assertEquals(9_000L, InAppTrash.lastAt(dir, 7_000))
        InAppTrash.forget()
        assertEquals(9_000L, InAppTrash.lastAt(dir, 7_100))
    }

    @Test
    fun aWriteThatFailsTakesTheOlderTimeAwaySoARestartClaimsNothingBeforeIt() {
        assertTrue(InAppTrash.sent(dir, 5_000))
        // The next write cannot even start its temporary file (a link into a folder that is not there).
        val tmpLink = File(dir, "${InAppTrash.FILE}.tmp").toPath()
        Files.createSymbolicLink(tmpLink, File(tmp.root, "missing/at.json").toPath())
        assertFalse(InAppTrash.sent(dir, 7_000))
        assertEquals(Long.MAX_VALUE, InAppTrash.lastAt(dir, 7_500)) // nothing can be kept now, so nothing is claimed
        InAppTrash.forget() // a restart, the write working again
        Files.delete(tmpLink)
        // Not the older 5,000 left on disk: the first look's now, so nothing asked before the failed request is claimed.
        assertEquals(8_000L, InAppTrash.lastAt(dir, 8_000))
    }
}
