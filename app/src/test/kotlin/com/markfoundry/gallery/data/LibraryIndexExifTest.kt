package com.markfoundry.gallery.data

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The EXIF date step: which photos are read, what a result does, and that the work resumes and is never redone. */
class LibraryIndexExifTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = LocalDateTime.of(2026, 12, 25, 12, 0).atZone(zone).toInstant().toEpochMilli()
    private val copiedSec = LocalDateTime.of(2026, 12, 1, 9, 0).atZone(zone).toEpochSecond()

    private fun wall(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun index(store: FakeIndexStore, ms: FakeMediaStore) = LibraryIndex(store, ms, now = { now }, zone = { zone })

    /** A camera photo copied from an old phone: no DATE_TAKEN (no offset in its EXIF), a generic name, a new file time. */
    private fun FakeMediaStore.copied(name: String = "DSC0${liveCount + 1}.JPG", mime: String = "image/jpeg") =
        insert(name = name, takenMs = 0, modifiedSec = copiedSec, mime = mime)

    private fun found(job: ExifJob, wallMs: Long, offset: Int? = null) = ExifResult(job, ExifDate(ExifState.FOUND, wallMs, offset))

    @Test
    fun onlyPhotosWithAFallbackDateAreRead() {
        val ms = FakeMediaStore()
        val copied = ms.copied()
        ms.insert() // DATE_TAKEN known
        ms.insert(name = "IMG_20240115_123456.jpg", takenMs = 0) // date in the name
        ms.insert(name = "clip.mp4", takenMs = 0, video = true)
        ms.insert(name = "anim.gif", takenMs = 0, mime = "image/gif")
        val png = ms.copied(name = "scan.png", mime = "image/png")
        val index = index(FakeIndexStore(), ms)
        assertTrue("nothing before a confirmed read", index.exifJobs(10).isEmpty())
        index.sync(Access.FULL)
        assertEquals(setOf(copied, png), index.exifJobs(10).map { it.id }.toSet())
        assertEquals(2, index.exifPending())
    }

    @Test
    fun theIndexSaysWhichPhotosItsExifStepHasReadSoADateChangeNeedNotReadThemAgain() {
        val ms = FakeMediaStore()
        val read = ms.copied()
        val waiting = ms.copied()
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.FULL)
        index.applyExif(listOf(ExifResult(index.exifJobs(10).single { it.id == read }, ExifDate.NONE)))
        assertEquals(mapOf(read to ExifState.NONE, waiting to ExifState.UNCHECKED), index.exifStates(listOf(read, waiting, 999L)))
    }

    @Test
    fun aFoundDateMovesThePhotoAndCountsAsTaken() {
        val ms = FakeMediaStore()
        val id = ms.copied()
        val store = FakeIndexStore()
        val index = index(store, ms)
        val before = (index.sync(Access.FULL) as SyncResult.Done).snapshot
        assertEquals(DateSource.MODIFIED, before.items.single().dateSource)
        val job = index.exifJobs(10).single()
        val after = index.applyExif(listOf(found(job, wall(2019, 7, 14, 18, 42))))
        assertNotNull(after)
        assertTrue(after!!.version > before.version)
        val item = after.items.single()
        assertEquals(DateSource.TAKEN, item.dateSource)
        assertEquals(LocalDateTime.of(2019, 7, 14, 18, 42).atZone(zone).toInstant().toEpochMilli(), item.takenMs)
        assertEquals(ExifState.FOUND, store.savedRows[id]!!.exif.state)
        assertTrue(index.exifJobs(10).isEmpty())
    }

    @Test
    fun anOffsetInTheFileWinsOverThePhonesZone() {
        val ms = FakeMediaStore()
        ms.copied()
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.FULL)
        val job = index.exifJobs(1).single()
        val item = index.applyExif(listOf(found(job, wall(2019, 7, 14, 18, 42), offset = -7 * 60)))!!.items.single()
        assertEquals(LocalDateTime.of(2019, 7, 15, 1, 42).toInstant(ZoneOffset.UTC).toEpochMilli(), item.takenMs)
    }

    @Test
    fun noDateIsRememberedAndAStartResumesWhereItStopped() {
        val ms = FakeMediaStore()
        val ids = List(5) { ms.copied() }
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        val jobs = index.exifJobs(2)
        assertEquals(2, jobs.size)
        assertNull(index.applyExif(jobs.map { ExifResult(it, ExifDate.NONE) }))
        // The next start reads the saved index and goes on with the three left.
        val next = index(store, ms)
        next.cached(Access.FULL)
        next.sync(Access.FULL)
        assertEquals(ids.toSet() - jobs.map { it.id }.toSet(), next.exifJobs(10).map { it.id }.toSet())
    }

    @Test
    fun aFileThatCouldNotBeOpenedIsTriedAgainOnlyNextStart() {
        val ms = FakeMediaStore()
        ms.copied()
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        val job = index.exifJobs(1).single()
        assertNull(index.applyExif(listOf(ExifResult(job, null))))
        assertTrue(index.exifJobs(1).isEmpty())
        val next = index(store, ms)
        next.sync(Access.FULL)
        assertEquals(listOf(job.id), next.exifJobs(1).map { it.id })
    }

    @Test
    fun aResultForAFileChangedSinceIsDroppedAndTheFileIsReadAgain() {
        val ms = FakeMediaStore()
        val id = ms.copied()
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.FULL)
        val job = index.exifJobs(1).single()
        ms.rewrite(id)
        index.sync(Access.FULL)
        assertNull(index.applyExif(listOf(found(job, wall(2019, 7, 14, 18, 42)))))
        val again = index.exifJobs(1).single()
        assertEquals(id, again.id)
        index.applyExif(listOf(found(again, wall(2019, 7, 14, 18, 42))))
        // An edit saved over the file later: the date read before no longer holds.
        ms.rewrite(id)
        index.sync(Access.FULL)
        assertEquals(listOf(id), index.exifJobs(1).map { it.id })
    }

    @Test
    fun aFavouriteChangeKeepsTheDateAndSoDoesAFullRead() {
        val ms = FakeMediaStore()
        val id = ms.copied()
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        val dated = index.applyExif(listOf(found(index.exifJobs(1).single(), wall(2019, 7, 14, 18, 42))))!!.items.single()
        ms.favorite(id, true)
        index.sync(Access.FULL)
        assertEquals(dated.takenMs, index.snapshot()!!.items.single().takenMs)
        index.sync(Access.FULL, rebuild = true)
        assertEquals(dated.takenMs, index.snapshot()!!.items.single().takenMs)
        assertEquals(ExifState.FOUND, store.savedRows[id]!!.exif.state)
    }

    @Test
    fun jobsAreCappedAndNewestFirst() {
        val ms = FakeMediaStore()
        val older = ms.insert(name = "a.jpg", takenMs = 0, modifiedSec = copiedSec - 86_400)
        val newer = ms.insert(name = "b.jpg", takenMs = 0, modifiedSec = copiedSec)
        repeat(10) { ms.insert(name = "c$it.jpg", takenMs = 0, modifiedSec = copiedSec - 2 * 86_400 - it) }
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.FULL)
        val jobs = index.exifJobs(2)
        assertEquals(listOf(newer, older), jobs.map { it.id })
    }
}
