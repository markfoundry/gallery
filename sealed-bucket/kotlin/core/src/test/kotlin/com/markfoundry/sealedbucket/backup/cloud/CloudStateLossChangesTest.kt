package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [CloudState.lossChanges] moves when the list of lost files changes, and only then: a host shows "backed up" by that list. */
class CloudStateLossChangesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun state() = CloudState(File(tmp.root, "cloud-state.json"))

    private fun count() = CloudState.lossChanges.value

    @Test
    fun aCheckThatFindsAFileLostMovesTheCountAndOneThatFindsTheSameDoesNot() {
        val state = state()
        val before = count()
        state.setReconciled(atMs = 1, nextSeq = 2, newLost = listOf("aa"), newDamaged = 0)
        assertEquals(before + 1, count())
        state.setReconciled(atMs = 2, nextSeq = 2, newLost = listOf("aa"), newDamaged = 0)
        assertEquals("the same list is no change", before + 1, count())
        state.setReconciled(atMs = 3, nextSeq = 2, newLost = emptyList(), newDamaged = 0)
        assertEquals("a file put right is one", before + 2, count())
    }

    @Test
    fun theEndOfARunMovesTheCountOnlyWhenTheListChanged() {
        val state = state()
        val before = count()
        state.setLoss(listOf("aa", "bb"), damagedSegments = 0)
        assertEquals(before + 1, count())
        state.setLoss(listOf("bb", "aa"), damagedSegments = 0)
        state.setLoss(listOf("aa", "bb"), damagedSegments = 3)
        assertEquals("the same files, or only another count of damaged parts, is no change", before + 1, count())
        state.setLoss(listOf("aa"), damagedSegments = 3)
        assertEquals(before + 2, count())
        assertTrue("another instance on the same file reads what was written", "aa" in state().lostIds())
    }
}
