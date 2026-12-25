package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CameraDetail
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the camera pass may drop the rows of photos it no longer sees: only when their absence proves they are gone. */
class CameraPruneTest {
    private val primary = "external_primary"
    private val card = "1234-ABCD"

    @Test
    fun fullAccessWithEveryKnownVolumeMountedMayPrune() {
        val d = CameraPrune.decide(Access.FULL, setOf(primary), known = setOf(primary))
        assertTrue(d.prune)
        assertEquals(setOf(primary), d.volumes)
    }

    @Test
    fun aFirstPassWithNothingKnownMayPruneAndRemembersTheMountedVolumes() {
        val d = CameraPrune.decide(Access.FULL, setOf(primary, card), known = emptySet())
        assertTrue(d.prune)
        assertEquals(setOf(primary, card), d.volumes)
    }

    @Test
    fun partialAccessNeverPrunesBecauseTheListIsOnlyWhatTheUserPicked() {
        assertFalse(CameraPrune.decide(Access.PARTIAL, setOf(primary), known = setOf(primary)).prune)
        assertFalse(CameraPrune.decide(Access.NONE, setOf(primary), known = setOf(primary)).prune)
    }

    @Test
    fun aMemoryCardThatIsOutKeepsEveryRowBecauseItsPhotosMayOnlyBeThere() {
        val d = CameraPrune.decide(Access.FULL, setOf(primary), known = setOf(primary, card))
        assertFalse(d.prune)
        assertEquals("the card stays known for when it is back", setOf(primary, card), d.volumes)
    }

    @Test
    fun volumesThatCannotBeReadMeanNoPruneAndNothingForgotten() {
        val d = CameraPrune.decide(Access.FULL, mounted = null, known = setOf(primary))
        assertFalse(d.prune)
        assertEquals(setOf(primary), d.volumes)
    }

    @Test
    fun aCardThatAppearsIsAddedToTheKnownVolumes() {
        val d = CameraPrune.decide(Access.FULL, setOf(primary, card), known = setOf(primary))
        assertTrue(d.prune)
        assertEquals(setOf(primary, card), d.volumes)
    }

    @Test
    fun volumesAreRememberedEvenWhenAccessIsPartialSoAfterwardsTheCardIsNotForgotten() {
        val d = CameraPrune.decide(Access.PARTIAL, setOf(primary, card), known = setOf(primary))
        assertFalse(d.prune)
        assertEquals(setOf(primary, card), d.volumes)
    }

    @Test
    fun theVolumesTheWorkerReadsBeforeAndAfterTheLibraryMustAgree() {
        assertEquals(setOf(primary), CameraPrune.stable(setOf(primary, card), setOf(primary)))
        assertEquals(setOf(primary), CameraPrune.stable(setOf(primary), setOf(primary, card)))
        assertEquals(setOf(primary), CameraPrune.stable(setOf(primary), setOf(primary)))
        assertEquals(null, CameraPrune.stable(null, setOf(primary)))
        assertEquals(null, CameraPrune.stable(setOf(primary), null))
    }

    private class MemoryStore : CameraDetailStore {
        val rows = HashMap<Long, CameraDetail>()
        override fun load(): Map<Long, CameraDetail> = HashMap(rows)
        override fun put(rows: Map<Long, CameraDetail>) {
            this.rows += rows
        }
        override fun prune(keep: Set<Long>): Int = rows.keys.filter { it !in keep }.also { gone -> gone.forEach(rows::remove) }.size
        override fun count(): Int = rows.size
        override fun clear() = rows.clear()
        override fun sizeBytes(): Long = 0
    }

    @Test
    fun aPassWithPruneOffKeepsTheRowsOfPhotosItDoesNotSee() = runBlocking {
        val store = MemoryStore()
        store.rows[7] = CameraDetail("Google", "Pixel", null, 1, 1)
        val pass = CameraDetailsPass(store, CameraReader { CameraRead("A", "B", null) })
        pass.run(emptyList(), prune = false)
        assertEquals("a photo on an unmounted card keeps its row", 1, store.rows.size)
        pass.run(emptyList(), prune = true)
        assertEquals(0, store.rows.size)
    }
}
