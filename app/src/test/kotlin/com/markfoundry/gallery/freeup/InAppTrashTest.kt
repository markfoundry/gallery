package com.markfoundry.gallery.freeup

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The one time kept of the app's other Trash requests: it only goes forward, and anything unsure reads as "just now". */
class InAppTrashTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dir by lazy { File(tmp.root, FreeUpStore.DIR) }

    @Before
    fun clean() = InAppTrash.forget()

    @After
    fun after() = InAppTrash.forget()

    @Test
    fun noneEverSentIsZeroAndATimeIsKeptAcrossARestart() {
        assertEquals(0L, InAppTrash.lastAt(dir))
        assertTrue(InAppTrash.sent(dir, 5_000))
        InAppTrash.forget() // a new process
        assertEquals(5_000L, InAppTrash.lastAt(dir))
    }

    @Test
    fun theTimeNeverGoesBackWhenTheClockDoes() {
        InAppTrash.sent(dir, 9_000)
        InAppTrash.sent(dir, 4_000)
        InAppTrash.forget()
        assertEquals(9_000L, InAppTrash.lastAt(dir))
    }

    @Test
    fun aDamagedFileOrAWriteThatNeverFinishedIsJustNow() {
        InAppTrash.sent(dir, 5_000)
        InAppTrash.forget()
        File(dir, InAppTrash.FILE).writeText("{")
        assertEquals(Long.MAX_VALUE, InAppTrash.lastAt(dir))
        File(dir, InAppTrash.FILE).delete()
        File(dir, "${InAppTrash.FILE}.tmp").writeText("""{"at":1}""")
        assertEquals(Long.MAX_VALUE, InAppTrash.lastAt(dir))
        // The next request writes it whole again.
        assertTrue(InAppTrash.sent(dir, 7_000))
        InAppTrash.forget()
        assertEquals(7_000L, InAppTrash.lastAt(dir))
    }
}
