package com.markfoundry.gallery.ui.albums

import androidx.compose.material3.SnackbarHostState
import com.markfoundry.gallery.actions.FolderFiles
import com.markfoundry.gallery.actions.FolderOutcome
import com.markfoundry.gallery.convert.AlbumIdJournal
import com.markfoundry.gallery.convert.AlbumRemap
import com.markfoundry.gallery.convert.FileId
import com.markfoundry.gallery.convert.IdChange
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.AlbumView
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.OrganizeFixtures
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.VirtualAlbums
import com.markfoundry.gallery.settings.Look
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The album hub's side of "Merge into another album" (review b46, P2 5): which album's prefs go, the Undo of store AND
 * prefs, a folder merge reaching the file mover as a move of the files the folder has now, and each refusal. A real hub
 * over two store files, a fake file mover and the shell's snackbar host; no phone.
 */
class AlbumHubMergeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val t0 = OrganizeFixtures.now
    private val direct = Executor { it.run() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val messages = SnackbarHostState()
    private var clock = 0L
    private val journal = AlbumIdJournal { clock }
    private val moves = mutableListOf<Triple<List<Long>, String, Boolean>>()
    private var outcome: ((List<MediaItem>) -> FolderOutcome) = { FolderOutcome(it, it.size) }
    private var busy = false
    private val files = FolderFiles { items, folder, move, _, progress ->
        synchronized(moves) { moves += Triple(items.map { it.id }, folder, move) }
        progress(items.size)
        outcome(items)
    }

    private val goa = VirtualAlbums.keyOf("goa")
    private val trips = VirtualAlbums.keyOf("trips")
    private val heic = IdChange(1, 99, FileId("IMG_1.jpg", "DCIM/Camera/", 1_000_000), FileId("IMG_1.heic", "DCIM/Camera/", 400_000))
    private val other = IdChange(7, 70, FileId("IMG_7.jpg", "DCIM/Camera/", 1_000_000), FileId("IMG_7.heic", "DCIM/Camera/", 400_000))

    private val camera = listOf(item(1), item(2))
    private val tripFiles = listOf(item(3, path = "Pictures/Trips/", bucket = "Trips"))
    private val library = camera + tripFiles

    private lateinit var store: JsonFileState<VirtualAlbums>
    private lateinit var prefs: JsonFileState<AlbumPrefs>

    private fun hub(): AlbumHub {
        val names = ArrayDeque(listOf("goa", "trips"))
        store = OrganizeStores.virtualAlbumsAt(File(tmp.root, "virtual_albums.json"), direct)
        prefs = OrganizeStores.albumPrefsAt(File(tmp.root, "album_prefs.json"), direct)
        return AlbumHub(
            store, prefs, scope, { error("no MediaActions in a test") }, messages,
            backupBusy = { busy }, now = { t0 + 100 }, newId = { names.removeFirst() }, files = { files }, ids = journal,
        )
    }

    /** Goa (1, 2) and Trips (3), both of the user's own; Goa hidden with a look, Trips pinned, in the row and with its own look. */
    private fun ownAlbums(hub: AlbumHub) {
        hub.create("Goa", camera)
        hub.create("Trips", tripFiles)
        prefs.update {
            it.pin(trips).showInRow(trips).hide(goa)
                .withView(goa, AlbumView(look = Look.MAGAZINE)).withView(trips, AlbumView(look = Look.COMPACT))
        }
    }

    private fun shown(key: String) = store.flow.value.resolve(library).first { it.key == key }

    private fun said(): String? = messages.currentSnackbarData?.visuals?.message

    private fun await(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for $what (said: ${said()})" }
            Thread.sleep(10)
        }
    }

    @After
    fun end() = scope.cancel()

    @Test
    fun anOwnMergeDropsOnlyTheSourcesPrefsAndUndoPutsTheAlbumsAndThePrefsBack() {
        val hub = hub()
        ownAlbums(hub)
        val albumsBefore = store.flow.value
        val prefsBefore = prefs.flow.value
        hub.confirmMerge(shown(goa), shown(trips), folders = emptyList())

        assertNull(store.flow.value.byKey(goa))
        val after = prefs.flow.value
        assertEquals("the target keeps its pin", listOf(trips), after.pinned)
        assertEquals("and its row card", listOf(trips), after.inRow)
        assertEquals("and its look", Look.COMPACT, after.viewOf(trips).look)
        assertTrue("the source's hiding goes", !after.isHidden(goa))
        assertEquals(AlbumView(), after.viewOf(goa))
        assertEquals("Merged Goa into Trips", said())

        messages.currentSnackbarData!!.performAction()
        await("the Undo") { store.flow.value == albumsBefore }
        assertEquals("Undo puts the source's prefs back too", prefsBefore, prefs.flow.value)
    }

    @Test
    fun anOwnMergeUndoneAfterAHeicConversionFollowsThePhoto() {
        // Review probes probeRemapDuringUndo*: the photo comes back to Goa as the HEIC, and Trips keeps only its own.
        val hub = hub()
        ownAlbums(hub)
        hub.confirmMerge(shown(goa), shown(trips), folders = emptyList())
        journal.recording(listOf(heic)) { store.update { AlbumRemap.apply(it, listOf(heic)) } }
        messages.currentSnackbarData!!.performAction()
        await("the Undo") { store.flow.value.byKey(goa) != null }
        assertEquals(listOf(99L, 2L), store.flow.value.byKey(goa)!!.members.map { it.id })
        assertEquals(listOf(3L), store.flow.value.byKey(trips)!!.members.map { it.id })
    }

    @Test
    fun anOwnMergeUndoneAfterAConversionAndItsRollBackPutsThePhotoBackInTheSource() {
        // Review 2, P2 1 (probe probeHubUndoAfterAConversionAndItsRollBack): the store went 1 -> 99 -> 1.
        val hub = hub()
        ownAlbums(hub)
        hub.confirmMerge(shown(goa), shown(trips), folders = emptyList())
        for (b in listOf(listOf(heic), listOf(heic.reversed()))) journal.recording(b) { store.update { AlbumRemap.apply(it, b) } }
        messages.currentSnackbarData!!.performAction()
        await("the Undo") { store.flow.value.byKey(goa) != null }
        assertEquals(listOf(1L, 2L), store.flow.value.byKey(goa)!!.members.map { it.id })
        assertEquals(listOf(3L), store.flow.value.byKey(trips)!!.members.map { it.id })
    }

    @Test
    fun anUndoWhoseConversionsWereForgottenChangesNothingAndSaysSo() {
        // Review 2, P3 1: a change made after the Undo was forgotten, so the Undo could put back a JPG in Trash.
        val hub = hub()
        ownAlbums(hub)
        hub.confirmMerge(shown(goa), shown(trips), folders = emptyList())
        val undo = messages.currentSnackbarData!!
        journal.recording(listOf(heic)) { store.update { AlbumRemap.apply(it, listOf(heic)) } }
        clock += AlbumIdJournal.MAX_AGE_MS + 1
        journal.recording(listOf(other)) { store.update { AlbumRemap.apply(it, listOf(other)) } }
        val albums = store.flow.value
        val kept = prefs.flow.value
        undo.performAction()
        await("the words") { said() == AlbumText.UNDO_TOO_LATE }
        assertEquals("the merge stands", albums, store.flow.value)
        assertEquals(kept, prefs.flow.value)
    }

    @Test
    fun aDeleteUndoWhoseConversionsWereForgottenChangesNothingAndSaysSo() {
        val hub = hub()
        ownAlbums(hub)
        val gone = hub.delete(goa)!!
        journal.recording(listOf(heic)) { store.update { AlbumRemap.apply(it, listOf(heic)) } }
        clock += AlbumIdJournal.MAX_AGE_MS + 1
        journal.recording(listOf(other)) {}
        val albums = store.flow.value
        hub.restore(gone)
        assertEquals(albums, store.flow.value)
        await("the words") { said() == AlbumText.UNDO_TOO_LATE }
    }

    @Test
    fun aDeleteUndoneAfterAHeicConversionFollowsThePhoto() {
        // Review probe probeInheritedDeleteRestoreAfterRemap: the older Undo of "Delete album" had the same hole.
        val hub = hub()
        ownAlbums(hub)
        val gone = hub.delete(goa)!!
        journal.recording(listOf(heic)) { store.update { AlbumRemap.apply(it, listOf(heic)) } }
        hub.restore(gone)
        assertEquals(listOf(99L, 2L), store.flow.value.byKey(goa)!!.members.map { it.id })
    }

    @Test
    fun anOwnMergeIntoAnAlbumDeletedMeanwhileChangesNothingAndSaysSo() {
        val hub = hub()
        ownAlbums(hub)
        val source = shown(goa)
        val target = shown(trips)
        hub.delete(trips)
        val albums = store.flow.value
        val kept = prefs.flow.value
        hub.confirmMerge(source, target, folders = emptyList())
        assertEquals(albums, store.flow.value)
        assertEquals(kept, prefs.flow.value)
        assertEquals("Trips is no longer here. Nothing changed.", said())
    }

    @Test
    fun aMergeKeepsTheSourcesPrefsWhenTheAlbumsCannotBeSaved() {
        // Review P3 9: a newer version's file is read but never written over, so the merge lives in memory only.
        File(tmp.root, "virtual_albums.json").writeText("""{"version":99,"albums":[]}""")
        val hub = hub()
        assertTrue(store.readOnly)
        ownAlbums(hub)
        val kept = prefs.flow.value
        hub.confirmMerge(shown(goa), shown(trips), folders = emptyList())
        assertNull(store.flow.value.byKey(goa))
        assertEquals(kept, prefs.flow.value)
    }

    @Test
    fun aFolderMergeMovesTheFilesTheSourceHasNowIntoTheTargetAndNeverCopies() {
        val hub = hub()
        val picked = Albums.from(library)
        val takenSince = item(7)
        val now = Albums.from(listOf(takenSince) + library)
        hub.confirmMerge(picked.first { it.key == "DCIM/Camera/" }, picked.first { it.key == "Pictures/Trips/" }, now)
        await("the move") { said() != null }
        assertEquals(listOf(Triple(listOf(7L, 1L, 2L), "Pictures/Trips/", true)), moves)
        assertEquals("Moved 3 items to Trips", said())
    }

    @Test
    fun aFolderMergeIntoAFolderThatLeftMovesNothingAndNamesIt() {
        val hub = hub()
        val picked = Albums.from(library)
        hub.confirmMerge(picked.first { it.key == "DCIM/Camera/" }, picked.first { it.key == "Pictures/Trips/" }, Albums.from(camera))
        assertEquals("Trips is no longer here. Nothing changed.", said())
        assertTrue(moves.isEmpty())
    }

    @Test
    fun aFolderMergeWaitsForARunningBackup() {
        busy = true
        val hub = hub()
        val folders = Albums.from(library)
        hub.confirmMerge(folders.first { it.key == "DCIM/Camera/" }, folders.first { it.key == "Pictures/Trips/" }, folders)
        await("the refusal") { said() != null }
        assertEquals("A backup is running. Try again when it has finished.", said())
        assertTrue(moves.isEmpty())
    }

    @Test
    fun aDeclinedSystemDialogAfterTheMergeConfirmSaysNothingMoved() {
        outcome = { FolderOutcome(emptyList(), it.size, declined = it.size) }
        val hub = hub()
        val folders = Albums.from(library)
        hub.confirmMerge(folders.first { it.key == "DCIM/Camera/" }, folders.first { it.key == "Pictures/Trips/" }, folders)
        await("the words") { said() != null }
        assertEquals("Nothing moved", said())
    }
}
