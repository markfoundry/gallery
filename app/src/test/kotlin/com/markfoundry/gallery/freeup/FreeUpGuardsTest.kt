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
        // The only files it removes are its own: the journal, the marker of a save of the choices once the save is done, and the kept
        // time of the app's other Trash requests when a write of it failed (so no older time is read after it).
        val deletes = sources().flatMap { (rel, text) -> Regex("""\b(\w+)\.delete\(""").findAll(text).map { "$rel: ${it.groupValues[1]}" }.toList() }
        assertEquals(listOf("freeup/FreeUpStore.kt: journal", "freeup/FreeUpStore.kt: saving", "freeup/InAppTrash.kt: file"), deletes)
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
        assertEquals(listOf("FreeUpNotices.NOTIFICATION_ID", "notification", "ForegroundTypes.TRANSFER"), infos.single())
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
        assertTrue(service.contains("return FreeUpRules.destinationOf(config, bucket = if (config.isCloud) BucketCopies.place(app) else null)"))
        // The refusal is the rules' (FreeUpRulesTest holds its order), fed with what the phone says now.
        val refusal = service.substring(service.indexOf("fun refusalNow"), service.indexOf("private fun volumeNow"))
        for (fact in listOf("volume = ::volumeNow", "locationAccess = { local.canReadOriginals }", "photoAccess = { MediaAccess.current(app) != Access.NONE }", "grant = { SafGrants.canWrite(app, it.treeUri) }", "backupRunning = ::backupRunning")) {
            assertTrue(fact, refusal.contains(fact))
        }
        // A bucket's refusal is the rules' too, with the same facts and the bucket's own (an unmetered network, the bucket's answer).
        val bucket = service.substring(service.indexOf("private fun bucketRefusalNow"), service.indexOf("private fun volumeNow"))
        for (fact in listOf("FreeUpRules.bucketRefusalOf(", "locationAccess = { local.canReadOriginals }", "photoAccess = { MediaAccess.current(app) != Access.NONE }", "busy = { backupRunning() || BucketCopies.restoreRunning(app) }", "unmetered = { BucketCopies.unmetered(app) }", "probe = if (askBucket) ({ BucketCopies.probe(app) }) else null")) {
            assertTrue(fact, bucket.contains(fact))
        }
        val volume = service.substring(service.indexOf("private fun volumeNow"))
        assertTrue(volume.contains("val refusal = FreeUpRules.volumeRefusal(dest, volumes)"))
        assertTrue(volume.contains("if (FreeUpRules.unplugSeen(volumes, refusal)) noteAway(dest)"))
    }

    @Test
    fun theServiceGivesTheBackupsBucketThatCannotBeUsedNowToEveryOneThatSpeaksOfIt() {
        val service = source("freeup/FreeUp.kt")
        // One read of the choices gives the destination and the bucket that cannot be used now alike.
        assertTrue(service.contains("return place.first to FreeUpRules.refusedOf(config, place)"))
        // Look again, the summary (the card, the pages, Freed up) and the Trash confirm each take both, and pass the bucket on.
        for ((fn, call) in listOf(
            "override suspend fun lookAfterMoves()" to "AfterMoveLook.again(store, where, refused)",
            "override suspend fun summary()" to "FreeUpCounts.summaryOf(store, dest, now, refused, leaving = if (dest == null) emptySet() else BucketCopies.leaving(app, dest))",
            "private fun note(" to "FreeUpCounts.trashNote(records, ids, named, looks, rows, refused)",
        )) {
            val at = service.indexOf(fn)
            assertTrue(fn, at >= 0)
            val open = service.indexOf('{', at)
            val body = service.substring(open, SourceScan.close(service, open) + 1)
            assertTrue(fn, body.contains("= placeNow()"))
            assertTrue(fn, body.contains(call))
        }
    }

    @Test
    fun theWorkerKeepsTheFullReadBackOnceTheQuickCheckStopsAndGoesOnUnderIt() {
        // The worker needs Android, so its wiring is held as text; the rules it calls are behaviour (QuickChoicesTest, QuickCheckTest).
        val worker = source("freeup/FreeUpWorker.kt")
        assertTrue(worker.contains("val stopped = service.store.quickStopped()"))
        assertTrue(worker.contains("val options = FreeUpRules.checkOptions(kept, asked, stopped)"))
        assertTrue(worker.contains("var quickDropped = FreeUpRules.dropped(kept, asked, stopped)"))
        // The stop: the flag first, then the kept choices back to Full (FreeUpRules.keepFull, behaviour in QuickChoicesTest).
        assertTrue(Regex("""QuickCheck\(copies, dropped = \{ refused ->\s*quickDropped = true\s*if \(!FreeUpRules\.keepFull\(service\.store, refused\)\) Log\.w\(""").containsMatchIn(worker))
        assertTrue(source("freeup/FreeUp.kt").contains("override suspend fun quickStopped(): Boolean = withContext(Dispatchers.IO) { store.quickStopped() }"))
        assertTrue(worker.contains("quick = options.method == CheckMethod.QUICK && !quickDropped,"))
        assertTrue(worker.contains("KEY_QUICK_DROPPED to quickDropped"))
        // The offer counts as Quick only what the check will Quick-check: an upload record, and not an item Check videos in full wants whole.
        assertTrue(source("freeup/FreeUp.kt").contains("unchecked.filter { FreeUpRules.uploadProof(it.record) != null && FreeUpRules.quickTakes(it.item.sizeBytes, options.checkVideosInFull) }"))
        // The store's summary and the move take the method from the kept choices only.
        assertTrue(source("freeup/FreeUpCounts.kt").contains("quick = o?.method == CheckMethod.QUICK"))
        assertTrue(source("freeup/FreeUpRules.kt").contains("if (options.method != CheckMethod.QUICK) null else"))
    }

    @Test
    fun theChecksSessionReadsEveryCopyBackAsTheChoicesSay() {
        // The worker opens the check's session with the switch, and the session gives it to the package's read-back.
        assertTrue(source("freeup/FreeUpWorker.kt").contains("BucketCopies.open(app, dest, (choice.candidates.map { it.record.destPath } + inTrash).toSet(), inFull = options.checkVideosInFull)"))
        val copies = source("freeup/BucketCopies.kt")
        assertTrue(copies.contains("CopyCheck.of(repo, CoroutineScope(job + Dispatchers.IO), link, wanted, AppLog, CopyReadBack(wholeUpTo, inFull))"))
        // How far each copy was read is the session's to say, and the checker, the offer, the summary and the move ask it with the switch.
        assertTrue(copies.contains("seen.whole -> ReadLevel.WHOLE"))
        // The Quick check is given to the checker only from the kept choices, over the same session (docs/FREE_UP_SPACE.md section 16).
        assertTrue(source("freeup/FreeUpWorker.kt").contains("FreeUpChecker(service.store, service.local, copies, FreeUpRunning.global, inFull = options.checkVideosInFull, longOver = longOver, quick = quick)"))
        assertTrue(source("freeup/FreeUpWorker.kt").contains("val quick = if (options.method == CheckMethod.QUICK && copies is HashedLook) {"))
        assertTrue(copies.contains("open(repository(app), link(app), dest, wanted, inFull)"))
        // The offer says what that downloads, by the same rule.
        val service = source("freeup/FreeUp.kt")
        assertTrue(service.contains("val back = BucketCopies.readBack(options.checkVideosInFull)"))
        assertTrue(service.contains("FreeUpRules.isValid(it, dest, t, options.checkVideosInFull, quick = options.method == CheckMethod.QUICK)"))
        // Plus what the Quick check reads back of the copies it takes on the cloud's word (none under the full read-back).
        assertTrue(service.contains("readBackBytes = toRead.sumOf(back::bytesFor) + sampled,"))
        assertTrue(service.contains("spotChecked = toRead.count(back::spotChecks),"))
    }

    @Test
    fun theJournalsItLooksIntoAreTheOnesTheirOwnersWrite() {
        val single = source("convert/SingleEngine.kt")
        assertTrue(single.contains("""private const val JOURNAL = "${FreeUpFactsReader.SINGLE_JOURNAL}""""))
        assertTrue(single.contains("ConvertJournal(File(File(app.noBackupFilesDir, ConvertFiles.DIR), JOURNAL))"))
        assertTrue(source("actions/MediaActions.kt").contains("""RotateJournal(File(app.noBackupFilesDir, "${FreeUpFactsReader.ROTATE_DIR}"))"""))
    }

    @Test
    fun theShellPutsBackAtStartWhatChangedWhileMovedAfterSayingWhyOnceAProcess() {
        val actions = source("actions/MediaActions.kt")
        assertTrue(actions.contains("val offered = freeUp.recoverAtStart(filed = { n, ends -> changedThenTrashed = n; endsSec = ends }) { n ->"))
        // A shell that is gone (Back, a recreated screen) shows no line and launches nothing: the next shell offers again.
        assertTrue(Regex("""if \(!startScope\.isActive\) return@recoverAtStart false\s*status\.message\(FreeUpTrashText\.atStart\(n, changedThenTrashed, endsSec, System\.currentTimeMillis\(\)\)\)\s*(//[^\n]*\s*)?freeUp\.putBackAtStart\(startScope, actions\.freeUpRequests\(\)\)\s*true""").containsMatchIn(actions))
        // Photos filed as maybe moved after they changed are said in that line, or alone when there is nothing to put back; never put back.
        assertTrue(Regex("""if \(offered == 0 && changedThenTrashed > 0 && startScope\.isActive\) \{\s*ActionStatus\.shared\?\.message\(FreeUpTrashText\.atStart\(0, changedThenTrashed, endsSec, System\.currentTimeMillis\(\)\)\)""").containsMatchIn(actions))
        // The delay, the start that always runs and the "did it run" rule are StartUp's and the mover's (FreeUpRecoveryTest,
        // FreeUpMoverTest); the service joins them.
        val wired = source("freeup/FreeUp.kt")
        assertTrue(wired.contains("startUp.launchPutBack(scope, FreeUpLimits.START_LINE_MS, startPutBack(requests))"))
        assertTrue(Regex("""startPutBack\(requests: TrashRequests\): suspend \(\(\) -> Unit\) -> Boolean = \{ sent ->\s*withContext\(Dispatchers\.IO\) \{ restorer\(\)\.putBackChangedAtStart\(requests, sent\)""").containsMatchIn(wired))
        val service = source("freeup/FreeUp.kt")
        assertTrue(service.contains("startUp.run(filed, offer)"))
        assertTrue(service.contains("StartUp(settle = { settle(destination().first) }, changedInTrash = { restorer().changedInTrash().size })"))
        // Taking out of Trash needs no drive: with the destination forgotten it still works.
        val recover = service.substring(service.indexOf("override suspend fun recover("))
        assertTrue(recover.substring(0, recover.indexOf("\n    }")).contains("if (requests != null) restorer().putBackChanged(requests)"))
        val putBack = service.substring(service.indexOf("override suspend fun putBack("))
        assertTrue(putBack.substring(0, putBack.indexOf("\n    }")).contains("restorer().putBack(requests, batch)"))
        // Settled first: what a full disk or a kill left MOVING is under its record in Trash when Put them back looks.
        assertTrue(Regex("""override suspend fun putBack\([^)]*\): PutBackResult = withContext\(Dispatchers\.IO\) \{\s*(//[^\n]*\s*)?settle\(destination\(\)\.first\)\s*restorer\(\)\.putBack\(requests, batch\)""").containsMatchIn(service))
        assertTrue(service.contains("destination().first?.let { mover(it, inFull = false) } ?: FreeUpMover("))
    }

    @Test
    fun theAnswersAWaitSeesAreTheWholeProcesss() {
        val actions = source("actions/MediaActions.kt")
        // The process's count, and only for a Trash, Restore, Favorites or Delete dialog: a write answered during a turn must not end it (OtherAnswersTest).
        assertTrue(actions.contains("private val others = OtherAnswers()"))
        assertTrue(actions.contains("internal class OtherAnswers(private val process: AtomicInteger = ProcessDialogs.ANSWERED)"))
        assertTrue(Regex("""if \(kind != DialogAnswer\.Kind\.OTHER\) return false\s*own\.incrementAndGet\(\)\s*process\.incrementAndGet\(\)""").containsMatchIn(actions))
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
        // The decision is DeleteNote's (FreeUpCountsTest); both screens ask it, show the confirm first and fill the look in later.
        val viewer = source("ui/viewer/ViewerScreen.kt")
        val tap = viewer.substring(viewer.indexOf("ToolbarAction(\"Delete permanently\""))
        assertTrue(Regex("""DeleteNote\.of\(freeUp, listOf\(item\.id\)\)[\s\S]{0,400}if \(DeleteNote\.ask\(note, settings\.confirmPermanentDelete\)\)""").containsMatchIn(tap))
        assertTrue(tap.contains("val looked = DeleteNote.of(freeUp, listOf(item.id), look = true)"))
        assertTrue(viewer.contains("freedUp = confirmNote?.line(ofOne = true)"))
        val trash = source("ui/albums/TrashScreen.kt")
        assertTrue(trash.contains("if (!always && !DeleteNote.ask(note, settings.confirmPermanentDelete && canManage)) {"))
        assertTrue(trash.contains("val looked = DeleteNote.of(freeUp, ids, look = true)"))
        assertTrue(trash.contains("fun askToDelete(items: List<MediaItem>) = confirmDelete(items, always = true)"))
        assertTrue(trash.contains("fun deleteSelection(items: List<MediaItem>) = confirmDelete(items, always = false)"))
        for (screen in listOf(viewer, trash)) {
            assertTrue(!screen.contains("freeUp.trashNote(") && !screen.contains("freeUp.trashLook("))
            assertTrue(screen.contains("confirmNote = note.copy(looking = looks)"))
            assertTrue(screen.contains("confirmNote = DeleteNote.after(note, looked)"))
        }
        // The drive is looked at only for the look, and only when it is mounted now.
        val service = source("freeup/FreeUp.kt")
        val note = service.substring(service.indexOf("private fun note("))
        // A bucket's copies are not looked at for the note: only a check of its whole list says anything of them.
        assertTrue(note.contains("val looks = if (!look) null else current().first?.takeIf { !it.isBucket }?.let { dest ->"))
        // Rows that cannot be read make the note unknown, never a count of the records as they are (FreeUpCountsTest does the rest).
        assertTrue(Regex("""\} catch \(e: IOException\) \{\s*return FreeUpTrashNote\(0, "", unknown = true\)""").containsMatchIn(note))
        // The same records FreeUpCounts.trashNote takes (FreeUpCountsTest tests that filter): MOVING too, so the note is unknown for it.
        assertTrue(note.contains("val asked = FreeUpCounts.atDelete(all, ids)"))
    }

    @Test
    fun aRowWithoutASizeIsLeftOutAndTheOthersAreAnswered() {
        val local = source("freeup/LocalOriginals.kt")
        val rows = local.substring(local.indexOf("override fun rows("), local.indexOf("override fun absenceIsGone("))
        assertTrue(Regex("""try \{\s*out\[id\] = rowAt\(c, id, 1\)\s*\} catch \(e: IOException\) \{\s*unreadable \+= id""").containsMatchIn(rows))
        assertTrue(rows.contains("for (id in chunk) if (id !in out && id !in unreadable) out[id] = null"))
        // Gone only with full access and the item's volume mounted.
        val gone = local.substring(local.indexOf("override fun absenceIsGone("))
        assertTrue(gone.contains("val full = MediaAccess.current(app) == Access.FULL"))
        assertTrue(gone.contains("MediaStore.getExternalVolumeNames(app)"))
        assertTrue(gone.contains("return Absence.isGone(volume, full, mounted)"))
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
    fun everyTrashOfTheAppButFreeUpSpacesOwnKeepsItsTime() {
        // Text only (the requests need Android): the Vault, JPG to HEIC and the library's Move to Trash go through MediaActions.trash,
        // which keeps the time (a permanent delete is no Trash request and keeps none); Free up space's own requests do not, or its
        // late Allow could never be its own.
        val actions = source("actions/MediaActions.kt")
        assertTrue(actions.contains("fun trash(items: List<MediaItem>): Job? = engine.run(BulkKind.TRASH, items, marking = { InAppTrash.sent(app) })"))
        assertTrue(actions.contains("internal fun trashForFreeUp(items: List<MediaItem>): Job? = engine.run(BulkKind.TRASH, items)\n"))
        assertTrue(source("freeup/FreeUp.kt").contains("override fun trash(items: List<MediaItem>) = actions.trashForFreeUp(items)"))
        assertTrue(source("actions/OriginalWrites.kt").contains("if (copies.isNotEmpty()) InAppTrash.sent(app)"))
        // No other way into Trash: the engine's runs and the one direct write of the app's own copies.
        val all = SourceScan.files().map { (rel, f) -> rel to SourceScan.code(f) }
        assertEquals(listOf("actions/MediaActions.kt"), all.filter { (_, t) -> t.contains("BulkKind.TRASH, items") }.map { it.first })
        // The unmarked request is Free up space's alone, in the app and its debug build: the Vault's import or JPG to HEIC switched to it
        // would trash with no time kept, and a Deny then that trash would be taken as Free up space's Allow.
        val debugRoot = File("src/debug/kotlin")
        check(debugRoot.isDirectory) { "run from the app module: ${debugRoot.absolutePath}" }
        val debug = debugRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.map { it.relativeTo(debugRoot).invariantSeparatorsPath to SourceScan.code(it) }.toList()
        val unmarked = Regex("""\btrashForFreeUp\b""")
        assertEquals(
            listOf("actions/MediaActions.kt" to 1, "freeup/FreeUp.kt" to 1),
            (all + debug).map { (rel, t) -> rel to unmarked.findAll(t).count() }.filter { it.second > 0 },
        )
        // Nor through Free up space's requests: the Vault and the converters never take them.
        assertEquals(emptyList<String>(), all.filter { (rel, t) -> (rel.startsWith("vault/") || rel.startsWith("convert/")) && t.contains("freeUpRequests") }.map { it.first })
        assertEquals(setOf("actions/MediaActions.kt", "actions/OriginalWrites.kt"), all.filter { (_, t) -> t.contains("IS_TRASHED, 1") || t.contains("createTrashRequest(") || t.contains("IS_TRASHED, if") || t.contains("MediaColumns.IS_TRASHED, trashed") }.map { it.first }.toSet())
    }

    @Test
    fun theMoveRunsTheRulesAgainWithTheChoicesOfTheCheck() {
        val service = source("freeup/FreeUp.kt")
        val move = service.substring(service.indexOf("override suspend fun move("), service.indexOf("private fun endOf("))
        assertTrue(Regex("""val options = store\.options\(\) \?: run \{\s*Log\.w\([^)]*\)\s*return@withContext MoveResult\(MoveEnd\.NOTHING_TO_MOVE\)""").containsMatchIn(move))
        assertTrue(move.contains("val choice = choice(options) ?: run {"))
        // What the plan and the summary take from the choices is behaviour (FreeUpRulesTest, FreeUpCountsTest); only the wiring is text.
        assertTrue(move.contains("val plan = FreeUpRules.movePlan(options, choice.candidates)"))
        assertTrue(move.contains("BucketCopies.open(app, dest, store.of(dest.target).map { it.destPath }.toSet(), plan.inFull)"))
        // With the plan's upload records: a Quick-checked record moves only against them (none unless the kept choices ask for the Quick check).
        assertTrue(move.contains("mover(dest, plan.offered, counted, bucket ?: readerOf(dest), plan.inFull, plan.proofs).move(requests, stop, progress)"))
        assertTrue(service.contains("FreeUpCounts.summaryOf(store, dest, now, refused, leaving = if (dest == null) emptySet() else BucketCopies.leaving(app, dest))"))
        assertTrue(service.substring(service.indexOf("override fun startCheck(")).let { it.substring(0, it.indexOf("\n    }")) }.contains("if (!store.saveOptions(options)) Log.w("))
        // A store that holds less than its file did names nothing for sure: every photo stays.
        val reader = source("freeup/FreeUpFactsReader.kt")
        assertTrue(reader.contains("if (!readWhole(healthy, File(app.filesDir, name))) idUnknown = true"))
    }

    @Test
    fun everyReaderOfTheCloudAndEveryCountAsksWhatIsBeingDeletedFromIt() {
        // What a waiting delete does to a read, a look, the offer and the counts is behaviour (BucketCopyReaderTest, BucketMoverTest, QuickCheckTest,
        // FreeUpRulesTest, FreeUpCountsTest); the service and the worker need Android, so that they ask is held as text.
        val service = source("freeup/FreeUp.kt")
        val worker = source("freeup/FreeUpWorker.kt")
        val asks = "BucketCopyReader(dest, opened.session) { BucketCopies.leaving(app, dest) }"
        assertTrue("the move's last look", service.contains(asks))
        assertTrue("the check and the Quick check", worker.contains(asks))
        assertTrue("the look after a move", service.contains("FreeUpRunning.global, { BucketCopies.leaving(app, dest) })"))
        assertTrue(source("freeup/AfterMoveLook.kt").contains("BucketCopyReader(dest, opened.session, leaving)"))
        assertTrue("the offer", service.contains("FreeUpRules.stillBackedUp(ledger, BucketCopies.leaving(app, dest))"))
        assertTrue("the check's own count", worker.contains("leaving = BucketCopies.leaving(app, dest),"))
        // No reader of a cloud is made anywhere else, and none without the question.
        val made = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> Regex("""(?<!class )BucketCopyReader\(""").findAll(f.readText()).map { f.name } }.toList().sorted()
        assertEquals(listOf("AfterMoveLook.kt", "FreeUp.kt", "FreeUpWorker.kt"), made)
        // Read only: the package's view of what waits, and the backup's list. The writer of deletions is not named (DeleteFromCloudEntryPointsTest).
        val copies = source("freeup/BucketCopies.kt")
        val leaving = copies.substring(copies.indexOf("fun leaving("), copies.indexOf("private const val TAG"))
        assertTrue(leaving.contains("repository(app).waiting() ?: return null"))
        assertTrue(leaving.contains("BackupStores.ledgerOnUse(app).removed(dest.target)"))
    }

    @Test
    fun aCheckThatFindsTheEngineHeldRunsAgainAndTheChoicesAreSavedOffTheMainThread() {
        val worker = source("freeup/FreeUpWorker.kt")
        assertTrue(worker.contains("if (result.busy) return@withContext Result.retry()"))
        val service = source("freeup/FreeUp.kt")
        val start = service.substring(service.indexOf("override fun startCheck("), service.indexOf("override fun stopCheck("))
        // The choices kept before the save decide whether the start replaces a check under other ones.
        assertTrue(Regex("""work\.launch \{\s*val before = store\.options\(\)\s*if \(!store\.saveOptions\(options\)\)[^\n]*\n\s*FreeUpScheduler\.start\(app, options, replace = FreeUpRules\.replacesCheck\(before, options\)\)""").containsMatchIn(start))
        assertTrue(service.contains("SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler"))
    }

    @Test
    fun theScreensGettersAndTheCloudRuleAreWired() {
        val service = source("freeup/FreeUp.kt")
        assertTrue(service.contains("override suspend fun savedOptions(): FreeUpOptions? = withContext(Dispatchers.IO) { store.options() }"))
        // recover(null) settles only, and does nothing while another job holds the engine.
        val recover = service.substring(service.indexOf("override suspend fun recover("))
        assertTrue(Regex("""if \(settle\(dest\)\.busy\) return@withContext[\s\S]{0,160}if \(requests != null\) restorer\(\)\.putBackChanged\(requests\)""").containsMatchIn(recover))
        // A destination that is not a folder (a bucket) is told apart before "no destination" (FreeUpRulesTest: isCloud), and is a bucket
        // only with the repository's stamp the phone reads for it: without one it is refused, never guessed.
        val rules = source("freeup/FreeUpRules.kt")
        val of = rules.substring(rules.indexOf("fun destinationOf("))
        assertTrue(of.substringBefore("val tree = config.treeUri").contains("if (isCloud(config.treeUri, config.hasDestination)) return bucketOf(config, name, bucket)"))
        val bucketOf = rules.substring(rules.indexOf("private fun bucketOf("), rules.indexOf("const val BUCKET_STAMP"))
        assertTrue(bucketOf.contains("if (bucket == null) return null to FreeUpRefusal.CLOUD_DESTINATION"))
        assertTrue(bucketOf.contains("val stamp = bucket.stamp?.takeIf { it.isNotBlank() } ?: return null to FreeUpRefusal.CLOUD_DESTINATION"))
        assertTrue(source("freeup/FreeUpChecker.kt").contains("destName = dest.name"))
    }

    @Test
    fun aCheckStartsOnlyWhenTheStoreKeepsItsChoices() {
        val worker = source("freeup/FreeUpWorker.kt")
        val start = worker.substring(worker.indexOf("override suspend fun doWork()"), worker.indexOf("val checker = FreeUpChecker("))
        assertTrue(Regex("""FreeUpRules\.choicesEnd\(service\.store\.options\(\), options\)\?\.let \{ end ->[\s\S]{0,160}return@withContext Result\.success\(FreeUpScheduler\.ended\(end, null\)\)""").containsMatchIn(start))
        // A start under other choices replaces a check that waits to retry, so that check does not hold the new one back.
        val schedule = worker.substring(worker.indexOf("fun start(context: Context, options: FreeUpOptions, replace: Boolean = false)"), worker.indexOf("fun stop(context: Context)"))
        assertTrue(schedule.contains("enqueueUniqueWork(UNIQUE, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)"))
    }
}
