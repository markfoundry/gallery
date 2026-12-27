package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.SourceScan
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules of design 6.1 that no type can hold, read from the sources of `freeup/` and `ui/freeup/` (comments left out, strings
 * kept): logs name no file, photo or drive; nothing about people; deleting only through the Trash request of the gate; the engine
 * pure where it claims to be; and the Android side reading only originals.
 */
class FreeUpGuardsTest {
    private val roots = listOf("freeup/", "ui/freeup/")

    /** The screens' pass-through of the shell's requests (its shape is pinned by FreeUpUiGuardTest): it asks for nothing itself. */
    private val FORWARDER = "ui/freeup/ForwardingRequests.kt"

    private fun sources(): List<Pair<String, String>> = SourceScan.files().filter { (rel, _) -> roots.any { rel.startsWith(it) } }.map { (rel, f) -> rel to SourceScan.code(f) }

    private fun source(rel: String): String = SourceScan.code(File(SourceScan.main, rel))

    /** The files of the engine that must run without Android (JVM tests prove them): no `android.` or `androidx.` import. */
    private val pure = listOf(
        "FreeUpRecord.kt", "LocalPort.kt", "CopyReader.kt", "FreeUpEngine.kt", "FreeUpRules.kt", "FreeUpStore.kt", "BracketedRead.kt",
        "FreeUpRecovery.kt", "FreeUpChecker.kt", "DriveCopyReader.kt", "FreeUpMover.kt", "FreeUpCounts.kt", "BackUpAgain.kt", "FreeUpNotices.kt",
    )

    @Test
    fun theScanSeesTheEngine() {
        val rels = sources().map { it.first }
        assertTrue(rels.containsAll(pure.map { "freeup/$it" }))
        assertTrue(rels.size >= pure.size + 5)
    }

    @Test
    fun theEngineImportsNothingOfAndroid() {
        val bad = pure.filter { Regex("""^import\s+androidx?\.""", RegexOption.MULTILINE).containsMatchIn(source("freeup/$it")) }
        assertEquals("these engine files must stay plain Kotlin (their tests run on the JVM):", emptyList<String>(), bad)
    }

    /** Fields whose value names a photo, a folder, a copy or the drive. */
    private val naming = Regex("""\$\{?[\w.()]*?\b(name|relativePath|folder|path|destPath|sha256|sha|id|mediaId|key|storeKey|hex|uri|treeUri|tree|target|stamp|volume|volumeId|ref)\b""")
    private val withThrowable = Regex("""Log\.[a-z]\((?:[^()]|\([^()]*\))*,\s*(e|t|ex|error|throwable)\s*\)""")

    @Test
    fun logsCarryCountsAndClassNamesOnly() {
        val bad = sources().flatMap { (rel, text) ->
            text.lines().withIndex().filter { "Log." in it.value }.flatMap { (i, line) ->
                listOfNotNull(
                    naming.find(line.substringAfter("Log."))?.let { "$rel:${i + 1}: names ${it.groupValues[1]}" },
                    if (withThrowable.containsMatchIn(line)) "$rel:${i + 1}: passes the exception (its message can carry a path)" else null,
                )
            }
        }
        assertEquals("log the count or the class name instead:", emptyList<String>(), bad)
    }

    @Test
    fun theLogScannerSeesWhatItShould() {
        assertTrue(naming.containsMatchIn("""Log.w(TAG, "x ${'$'}{r.name}")"""))
        assertTrue(naming.containsMatchIn("""Log.i(TAG, "id ${'$'}id")"""))
        assertTrue(withThrowable.containsMatchIn("""Log.w(TAG, "could not", e)"""))
        assertTrue(!naming.containsMatchIn("""Log.i(TAG, "moved ${'$'}{it.moved}, ${'$'}{e.javaClass.simpleName}")"""))
    }

    @Test
    fun nothingAboutPeople() {
        val imports = sources().filter { (_, text) -> Regex("""^import\s+com\.markfoundry\.gallery\.(ml|ui\.people)\.""", RegexOption.MULTILINE).containsMatchIn(text) }.map { it.first }
        assertEquals("Free up space reads no face data:", emptyList<String>(), imports)
        val words = Regex("""\b(face|faces|person|people|recogn\w*)\b""", RegexOption.IGNORE_CASE)
        val said = sources().flatMap { (rel, text) -> Regex(""""([^"\\]|\\.)*"""").findAll(text).filter { words.containsMatchIn(it.value) }.map { "$rel: ${it.value}" }.toList() }
        assertEquals("no text about recognising anyone:", emptyList<String>(), said)
    }

    @Test
    fun itNeverDeletesOrWritesMediaStoreOrTheDrive() {
        val forbidden = listOf(
            "ContentValues", "deletePermanently", "createDeleteRequest", "createTrashRequest", "createWriteRequest", "resolver.delete",
            "resolver.update", "contentResolver.delete", "contentResolver.update", "deleteDocument", "renameDocument", "startFile(",
            "openOutputStream", "\"w\"", "\"rw\"", "\"wt\"",
        )
        val bad = sources().flatMap { (rel, text) -> forbidden.filter { it in text }.map { "$rel: $it" } }
        assertEquals("Free up space moves to Trash through MediaActions only, and only reads the drive:", emptyList<String>(), bad)
        // The only files it removes are its own journal and snapshot temp.
        val deletes = sources().flatMap { (rel, text) -> Regex("""\b(\w+)\.delete\(""").findAll(text).map { "$rel: ${it.groupValues[1]}" }.toList() }
        assertEquals(listOf("freeup/FreeUpStore.kt: journal"), deletes)
    }

    @Test
    fun theOnlyTrashRequestIsTheGatesAndItIsTheOnlyWayToMoving() {
        val mover = source("freeup/FreeUpMover.kt")
        val trashCalls = Regex("""\brequests\.trash\(""").findAll(mover).toList()
        assertEquals(1, trashCalls.size)
        val gate = mover.indexOf("FreeUpGate.release(")
        assertTrue("the gate is called", gate > 0)
        val end = SourceScan.close(mover, mover.indexOf('{', gate))
        assertTrue("the Trash request is inside the gate's block", trashCalls.single().range.first in gate..end)
        val moving = Regex("""state = FreeUpState\.MOVING""").findAll(mover).toList()
        assertEquals(1, moving.size)
        assertTrue("MOVING is written inside the gate, before the request", moving.single().range.first in gate..trashCalls.single().range.first)
        // The gate takes the locks without waiting for them.
        val gateBody = mover.substring(mover.indexOf("internal object FreeUpGate"))
        assertTrue(gateBody.contains("PhotoWriteLocks.tryWithLocks("))
        assertTrue(!gateBody.contains("PhotoWriteLocks.withLock("))
        // Nothing else in Free up space asks for a Trash request.
        val others = sources().filter { (rel, text) -> rel != "freeup/FreeUpMover.kt" && Regex("""\.trash\(""").containsMatchIn(text) && rel != "freeup/FreeUp.kt" && rel != FORWARDER }.map { it.first }
        assertEquals(emptyList<String>(), others)
    }

    @Test
    fun theWorkerIsADataSyncForegroundWithCountsAndStop() {
        val worker = source("freeup/FreeUpWorker.kt")
        val infos = Regex("""(?<![\w.])ForegroundInfo\(""").findAll(worker).map { SourceScan.args(worker, it.range.last) }.toList()
        assertEquals(1, infos.size)
        assertEquals(listOf("FreeUpNotices.NOTIFICATION_ID", "notification", "ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC"), infos.single())
        assertTrue(worker.contains(".addAction(0, FreeUpNotices.STOP, stop)"))
        // The texts shown are the counts-only notice's, never a record's fields.
        val shown = SourceScan.calls(worker, ".setContentText").map { it.second.single() }
        assertEquals(listOf("n.text", "n.text"), shown)
    }

    @Test
    fun theNoticesAreCountsOnly() {
        val texts = listOf(
            FreeUpNotices.progress(null),
            FreeUpNotices.progress(CheckProgress(1204, 9812, 6_100_000_000L, 41_200_000_000L), Locale.UK),
            FreeUpNotices.done(41_000_000_000L, Locale.UK),
        ).flatMap { listOf(it.title, it.text) }
        assertEquals("1,204 of 9,812, 6.1 GB of 41.2 GB", texts[3])
        for (t in texts) assertTrue(t, Regex("""^[A-Za-z0-9 ,.:]+$""").matches(t.replace(com.markfoundry.gallery.AppInfo.NAME, "App")))
        assertTrue(texts.none { "IMG" in it || "/" in it })
    }

    @Test
    fun theOriginalsAreTheOnlyBytesTheLocalSideReads() {
        val local = source("freeup/LocalOriginals.kt")
        assertEquals(1, Regex("""openInputStream\(""").findAll(local).count())
        assertTrue(Regex("""val uri = MediaStore\.setRequireOriginal\(uriOf\(ref\)\)\s*return try \{\s*resolver\.openInputStream\(uri\)""").containsMatchIn(local))
        val open = local.substring(local.indexOf("override fun openOriginal"))
        assertTrue("the permission is asked before every open", open.trimStart().lines()[1].trim() == "if (!canReadOriginals) throw LocationAccessLost()")
        assertTrue(!local.contains("openFileDescriptor"))
        // The service will not start without location access, and takes its destination from the rules (never one on this phone).
        val service = source("freeup/FreeUp.kt")
        assertTrue(service.contains("if (!local.canReadOriginals) return FreeUpRefusal.LOCATION_ACCESS_OFF"))
        assertTrue(service.contains("FreeUpRules.destinationOf(BackupStores.config(app).flow.value)"))
        // Every check and move asks Android which volumes are mounted: only a mounted volume that is not the phone's own lets it go on.
        val refusal = service.substring(service.indexOf("fun refusalNow"))
        assertTrue(refusal.contains("val volume = FreeUpRules.volumeRefusal(dest, volumes())"))
        assertTrue(refusal.contains("if (volume != null) return volume"))
    }

    @Test
    fun theJournalsItLooksIntoAreTheOnesTheirOwnersWrite() {
        val single = source("convert/SingleEngine.kt")
        assertTrue(single.contains("""private const val JOURNAL = "${FreeUpFactsReader.SINGLE_JOURNAL}""""))
        assertTrue(single.contains("ConvertJournal(File(File(app.noBackupFilesDir, ConvertFiles.DIR), JOURNAL))"))
        assertTrue(source("actions/MediaActions.kt").contains("""RotateJournal(File(app.noBackupFilesDir, "${FreeUpFactsReader.ROTATE_DIR}"))"""))
    }

    @Test
    fun theShellTakesOutOfTrashAtStartWhatChangedWhileMovedOnceAProcess() {
        val actions = source("actions/MediaActions.kt")
        assertTrue(actions.contains("LaunchedEffect(actions) { FreeUp.service(context).recoverAtStart(actions.freeUpRequests()) }"))
        val service = source("freeup/FreeUp.kt")
        assertTrue(service.contains("recover(requests.takeIf { !FreeUpRunning.global.busy && restoredAtStart.compareAndSet(false, true) })"))
        // Taking out of Trash needs no drive: with the destination forgotten it still works.
        val recover = service.substring(service.indexOf("override suspend fun recover("))
        assertTrue(recover.substring(0, recover.indexOf("\n    }")).contains("if (requests != null) restorer().putBackChanged(requests)"))
        val putBack = service.substring(service.indexOf("override suspend fun putBack("))
        assertTrue(putBack.substring(0, putBack.indexOf("\n    }")).contains("restorer().putBack(requests, batch)"))
        assertTrue(service.contains("destination().first?.let { mover(it) } ?: FreeUpMover("))
    }

    @Test
    fun theAnswersAWaitSeesAreTheWholeProcesss() {
        val actions = source("actions/MediaActions.kt")
        assertTrue(Regex("""answered\+\+\s*ProcessDialogs\.ANSWERED\.incrementAndGet\(\)""").containsMatchIn(actions))
        assertTrue(Regex("""unasked\+\+\s*ProcessDialogs\.UNASKED\.incrementAndGet\(\)""").containsMatchIn(actions))
        val service = source("freeup/FreeUp.kt")
        assertTrue(service.contains("override val answered: Int get() = ProcessDialogs.ANSWERED.get()"))
        assertTrue(service.contains("override val unasked: Int get() = ProcessDialogs.UNASKED.get()"))
    }

    @Test
    fun theDoneLineIsLeftOnlyWhenNoScreenOfTheAppShows() {
        assertTrue(!FreeUpNotices.doneWanted(0, appVisible = false))
        assertTrue(FreeUpNotices.doneWanted(3, appVisible = false))
        assertTrue(!FreeUpNotices.doneWanted(3, appVisible = true))
        val worker = source("freeup/FreeUpWorker.kt")
        assertEquals(1, Regex("""notifier\.done\(""").findAll(worker).count())
        assertTrue(worker.contains("if (FreeUpNotices.doneWanted(summary.verified, Perf.appVisible)) notifier.done("))
    }

    @Test
    fun everyPermanentDeleteOfAnItemItMovedAsksWithWhenItsCopyWasChecked() {
        val viewer = source("ui/viewer/ViewerScreen.kt")
        val tap = viewer.substring(viewer.indexOf("ToolbarAction(\"Delete permanently\""))
        assertTrue(Regex("""val note = freeUp\.trashNote\(listOf\(item\.id\)\)\s*if \(note != null \|\| settings\.confirmPermanentDelete\)""").containsMatchIn(tap))
        assertTrue(viewer.contains("freedUp = confirmNote?.let { FreeUpTrashText.confirmLine(it) }"))
        val trash = source("ui/albums/TrashScreen.kt")
        assertTrue(Regex("""val note = freeUp\.trashNote\(items\.map \{ it\.id \}\)\s*if \(note != null \|\|""").containsMatchIn(trash))
        // The drive is looked at only when it is mounted now.
        val service = source("freeup/FreeUp.kt")
        val note = service.substring(service.indexOf("override suspend fun trashNote("))
        assertTrue(note.contains("current().first?.let { dest -> FreeUpCounts.trashCopies(records, ids, dest)"))
    }

    @Test
    fun aRowWithoutASizeIsLeftOutAndTheOthersAreAnswered() {
        val local = source("freeup/LocalOriginals.kt")
        val rows = local.substring(local.indexOf("override fun rows("), local.indexOf("override fun absenceIsGone("))
        assertTrue(Regex("""try \{\s*out\[id\] = rowAt\(c, id, 1\)\s*\} catch \(e: IOException\) \{\s*unreadable \+= id""").containsMatchIn(rows))
        assertTrue(rows.contains("for (id in chunk) if (id !in out && id !in unreadable) out[id] = null"))
        // Gone only with full access and the item's volume mounted.
        val gone = local.substring(local.indexOf("override fun absenceIsGone("))
        assertTrue(gone.contains("if (volume.isBlank() || MediaAccess.current(app) != Access.FULL) return false"))
        assertTrue(gone.contains("MediaStore.getExternalVolumeNames(app)"))
    }

    @Test
    fun theStoresItTakesAsUnknownAreTheFilesTheirOwnersWrite() {
        assertTrue(source("data/OrganizeStores.kt").contains("""File(context.applicationContext.filesDir, "${FreeUpFactsReader.VIRTUAL_ALBUMS}")"""))
        assertTrue(source("ui/memories/MemoriesHub.kt").contains("""File(context.applicationContext.filesDir, "${FreeUpFactsReader.MEMORIES}")"""))
        val reader = source("freeup/FreeUpFactsReader.kt")
        assertTrue(reader.contains("known(dates.healthy, DateOverrideStore.FILE_NAME)"))
        assertTrue(reader.contains("known(albums.healthy, VIRTUAL_ALBUMS)"))
        assertTrue(reader.contains("known(memories.healthy, MEMORIES)"))
        assertTrue(reader.contains("privateUnknown = !readWhole(folders.healthy, File(app.filesDir, PrivateFoldersStore.FILE_NAME))"))
    }

    @Test
    fun theMoveRunsTheRulesAgainWithTheChoicesOfTheCheck() {
        val service = source("freeup/FreeUp.kt")
        val move = service.substring(service.indexOf("override suspend fun move("), service.indexOf("private fun endOf("))
        assertTrue(Regex("""val options = store\.options\(\) \?: run \{\s*Log\.w\([^)]*\)\s*return@withContext MoveResult\(MoveEnd\.NOTHING_TO_MOVE\)""").containsMatchIn(move))
        assertTrue(move.contains("val choice = choice(options) ?: run {"))
        assertTrue(move.contains("mover(dest, choice.candidates.associate { it.item.id to it.groupSize }).move(requests, stop, progress)"))
        assertTrue(service.substring(service.indexOf("override fun startCheck(")).let { it.substring(0, it.indexOf("\n    }")) }.contains("if (!store.saveOptions(options)) Log.w("))
        // A store that holds less than its file did names nothing for sure: every photo stays.
        val reader = source("freeup/FreeUpFactsReader.kt")
        assertTrue(reader.contains("if (!readWhole(healthy, File(app.filesDir, name))) idUnknown = true"))
    }
}
