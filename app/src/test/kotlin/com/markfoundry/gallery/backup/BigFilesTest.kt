package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.domain.BackupSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Files too big for a backup in the background: Android ends plain work after ten minutes and a cut upload starts again from its first
 * byte, so without a rule one large video is sent again in every slice, for ever. The slices here are driven by a fake clock through the
 * same three steps the run takes: [BigFiles.forRun], [BigFiles.afterSlice], [SliceEnd.afterStop].
 */
class BigFilesTest {
    private val start = 1_800_000_000_000L
    private val mb = 1_000_000L

    private fun file(id: Long, sizeMb: Long) = BackupSource("DCIM/Camera/F$id", "F$id", "DCIM/Camera/", sizeMb * mb, 1_700_000_000_000L + id, start - id * 1000, id, "video/mp4")

    /**
     * One night on a phone: slices of [sliceSeconds] at [mbPerSecond], the files in flight sharing the line. The lanes are the run's: four
     * at once, and in the background **every small file first, then one big file at a time with nothing beside it** (`bigUploadsAllowed`
     * under one). [bigAtOnce] of one or more puts an old rule back (that many big files beside the photos) to show what it cost. A cut
     * carries the seconds the file had the line to itself before the stop, as the run log measures them.
     */
    private inner class Night(val files: List<BackupSource>, var mbPerSecond: Double = 2.5, val sliceSeconds: Long = 600, val bigAtOnce: Int = 0) {
        var state = BackupWatchState()
        var now = start
        val done = LinkedHashSet<Long>()
        var slices = 0
        var sentMb = 0.0
        var last: SliceEnd.Next? = null

        /** One slice, as [BackupRun] runs it. Returns what it does next. */
        fun slice(background: Boolean): SliceEnd.Next {
            slices++
            val taken = BigFiles.forRun(files.filter { it.mediaId !in done }, state, background, now)
            val copied = HashSet<Long>()
            val cut = ArrayList<BigFiles.Cut>()
            // A fair share of the line among the files in flight; a file that ends hands its place to the next.
            val small = ArrayDeque(taken.filter { it.sizeBytes < com.markfoundry.sealedbucket.backup.UploadSlots.SMALL_BELOW })
            val big = ArrayDeque(taken.filter { it.sizeBytes >= com.markfoundry.sealedbucket.backup.UploadSlots.SMALL_BELOW })
            data class Flight(val s: BackupSource, var leftMb: Double, val since: Double, val isBig: Boolean)
            val flying = ArrayList<Flight>()
            var t = 0.0
            // When a file last ended beside the ones still in flight: until then they shared the line.
            var lastEnd = Double.NEGATIVE_INFINITY
            val limit = if (background) sliceSeconds.toDouble() else Double.MAX_VALUE
            val alone = background && bigAtOnce < 1
            val bigLanes = if (background) bigAtOnce else 3
            while (true) {
                if (alone) {
                    while (flying.size < 4 && small.isNotEmpty()) small.removeFirst().let { flying += Flight(it, it.sizeBytes.toDouble() / mb, t, false) }
                    if (flying.isEmpty() && big.isNotEmpty()) big.removeFirst().let { flying += Flight(it, it.sizeBytes.toDouble() / mb, t, true) }
                } else {
                    while (flying.count { it.isBig } < bigLanes && flying.size < 4 && big.isNotEmpty()) big.removeFirst().let { flying += Flight(it, it.sizeBytes.toDouble() / mb, t, true) }
                    while (flying.size < 4 && small.isNotEmpty()) small.removeFirst().let { flying += Flight(it, it.sizeBytes.toDouble() / mb, t, false) }
                }
                if (flying.isEmpty() || t >= limit) break
                val each = mbPerSecond / flying.size
                val next = flying.minOf { it.leftMb } / each
                val step = minOf(next, limit - t)
                for (f in flying) f.leftMb -= each * step
                sentMb += mbPerSecond * step
                t += step
                val ended = flying.filter { it.leftMb <= 1e-6 }
                if (ended.isNotEmpty()) lastEnd = t
                ended.forEach { copied += it.s.mediaId }
                flying.removeAll(ended)
            }
            // The time limit ends the slice while files are in flight (they began at the limit at the latest) or still wait.
            val timedOut = flying.isNotEmpty() || small.isNotEmpty() || big.isNotEmpty()
            for (f in flying) {
                val seconds = t - f.since
                val aloneFor = if (flying.size > 1) 0.0 else minOf(seconds, t - lastEnd)
                cut += BigFiles.Cut(f.s.mediaId, f.s.sizeBytes, seconds.toLong(), aloneFor.toLong())
            }
            done += copied
            now += (t * 1000).toLong() + 30_000
            val code = if (timedOut) WorkInfo.STOP_REASON_TIMEOUT else null
            val after = BigFiles.afterSlice(state, cut, copied, background, BackupWhy.isTimeLimit(code), now)
            state = after.state
            if (!timedOut) return SliceEnd.Next.DONE.also { last = it }
            return SliceEnd.afterStop(byUser = false, stopCode = code, background = background, copied = copied.size, counted = after.counted).also {
                if (it == SliceEnd.Next.HOLD) state = state.copy(noProgressAtMs = now)
                last = it
            }
        }

        /** The automatic backup, slice after slice, until it stops going on by itself. */
        fun runInBackground(max: Int = 200) {
            while (slices < max && slice(background = true) == SliceEnd.Next.CONTINUE_FRESH) Unit
        }
    }

    @Test
    fun oneLargeVideoDoesNotLoopForEverAndTheSmallFilesAreCopied() {
        // 2.5 MB/s (20 Mbit/s): a slice moves 1.5 GB. The 4 GB video (the newest file) can never finish in one; the 60 photos can.
        val video = file(1, 4_000)
        val photos = (2L..61L).map { file(it, 5) }
        val night = Night(listOf(video) + photos)
        night.runInBackground()
        assertEquals("every small file is copied", photos.map { it.mediaId }.toSet(), night.done)
        assertEquals("the run ends by itself", SliceEnd.Next.DONE, night.last)
        assertTrue("in a few slices, not all night: ${night.slices}", night.slices <= 3)
        assertEquals("the video was cut twice and is left to a run with the foreground", BigFiles.MAX_CUTS, night.state.cuts[1L])
        assertEquals(1, BigFiles.count(listOf(video), night.state, night.now))
        assertTrue("what was sent in vain is two slices at most: ${night.sentMb.toLong()} MB", night.sentMb < 2 * 1_500 + 400)
    }

    @Test
    fun onlyLargeVideosEndAfterAFewSlicesAndNeverInALoop() {
        // Nothing here can finish in a slice. Without the rule this is ten minutes of upload, thirty seconds, and again, all night.
        val videos = (1L..6L).map { file(it, 3_000 + it) }
        val night = Night(videos)
        night.runInBackground()
        assertTrue("it stops going on by itself after a few slices: ${night.slices}", night.slices <= 3)
        assertEquals("the last slice has nothing it may take", SliceEnd.Next.DONE, night.last)
        assertTrue(night.done.isEmpty())
        // The size learnt from the first ones covers the rest: they are not each sent twice to find out.
        assertEquals(6, BigFiles.count(videos, night.state, night.now))
        assertTrue(BigFiles.forRun(videos, night.state, background = true, nowMs = night.now).isEmpty())
    }

    @Test
    fun aSliceThatCopiedNothingAndProvedNothingIsAHoldAndTheHoldIsSaved() {
        // Slices so short that no cut counts (Android's limit for a phone it restricts further): nothing is learnt, so going on would
        // send the same bytes again and again. One slice, then a hold.
        val night = Night((1L..4L).map { file(it, 3_000) }, sliceSeconds = BigFiles.CUT_SECONDS - 10)
        night.runInBackground()
        assertEquals(1, night.slices)
        assertEquals(SliceEnd.Next.HOLD, night.last)
        assertTrue("the hold is saved", night.state.noProgressAtMs > 0)
        assertTrue(night.state.cuts.isEmpty())
        // The table itself.
        val timeout = WorkInfo.STOP_REASON_TIMEOUT
        assertEquals(SliceEnd.Next.HOLD, SliceEnd.afterStop(false, timeout, background = true, copied = 0, counted = false))
        assertEquals("a file was copied: the next slice has less to do", SliceEnd.Next.CONTINUE_FRESH, SliceEnd.afterStop(false, timeout, background = true, copied = 1, counted = false))
        assertEquals("a cut was counted: the next slice is nearer to leaving the file out", SliceEnd.Next.CONTINUE_FRESH, SliceEnd.afterStop(false, timeout, background = true, copied = 0, counted = true))
        assertEquals("with the foreground six hours passed, not ten minutes", SliceEnd.Next.CONTINUE_FRESH, SliceEnd.afterStop(false, WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT, background = false, copied = 0, counted = false))
        assertEquals("a Stop is a Stop", SliceEnd.Next.DONE, SliceEnd.afterStop(true, timeout, background = true, copied = 0, counted = false))
        assertEquals("a pause is run again by WorkManager", SliceEnd.Next.RUN_AGAIN, SliceEnd.afterStop(false, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY, background = true, copied = 0, counted = false))
    }

    @Test
    fun aRunWithTheForegroundStillTakesThem() {
        val video = file(1, 4_000)
        val night = Night(listOf(video, file(2, 5)))
        night.runInBackground()
        assertFalse(1L in night.done)
        // "Back up now", a transfer job, or battery use Unrestricted: no slices, every file is taken.
        assertEquals(listOf(video), BigFiles.forRun(listOf(video), night.state, background = false, nowMs = night.now))
        night.slice(background = false)
        assertTrue("the manual run copies it", 1L in night.done)
        assertEquals("and a file that got through is no longer counted", null, night.state.cuts[1L])
    }

    @Test
    fun aCutCountsOnlyForATimeLimitInTheBackgroundAfterMinutesInFlight() {
        val long = listOf(BigFiles.Cut(7, 900 * mb, 500))
        val s = BackupWatchState()
        assertEquals(1, BigFiles.afterSlice(s, long, emptySet(), background = true, timeLimit = true, nowMs = start).state.cuts[7L])
        assertTrue(BigFiles.afterSlice(s, long, emptySet(), background = true, timeLimit = true, nowMs = start).counted)
        assertEquals("a Stop, a pause or a lost network says nothing of the file", s, BigFiles.afterSlice(s, long, emptySet(), background = true, timeLimit = false, nowMs = start).state)
        assertEquals("with the foreground the six-hour limit is no proof either", s, BigFiles.afterSlice(s, long, emptySet(), background = false, timeLimit = true, nowMs = start).state)
        val late = listOf(BigFiles.Cut(7, 900 * mb, BigFiles.CUT_SECONDS - 1))
        val after = BigFiles.afterSlice(s, late, emptySet(), background = true, timeLimit = true, nowMs = start)
        assertEquals("a file that began in the slice's last minutes proves nothing", s, after.state)
        assertFalse(after.counted)
        // Two big files cut together shared the line: the time measures the two, not either.
        val shared = listOf(BigFiles.Cut(7, 900 * mb, 500), BigFiles.Cut(8, 700 * mb, 500))
        assertEquals(s, BigFiles.afterSlice(s, shared, emptySet(), background = true, timeLimit = true, nowMs = start).state)
        // Photos in the other lanes shared the line with it up to the stop: three of them leave a video a quarter of the line, and
        // its ten minutes then say nothing of what it needs alone. Counted only with the line to itself for the four minutes.
        val besidePhotos = listOf(BigFiles.Cut(7, 900 * mb, 600, aloneSeconds = 0), BigFiles.Cut(9, 5 * mb, 3))
        assertEquals(s, BigFiles.afterSlice(s, besidePhotos, emptySet(), background = true, timeLimit = true, nowMs = start).state)
        val photosEndedLate = listOf(BigFiles.Cut(7, 900 * mb, 600, aloneSeconds = BigFiles.CUT_SECONDS - 1))
        assertEquals(s, BigFiles.afterSlice(s, photosEndedLate, emptySet(), background = true, timeLimit = true, nowMs = start).state)
        val photosEndedEarly = listOf(BigFiles.Cut(7, 900 * mb, 600, aloneSeconds = BigFiles.CUT_SECONDS))
        assertEquals(mapOf(7L to 1), BigFiles.afterSlice(s, photosEndedEarly, emptySet(), background = true, timeLimit = true, nowMs = start).state.cuts)
        // Not even a photo that was minutes in flight on a slow line: the small files' lanes are shared, so its time measures nothing.
        val slowPhoto = long + BigFiles.Cut(9, 5 * mb, 500)
        assertEquals(mapOf(7L to 1), BigFiles.afterSlice(s, slowPhoto, emptySet(), background = true, timeLimit = true, nowMs = start).state.cuts)
        // Under 256 MiB a file is counted for itself, no size is learnt from it, and it is left out for half a day only: a slow evening says
        // nothing of the next night.
        val smallish = listOf(BigFiles.Cut(7, BigFiles.MIN_BYTES - 1, 599))
        val one = BigFiles.afterSlice(s, smallish, emptySet(), background = true, timeLimit = true, nowMs = start).state
        val two = BigFiles.afterSlice(one, smallish, emptySet(), background = true, timeLimit = true, nowMs = start).state
        assertEquals(256L * 1024 * 1024, BigFiles.MIN_BYTES)
        assertEquals("no size is learnt under 256 MiB", 0L, two.bigFromBytes)
        assertTrue(BigFiles.waits(7, BigFiles.MIN_BYTES - 1, two, start + 60_000))
        assertFalse("another file of that size is not left out", BigFiles.waits(8, BigFiles.MIN_BYTES - 1, two, start + 60_000))
        assertFalse("and half a day later neither is this one", BigFiles.waits(7, BigFiles.MIN_BYTES - 1, two, start + BigFiles.SMALL_HOLD_MS))
        assertFalse("a learnt size never reaches under 256 MiB", BigFiles.waits(9, BigFiles.MIN_BYTES - 1, BackupWatchState(bigFromBytes = 1, bigAtMs = start), start))
        // A file of the small files' lane is never counted.
        assertEquals(s, BigFiles.afterSlice(s, listOf(BigFiles.Cut(9, 5 * mb, 599)), emptySet(), background = true, timeLimit = true, nowMs = start).state)
    }

    // ---- the review's probes: big files that fit a slice alone must get through

    @Test
    fun threeVideosThatEachFitASliceAloneAllGetThroughAndNoSizeIsLearnt() {
        // 700 MB at 2.5 MB/s is 280 seconds alone. Side by side all three were cut, twice, and 700 MB was learnt; one at a time they finish.
        val videos = (1L..3L).map { file(it, 700) }
        val night = Night(videos)
        night.runInBackground()
        assertEquals(setOf(1L, 2L, 3L), night.done)
        assertTrue("in two slices: ${night.slices}", night.slices <= 2)
        assertTrue(night.state.cuts.isEmpty())
        assertEquals(0L, night.state.bigFromBytes)
        // The old lanes, for the record: nothing copied, a size learnt far too small.
        val old = Night(videos, bigAtOnce = 3)
        old.runInBackground()
        assertTrue("side by side none gets through", old.done.isEmpty())
    }

    @Test
    fun fourVideosOfAGigabyteAllGetThrough() {
        val videos = (1L..4L).map { file(it, 1_000) }
        val night = Night(videos)
        night.runInBackground()
        assertEquals("each takes 400 seconds alone: one or two a slice", setOf(1L, 2L, 3L, 4L), night.done)
        assertEquals(0L, night.state.bigFromBytes)
        assertEquals(0, BigFiles.count(videos, night.state, night.now))
    }

    @Test
    fun aMixedLibraryLeavesOutOnlyTheVideosThatCannotFitASlice() {
        // 1.5 GB fits a slice alone at 2.5 MB/s; more does not. Thirty videos from 300 MB to 4 GB and two hundred photos.
        val sizes = listOf(300L, 3_900, 450, 700, 1_400, 2_600, 520, 900, 4_000, 1_100, 350, 1_300, 3_000, 610, 480, 2_000, 830, 1_250, 990, 1_480, 3_300, 400, 760, 1_050, 1_600, 560, 640, 1_900, 1_150, 870)
        val videos = sizes.mapIndexed { i, mbs -> file(i + 1L, mbs) }
        val photos = (1L..200L).map { file(100 + it, 5) }
        val night = Night(videos + photos)
        night.runInBackground()
        val fits = videos.filter { it.sizeBytes <= 1_450 * mb }.map { it.mediaId }.toSet()
        assertTrue("every photo is copied", night.done.containsAll(photos.map { it.mediaId }))
        assertTrue("every video that fits a slice alone is copied: missing ${fits - night.done}", night.done.containsAll(fits))
        assertEquals("the run ended by itself", SliceEnd.Next.DONE, night.last)
        assertTrue("what was learnt is a size that does not fit: ${night.state.bigFromBytes / mb} MB", night.state.bigFromBytes > 1_500 * mb)
        val left = videos.filter { it.mediaId !in night.done }
        assertEquals(left.size, BigFiles.count(left, night.state, night.now))
    }

    // ---- the third review's probes: a backlog of photos beside the videos, at 2.4 MB/s (a slice moves 1.44 GB)

    @Test
    fun tenVideosThatFitAloneAmongTwoThousandPhotosAllGetThroughAndNoSizeIsLearnt() {
        // 700 MB is 292 seconds alone. Beside three photo lanes it got a quarter of the line, was cut twice and 700 MB was learnt: every
        // video of the first backup was then left out for a week.
        val videos = (1L..10L).map { file(it, 700) }
        val photos = (1L..2_000L).map { file(100 + it, 5) }
        val night = Night(videos + photos, mbPerSecond = 2.4)
        night.runInBackground()
        assertEquals("every video is copied", videos.map { it.mediaId }.toSet(), night.done - photos.map { it.mediaId }.toSet())
        assertEquals(2_010, night.done.size)
        assertEquals("no size is learnt", 0L, night.state.bigFromBytes)
        assertEquals(SliceEnd.Next.DONE, night.last)
        // And little is sent in vain: the photos go first, so no video is cut for sharing the line with them.
        val total = (videos + photos).sumOf { it.sizeBytes } / mb
        assertTrue("sent ${night.sentMb.toLong()} MB for $total MB", night.sentMb < total + 10 * 700)
        // The same night with one video beside the photos (the rule before): the cut is not counted any more, so nothing is learnt.
        val beside = Night(videos + photos, mbPerSecond = 2.4, bigAtOnce = 1)
        beside.runInBackground()
        assertEquals(0L, beside.state.bigFromBytes)
        assertEquals(2_010, beside.done.size)
        assertTrue("but the video beside the photos was sent again in every slice: ${beside.sentMb.toLong()} MB", beside.sentMb > night.sentMb)
    }

    @Test
    fun fifteenVideosOfMixedSizesThatAllFitAloneAmongThreeThousandPhotosAllGetThrough() {
        // 300 MB to 1.2 GB: the largest is 500 seconds alone at 2.4 MB/s.
        val sizes = listOf(300L, 1_200, 450, 700, 1_100, 520, 900, 350, 1_000, 610, 480, 830, 990, 400, 760)
        val videos = sizes.mapIndexed { i, mbs -> file(i + 1L, mbs) }
        val photos = (1L..3_000L).map { file(100 + it, 5) }
        val night = Night(videos + photos, mbPerSecond = 2.4)
        night.runInBackground()
        assertEquals("15 of 15", videos.map { it.mediaId }.toSet(), night.done - photos.map { it.mediaId }.toSet())
        assertEquals(0L, night.state.bigFromBytes)
        assertEquals(0, BigFiles.count(videos, night.state, night.now))
        assertEquals(SliceEnd.Next.DONE, night.last)
    }

    @Test
    fun anOrdinaryNightOfThirtyPhotosAndOneVideoIsCopied() {
        val night = Night(listOf(file(1, 700)) + (2L..31L).map { file(it, 5) }, mbPerSecond = 2.4)
        night.runInBackground()
        assertEquals(31, night.done.size)
        assertEquals(1, night.slices)
        assertTrue(night.state.cuts.isEmpty())
    }

    @Test
    fun aSliceThatEndsExactlyAsItsUploadsEndWithFilesStillQueuedIsNotTakenForAFinishedRun() {
        // 2.5 MB/s: three 500 MB videos take 200 seconds each, the third ends on the limit, and a fourth still waits.
        val night = Night((1L..4L).map { file(it, 500) })
        assertEquals(SliceEnd.Next.CONTINUE_FRESH, night.slice(background = true))
        assertEquals(setOf(1L, 2L, 3L), night.done)
        night.runInBackground()
        assertEquals(4, night.done.size)
    }

    @Test
    fun aSlowEveningDoesNotLeaveASmallFileOutTheNextNight() {
        // 0.1 MB/s: a slice moves 60 MB. A 100 MB clip cannot get through, and it is first in the one lane for big files; the 45 MB photo
        // behind it can. The clip is cut twice and steps aside for that evening, the photo is copied, and no size is learnt: the next
        // night, at full speed, the clip is taken again and copied.
        val photo = file(1, 45)
        val clip = file(2, 100)
        val night = Night(listOf(clip, photo), mbPerSecond = 0.1)
        night.runInBackground()
        assertTrue("the 45 MB photo got through: ${night.done}", 1L in night.done)
        assertFalse(2L in night.done)
        assertEquals("no size was learnt from a slow evening", 0L, night.state.bigFromBytes)
        assertTrue("three slices: ${night.slices}", night.slices <= 3)
        assertEquals(SliceEnd.Next.DONE, night.last)
        assertFalse("another 45 MB photo taken later that evening is not left out", BigFiles.waits(3, 45 * mb, night.state, night.now))
        night.mbPerSecond = 2.5
        night.now += BigFiles.SMALL_HOLD_MS
        assertEquals(listOf(clip), BigFiles.forRun(listOf(clip), night.state, background = true, nowMs = night.now))
        night.slice(background = true)
        assertTrue("the next night it is copied", 2L in night.done)
    }

    @Test
    fun theSizeLearntIsBelievedForAWeekAndOneCutIsNotEnough() {
        val once = BigFiles.afterSlice(BackupWatchState(), listOf(BigFiles.Cut(7, 900 * mb, 500)), emptySet(), true, true, start).state
        assertFalse("cut once: tried once more", BigFiles.waits(7, 900 * mb, once, start))
        assertEquals(0L, once.bigFromBytes)
        val twice = BigFiles.afterSlice(once, listOf(BigFiles.Cut(7, 900 * mb, 500)), emptySet(), true, true, start).state
        assertTrue(BigFiles.waits(7, 900 * mb, twice, start))
        assertEquals(900 * mb, twice.bigFromBytes)
        assertTrue("a larger file waits with it", BigFiles.waits(8, 901 * mb, twice, start))
        assertFalse("a smaller one is tried", BigFiles.waits(9, 899 * mb, twice, start))
        assertFalse("a week later the size is tried again", BigFiles.waits(8, 901 * mb, twice, start + BigFiles.SIZE_HOLD_MS))
        assertTrue("just under a week the file that was cut twice still waits", BigFiles.waits(7, 900 * mb, twice, start + BigFiles.SIZE_HOLD_MS - 1))
        assertFalse("and its own count ends with the size: a week later, and a month later, it is tried again", BigFiles.waits(7, 900 * mb, twice, start + BigFiles.SIZE_HOLD_MS))
        assertFalse(BigFiles.waits(7, 900 * mb, twice, start + 30L * 24 * 60 * 60_000))
        // A cut a week after the last one starts the count again at one: it does not add to a count that is no longer believed.
        val later = BigFiles.afterSlice(twice, listOf(BigFiles.Cut(7, 900 * mb, 500)), emptySet(), true, true, start + BigFiles.SIZE_HOLD_MS + 5).state
        assertEquals(1, later.cuts[7L])
        assertFalse(BigFiles.waits(7, 900 * mb, later, start + BigFiles.SIZE_HOLD_MS + 6))
        // A new destination forgets all of it.
        assertEquals(
            "also since when files wait and when one was last copied: those were the old destination's",
            BackupWatchState(userStopAtMs = 4),
            BigFiles.forgotten(twice.copy(userStopAtMs = 4, noProgressAtMs = 9, bigSinceMs = 3, pendingSinceMs = 5, lastCopiedAtMs = 6, selectedParked = mapOf("wifi" to 7L))),
        )
    }

    @Test
    fun theRunTakesTheSameThreeSteps() {
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val run = worker.substringAfter("private suspend fun runBackup(): RunNext {").substringBefore("internal object SliceEnd")
        assertTrue(run.contains("val background = !shown"))
        assertTrue("big files alone and last in the background", run.contains("bigUploadsAllowed = { if (background) BIG_ALONE else UploadSlots.MAX }") && worker.contains("const val BIG_ALONE = 0"))
        assertTrue(run.contains("val taken = BigFiles.forRun(sources, watch.flow.value, background, System.currentTimeMillis())"))
        assertTrue("either engine gets what was taken", run.contains("onDrive.run(taken, control, ledger, reader, config.arrangement) else keyed!!.run(taken, control, ledger, reader)"))
        assertTrue(run.contains("BigFiles.remember(watch, runLog.cut, runLog.copiedIds, background && !mobile, BackupWhy.isTimeLimit(stoppedBy), System.currentTimeMillis())"))
        assertTrue(run.contains("SliceEnd.afterStop(byUser, stoppedBy, background, result.copied, cutCounted || mobileCut)"))
        val hold = run.substringAfter("SliceEnd.Next.HOLD -> {").substringBefore("SliceEnd.Next.RUN_AGAIN")
        assertTrue("the hold is saved", hold.contains("watch.update { it.copy(noProgressAtMs = System.currentTimeMillis()) }"))
        assertTrue("and the stopped work is taken out, so WorkManager does not run it again", hold.contains("host.retire()") && hold.contains("RunNext.DONE"))
        assertFalse("nothing goes on by itself", hold.contains("continueSoon"))
        assertTrue("files left out are not 'nothing left'", run.contains("result.remaining == 0 && leftOut == 0"))
        // What the run log hands over is what the engine reports of each file.
        var t = 0L
        val log = BackupRunLog(log = {}, clock = { t })
        val notes = log.notes { null }
        t = 100_000
        notes.fileEnded(6, 5 * mb, 2, com.markfoundry.sealedbucket.backup.BackupRunNotes.FILE_COPIED)
        notes.fileEnded(8, 5 * mb, 2, com.markfoundry.sealedbucket.backup.BackupRunNotes.FILE_FAILED)
        t = 400_000
        notes.fileEnded(5, 900 * mb, 400, com.markfoundry.sealedbucket.backup.BackupRunNotes.FILE_STOPPED)
        // In flight for 400 seconds, and alone on the line since the last other file ended, 300 seconds before the stop.
        assertEquals(listOf(BigFiles.Cut(5, 900 * mb, 400, aloneSeconds = 300)), log.cut.toList())
        assertEquals(setOf(6L), log.copiedIds.toSet())
        // A photo stopped with it was in flight to the end: the video was never alone.
        t = 400_050
        notes.fileEnded(9, 5 * mb, 3, com.markfoundry.sealedbucket.backup.BackupRunNotes.FILE_STOPPED)
        assertEquals(listOf(0L, 0L), log.cut.map { it.aloneSeconds })
        // Nothing else ever ended: alone for all of its flight.
        val only = BackupRunLog(log = {}, clock = { 600_000 })
        only.notes { null }.fileEnded(5, 900 * mb, 600, com.markfoundry.sealedbucket.backup.BackupRunNotes.FILE_STOPPED)
        assertEquals(listOf(BigFiles.Cut(5, 900 * mb, 600, aloneSeconds = 600)), only.cut.toList())
    }
}
