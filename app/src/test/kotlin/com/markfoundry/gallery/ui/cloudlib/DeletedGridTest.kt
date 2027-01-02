package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteRun
import com.markfoundry.gallery.backup.cloud.removal.folderPrint
import com.markfoundry.gallery.backup.cloud.removal.foldered
import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.gallery.backup.cloud.removal.DeleteLook
import com.markfoundry.gallery.backup.cloud.removal.DeleteNotes
import com.markfoundry.gallery.backup.cloud.removal.HeldItem
import com.markfoundry.gallery.backup.cloud.removal.HeldKind
import com.markfoundry.gallery.backup.cloud.removal.noted
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** "Deleted from cloud" as a grid: each action takes exactly its part of the selection, and a tile is blurred unless known not private. */
class DeletedGridTest {
    @get:Rule val tmp = TemporaryFolder()

    private val day = 86_400_000L
    private fun id(n: Int) = "%02x".format(n).repeat(32)
    private fun held(n: Int, kind: HeldKind = HeldKind.HELD, asked: Boolean = false, private: Boolean? = false) =
        HeldItem(id(n), atMs = n.toLong(), purgeAfterMs = 12 * day, kind = kind, asked = asked, isPrivate = private)

    private val items = listOf(held(1), held(2, HeldKind.BEING_ERASED), held(3, HeldKind.DUE), held(4, asked = true), held(5, HeldKind.KEPT))
    private fun ids(vararg n: Int) = n.mapTo(HashSet()) { CloudTiles.tileId(id(it)) }

    @Test
    fun eachActionTakesExactlyTheSelectedItemsItCanAct() {
        val chosen = DeletedGrid.chosen(items, ids(1, 2, 3, 4))
        assertEquals(listOf(id(1), id(2), id(3), id(4)), chosen.map { it.id })
        assertEquals(listOf(id(1), id(2)), DeletedGrid.toPutBack(chosen).map { it.id })
        assertEquals(listOf(id(1)), DeletedGrid.toErase(chosen).map { it.id })
        assertTrue(DeletedGrid.chosen(items, emptySet()).isEmpty())
    }

    @Test
    fun theSelectionDropsWhatLeftTheList() {
        assertEquals(ids(1, 5), DeletedGrid.kept(ids(1, 5, 9), items))
        assertTrue(DeletedGrid.kept(ids(1), emptyList()).isEmpty())
    }

    @Test
    fun aTileIsBlurredUnlessThisPhoneNotedThatItWasNotPrivate() {
        assertFalse(DeletedGrid.thumb(held(1, private = false), 192, 1, 2).isPrivate)
        assertTrue(DeletedGrid.thumb(held(1, private = true), 192, 1, 2).isPrivate)
        assertTrue("not known", DeletedGrid.thumb(held(1, private = null), 192, 1, 2).isPrivate)
        assertFalse("after the lock agreed", DeletedGrid.thumb(held(1, private = null), 192, 1, 2, revealed = true).isPrivate)
        assertFalse(DeletedGrid.thumb(held(1), 192, 1, 2).meteredOk)
        assertFalse("nothing to ask for", DeletedGrid.thumb(held(1, HeldKind.ERASED_ON_PHONE), 192, 1, 2).hasThumb)
    }

    @Test
    fun aTileShowsDaysLeftOnlyWhileTheItemIsHeldAndCanBeErased() {
        assertEquals(12, DeletedGrid.days(held(1), 0, cannotErase = false))
        assertEquals(0, DeletedGrid.days(held(1), 0, cannotErase = true))
        assertEquals(0, DeletedGrid.days(held(1, HeldKind.DUE), 0, cannotErase = false))
        assertEquals(0, DeletedGrid.days(held(1, asked = true), 0, cannotErase = false))
    }

    @Test
    fun whatWasNotedAtTheDeleteComesBackWithTheHeldItem() {
        val file = File(tmp.newFolder(), DeleteNotes.FILE_NAME)
        DeleteNotes(file, "s").remember(listOf(DeleteItem(id(1), 1, false, false, takenMs = 77, isPrivate = false, folderPrint = folderPrint("DCIM/Family/")), DeleteItem(id(2), 1, false, false)))
        val looks = DeleteNotes(file, "s").looks()
        val back = noted(listOf(held(1, private = null), held(2, private = null)), looks)
        assertEquals(77L, back[0].dateTakenMs)
        assertEquals(false, back[0].isPrivate)
        assertEquals("the folder mark is kept in the file", folderPrint("DCIM/Family/"), back[0].folderPrint)
        assertEquals("nothing noted: not known", null, back[1].isPrivate)
        DeleteNotes(file, "s").forget(listOf(id(1)))
        assertTrue(DeleteNotes(file, "s").looks().isEmpty())
        // A file written before these were noted still gives its sizes.
        file.writeText("""{"stamp":"s","sizes":{"${id(3)}":[5,0]}}""")
        assertEquals(5L to false, DeleteNotes(file, "s").sizeOf(id(3)))
        assertTrue(DeleteNotes(file, "s").looks().isEmpty())
        file.writeText("""{"stamp":"s","looks":{"${id(3)}":[5,1]}}""")
        assertEquals("a note with no folder mark", DeleteLook(5, true, null), DeleteNotes(file, "s").looks()[id(3)])
    }

    @Test
    fun theFolderMarkNeverHoldsBackOrLosesADelete() = runBlocking {
        val items = (1..4).map { DeleteItem(id(it), 1, false, false, isPrivate = false) }
        var now = 0L
        val slow = foldered(items, { now += 600; "a/" }, budgetMs = 1_000) { now }
        assertEquals(items.map { it.id }, slow.map { it.id })
        assertEquals("only what fitted in the time", listOf(true, true, false, false), slow.map { it.folderPrint != null })
        val failing = foldered(items, { if (it == id(2)) error("no segment") else "a/" })
        assertEquals(items.map { it.id }, failing.map { it.id })
        assertEquals(listOf(true, false, true, true), failing.map { it.folderPrint != null })
    }

    @Test
    fun bothOneTapConfirmsWaitForTheSheet() {
        val sheets = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/DeleteSheets.kt"))
        assertEquals(2, Regex(Regex.escape("RedButton(page.button, enabled = page.mayConfirm(typed) && (page.asksCount || settled) && !asking.value)")).findAll(sheets).count())
    }

    /** A PIN-only Vault is unlocked on its own screen: the grid and the item shown larger are still there on the way back. */
    @Test
    fun theGridAndThePreviewSurviveATripToTheVault() {
        val library = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/CloudLibraryScreen.kt"))
        assertTrue(library.contains("var heldOpen by rememberSaveable { mutableStateOf(false) }"))
        val grid = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/DeletedScreen.kt"))
        assertTrue(grid.contains("var previewedId by rememberSaveable { mutableStateOf<String?>(null) }"))
        assertTrue("an unread list closes nothing", grid.contains("if (list?.known != true) return@LaunchedEffect"))
    }

    @Test
    fun aFolderMarkedPrivateAfterTheDeleteBlursTheTile() {
        val item = held(1).copy(folderPrint = folderPrint("DCIM/Family/"))
        assertFalse(DeletedGrid.thumb(item, 192, 1, 2).isPrivate)
        val marked = setOf(folderPrint("DCIM/Family/"))
        assertTrue(DeletedGrid.thumb(item, 192, 1, 2, marked = marked).isPrivate)
        assertFalse("shown behind the lock", DeletedGrid.thumb(item, 192, 1, 2, revealed = true, marked = marked).isPrivate)
        assertFalse("the note holds no name", "Family" in folderPrint("DCIM/Family/"))
    }

    @Test
    fun anItemNotedWithNoFolderIsBlurredOnceAnyFolderIsPrivate() {
        val item = held(1).copy(isPrivate = false, folderPrint = null)
        assertFalse(DeletedGrid.private(item))
        assertTrue(DeletedGrid.private(item, setOf(folderPrint("DCIM/Family/"))))
        assertFalse(DeletedGrid.private(item.copy(folderPrint = folderPrint("DCIM/Camera/")), setOf(folderPrint("DCIM/Family/"))))
    }

    @Test
    fun showAllEndsWhenTheAppLeavesTheScreen() {
        assertFalse(DeletedGrid.revealed(null, 0))
        assertTrue(DeletedGrid.revealed(3, 3))
        assertFalse(DeletedGrid.revealed(3, 4))
    }

    @Test
    fun backWorksWithItemsSelectedAndNoGrid() {
        assertEquals(DeletedGrid.Back.CLEAR, DeletedGrid.back(selected = true, selectMode = true))
        assertEquals(DeletedGrid.Back.STOP_SELECTING, DeletedGrid.back(selected = false, selectMode = true))
        assertEquals(DeletedGrid.Back.CLOSE, DeletedGrid.back(selected = false, selectMode = false))
    }

    @Test
    fun notesGoOnlyForWhatNothingShowsAnyMore() {
        val none = emptySet<String>()
        assertEquals(setOf("a", "b"), CloudDeleteRun.spent(setOf("a", "b"), 2, none, emptyList(), null))
        assertEquals("one was not put back: which is not known", none, CloudDeleteRun.spent(setOf("a", "b"), 1, none, emptyList(), null))
        assertEquals("erased with its file still here stays", setOf("c"), CloudDeleteRun.spent(none, 0, none, listOf("c", "d"), setOf("d")))
        assertEquals("phone files not known", none, CloudDeleteRun.spent(none, 0, none, listOf("c"), null))
        assertEquals("asked again meanwhile", none, CloudDeleteRun.spent(setOf("a"), 1, setOf("a"), emptyList(), null))
    }

    @Test
    fun cancelAndBackAskNothingAndTheItemsAreTakenAtTheTap() {
        val grid = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/DeletedScreen.kt"))
        assertTrue("Cancel and Back only close", grid.contains("onDismiss = { erasing = null },") && grid.contains("onDismiss = { previewedId = null },"))
        assertTrue(grid.contains("when (DeletedGrid.back(selection.active, selectMode)) {"))
        // The erase is handed the list captured by the tap, never the selection as it is later.
        assertTrue(grid.contains("erasing?.let { chosen ->") && grid.contains("deletes, chosen, cannotErase,"))
        assertFalse("no original is asked for", "originals" in grid)
    }
}
