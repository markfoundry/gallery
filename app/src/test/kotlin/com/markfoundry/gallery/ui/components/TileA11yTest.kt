package com.markfoundry.gallery.ui.components

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import com.markfoundry.gallery.testItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * A tile's semantics block reads [TileA11y]; when the grid's list, actions or source change and the tile itself does
 * not recompose, the block must still run again, as Compose re-runs a semantics block whose snapshot reads changed.
 */
class TileA11yTest {
    private val observer = SnapshotStateObserver { it() }
    private var runs = 0
    private val a11y = TileA11y(SelectionState(), mutableStateOf(false)) {}

    @Before
    fun start() = observer.start()

    @After
    fun stop() = observer.stop()

    /** Reads what a tile's semantics block reads, and counts how often a change asks for it again. */
    private fun watch() {
        val item = testItem(1)
        observer.observeReads(this, { runs++ }) {
            a11y.describe(item)
            a11y.customActions(item, 0)
        }
    }

    private fun changed(): Int {
        Snapshot.sendApplyNotifications()
        return runs
    }

    @Test
    fun newActionsAskTheTilesForTheirSemanticsAgain() {
        watch()
        a11y.actions = TileActions(share = {}, trash = {}, setFavorite = { _, _ -> })
        assertEquals(1, changed())
    }

    @Test
    fun aNewListAsksAgainTheSameListDoesNot() {
        a11y.items = listOf(testItem(1), testItem(2))
        Snapshot.sendApplyNotifications()
        watch()
        a11y.items = a11y.items
        assertEquals(0, changed())
        a11y.items = listOf(testItem(1))
        assertEquals(1, changed())
    }

    @Test
    fun aNewSourceAsksAgain() {
        watch()
        a11y.source = TileSource(image = { _, _ -> this }, describe = { "Vault photo" })
        assertEquals(1, changed())
    }
}
