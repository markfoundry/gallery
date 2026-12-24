package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.Hashing
import com.markfoundry.gallery.edit.Pixels
import com.markfoundry.gallery.edit.TestImages
import com.markfoundry.gallery.testItem
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlurScoreTest {
    private fun score(r: com.markfoundry.gallery.edit.Raster): Pair<Float, Float> {
        val (w, h, g) = BlurScore.grayPlane(r)
        return BlurScore.score(g, w, h) to BlurScore.detail(g)
    }

    @Test
    fun sharpScoresHigherThanBlurred() {
        val sharp = TestImages.checker(512, 384, cell = 6)
        val soft = TestImages.blur(sharp, r = 6)
        val (s, sd) = score(sharp)
        val (b, bd) = score(soft)
        assertTrue("sharp $s blurred $b", s > b * 5)
        assertEquals(BlurScore.Level.SHARP, BlurScore.level(s, sd))
        assertTrue(BlurScore.level(b, bd) != BlurScore.Level.SHARP)
    }

    @Test
    fun grayPlaneLongSideIs128() {
        val (w, h, g) = BlurScore.grayPlane(TestImages.scene(1000, 500))
        assertEquals(128, w)
        assertEquals(64, h)
        assertEquals(w * h, g.size)
        val (sw, sh, _) = BlurScore.grayPlane(TestImages.scene(50, 20))
        assertEquals(50 to 20, sw to sh)
    }

    @Test
    fun flatPicturesAreNotJudged() {
        val (s, d) = score(TestImages.solid(300, 200, Pixels.rgb(90, 90, 90)))
        assertEquals(0f, s, 1e-3f)
        assertEquals(BlurScore.Level.UNKNOWN, BlurScore.level(s, d))
    }

    @Test
    fun levelsFollowTheThresholds() {
        assertEquals(BlurScore.Level.VERY, BlurScore.level(BlurScore.VERY_BLURRY - 1, 50f))
        assertEquals(BlurScore.Level.SLIGHTLY, BlurScore.level(BlurScore.SLIGHTLY_BLURRY - 1, 50f))
        assertEquals(BlurScore.Level.SHARP, BlurScore.level(BlurScore.SLIGHTLY_BLURRY + 1, 50f))
    }
}

class DuplicatesTest {
    private fun cand(id: Long, size: Long, sha: String?, w: Int = 4000, h: Int = 3000, path: String = "DCIM/Camera/", added: Long = 1000, gps: Boolean = false) =
        DuplicateCandidate(testItem(id, sizeBytes = size, width = w, height = h, addedSec = added).copy(relativePath = path), sha, gps)

    @Test
    fun onlyItemsSharingASizeAreWorthHashing() {
        val items = listOf(testItem(1, sizeBytes = 10), testItem(2, sizeBytes = 10), testItem(3, sizeBytes = 11), testItem(4, sizeBytes = 0), testItem(5, sizeBytes = 0))
        assertEquals(listOf(1L, 2L), Duplicates.sizeCollisions(items).map { it.id }.sorted())
    }

    @Test
    fun setsNeedTheSameSizeAndTheSameHash() {
        val sets = Duplicates.find(listOf(cand(1, 10, "a"), cand(2, 10, "a"), cand(3, 10, "b"), cand(4, 20, "a"), cand(5, 10, null)))
        assertEquals(1, sets.size)
        assertEquals(setOf(1L, 2L), sets[0].items.map { it.id }.toSet())
    }

    /** Design 5.35: highest resolution, then largest file, then oldest date, then a Camera folder. */
    @Test
    fun keeperPrefersResolutionThenSizeThenOldestThenCamera() {
        fun keeper(vararg c: DuplicateCandidate) = Duplicates.keeperOrder.let { order -> c.sortedWith(order).first().item.id }
        assertEquals(2L, keeper(cand(1, 10, "x", w = 1600, h = 1200), cand(2, 10, "x")))
        assertEquals(1L, keeper(cand(1, 20, "x", added = 99), cand(2, 10, "x", added = 10)))
        // Oldest wins over the Camera folder: a copy added first is kept even from a messaging app.
        assertEquals(1L, keeper(cand(1, 10, "x", path = "Pictures/WhatsApp/", added = 10), cand(2, 10, "x", added = 99)))
        assertEquals(3L, keeper(cand(4, 10, "x", added = 50), cand(3, 10, "x", added = 20)))
        // An unknown date counts as the newest.
        assertEquals(8L, keeper(cand(7, 10, "x", added = 0), cand(8, 10, "x", added = 20)))
        // Same date: the Camera copy, then the one with a location, then the lowest id.
        assertEquals(2L, keeper(cand(1, 10, "x", path = "Download/"), cand(2, 10, "x")))
        assertEquals(1L, keeper(cand(1, 10, "x", gps = true), cand(2, 10, "x")))
        assertEquals(5L, keeper(cand(6, 10, "x"), cand(5, 10, "x")))
        assertEquals(1L, Duplicates.find(listOf(cand(2, 10, "x", added = 99), cand(1, 10, "x", added = 10))).single().keeper.id)
    }

    @Test
    fun aSetEmptiesCompletelyOnlyWhenTheUserInsisted() {
        val set = Duplicates.find(listOf(cand(1, 10, "a", added = 1), cand(2, 10, "a"), cand(3, 10, "a"))).single()
        val all = set.items.map { it.id }.toSet()
        assertEquals(2, Duplicates.trashable(set.items, set.keeper.id, all, insisted = false).size)
        assertEquals(3, Duplicates.trashable(set.items, set.keeper.id, all, insisted = true).size)
        assertEquals(listOf(2L), Duplicates.trashable(set.items, set.keeper.id, setOf(2L), insisted = true).map { it.id })
    }

    @Test
    fun theKeeperIsNeverPreselectedAndSetsSortByWin() {
        val sets = Duplicates.find(listOf(cand(1, 10, "a"), cand(2, 10, "a"), cand(3, 900, "b"), cand(4, 900, "b"), cand(5, 900, "b")))
        assertEquals(1800L, sets[0].reclaimBytes)
        for (s in sets) assertTrue(s.keeper.id !in s.others.map { it.id })
    }

    @Test
    fun aWholeSetCanNeverGoToTrash() {
        val set = Duplicates.find(listOf(cand(1, 10, "a"), cand(2, 10, "a"), cand(3, 10, "a"))).single()
        val all = set.items.map { it.id }.toSet()
        assertEquals(set.others.map { it.id }.toSet(), Duplicates.trashable(set, all).map { it.id }.toSet())
        assertEquals(listOf(set.keeper.id), Duplicates.trashable(set, setOf(set.keeper.id)).map { it.id })
    }
}

class SimilarTest {
    private fun c(id: Long, t: Long, hash: Long, blur: Float = 10f, fav: Boolean = false) =
        SimilarCandidate(testItem(id, takenMs = t).copy(favorite = fav), hash, blur)

    private val h = 0x0F0F_0F0F_0F0F_0F0FL

    @Test
    fun burstsWithinTheWindowCluster() {
        val sets = Similar.cluster(listOf(c(1, 1_000, h), c(2, 4_000, h xor 0b111), c(3, 9_000, h xor 0b11), c(4, 60_000, h)))
        assertEquals(1, sets.size)
        assertEquals(listOf(1L, 2L, 3L), sets[0].items.map { it.id })
    }

    @Test
    fun farApartInTimeOrInHashDoNotCluster() {
        assertTrue(Similar.cluster(listOf(c(1, 1, h), c(2, Similar.WINDOW_MS + 2, h))).isEmpty())
        assertTrue(Similar.cluster(listOf(c(1, 1, h), c(2, 1_000, h xor 0b1111111))).isEmpty())
        assertEquals(1, Similar.cluster(listOf(c(1, 1, h), c(2, 1_000, h xor 0b111111))).size)
    }

    @Test
    fun undatedPhotosAreLeftOut() {
        assertTrue(Similar.cluster(listOf(c(1, 0, h), c(2, 0, h))).isEmpty())
    }

    @Test
    fun bestShotIsFavouriteThenSharpestThenNewest() {
        assertEquals(1L, Similar.cluster(listOf(c(1, 1_000, h, blur = 1f, fav = true), c(2, 2_000, h, blur = 90f))).single().best.id)
        assertEquals(2L, Similar.cluster(listOf(c(1, 1_000, h, blur = 10f), c(2, 2_000, h, blur = 90f), c(3, 3_000, h, blur = 40f))).single().best.id)
        assertEquals(3L, Similar.cluster(listOf(c(1, 1_000, h), c(3, 3_000, h))).single().best.id)
    }

    @Test
    fun realPicturesClusterOnlyWithTheirOwnBurst() {
        val a = TestImages.scene(320, 240, seed = 1)
        val aNext = TestImages.recompress(a, 0.4f)
        val b = TestImages.scene(320, 240, seed = 2)
        fun hash(r: com.markfoundry.gallery.edit.IntRaster) = Hashing.pHash(Hashing.gray(r))
        val sets = Similar.cluster(listOf(c(1, 1_000, hash(a)), c(2, 1_500, hash(aNext)), c(3, 2_000, hash(b))))
        assertEquals(listOf(listOf(1L, 2L)), sets.map { s -> s.items.map { it.id } })
    }

    @Test
    fun fiftyThousandPhotosInDenseBurstsClusterQuickly() {
        // 5,000 bursts of 10 frames 300 ms apart, bursts 12 s apart: every window holds ~30 photos.
        val rnd = kotlin.random.Random(4)
        val cands = ArrayList<SimilarCandidate>(50_000)
        for (b in 0 until 5_000) {
            val base = rnd.nextLong()
            for (f in 0 until 10) {
                val id = (b * 10 + f + 1).toLong()
                cands += c(id, 1_000_000L + b * 12_000L + f * 300L, base xor (1L shl rnd.nextInt(64)), blur = rnd.nextFloat())
            }
        }
        cands.shuffle(rnd)
        var sets: List<SimilarSet> = emptyList()
        val ms = com.markfoundry.gallery.bestTimeMs(runs = 2) { sets = Similar.cluster(cands) }
        assertTrue("took $ms ms", ms < 3_000)
        assertEquals(5_000, sets.size)
        assertTrue(sets.all { it.items.size == 10 })
    }
}

class CleanupListsTest {
    private val now = 1_798_000_000_000L
    private val zone = ZoneId.of("UTC")

    @Test
    fun largeFilesUseSeparateThresholdsForPhotosAndVideos() {
        val items = listOf(
            testItem(1, sizeBytes = 15_000_001), testItem(2, sizeBytes = 15_000_000),
            testItem(3, sizeBytes = 99_000_000, isVideo = true), testItem(4, sizeBytes = 412_000_000, isVideo = true),
        )
        assertEquals(listOf(4L, 1L), CleanupLists.large(items).map { it.id })
    }

    @Test
    fun oldestFirstSortsByCaptureTime() {
        val items = listOf(testItem(1, takenMs = 3_000, sizeBytes = 20_000_000), testItem(2, takenMs = 1_000, sizeBytes = 30_000_000))
        assertEquals(listOf(2L, 1L), CleanupLists.large(items, LargeSort.OLDEST).map { it.id })
    }

    @Test
    fun screenshotsAreTheScreenshotsCollection() {
        val shot = testItem(1).copy(relativePath = "Pictures/Screenshots/", bucket = "Screenshots")
        val photo = testItem(2)
        assertEquals(listOf(1L), CleanupLists.screenshots(listOf(shot, photo)).map { it.id })
        assertEquals(Albums.collection(CollectionKind.SCREENSHOTS, listOf(shot, photo)), CleanupLists.screenshots(listOf(shot, photo)))
    }

    @Test
    fun screenshotAgesSplitByMonthAndYear() {
        val day = 86_400_000L
        fun shot(id: Long, t: Long) = testItem(id, takenMs = t).copy(relativePath = "Pictures/Screenshots/")
        val groups = CleanupLists.screenshotGroups(listOf(shot(1, now - day), shot(2, now - 100 * day), shot(3, now - 400 * day), shot(4, 0)), now, zone)
        assertEquals(listOf(1L), groups[ScreenshotAge.THIS_MONTH]?.map { it.id })
        assertEquals(listOf(2L), groups[ScreenshotAge.THIS_YEAR]?.map { it.id })
        assertEquals(setOf(3L, 4L), groups[ScreenshotAge.OLDER]?.map { it.id }?.toSet())
        assertEquals(ScreenshotAge.entries.toList(), groups.keys.toList())
    }

    @Test
    fun blurryListHasOnlyBlurryPhotosWorstFirst() {
        val list = CleanupLists.blurry(listOf(
            BlurryItem(testItem(1), 30f, BlurScore.Level.SLIGHTLY),
            BlurryItem(testItem(2), 5f, BlurScore.Level.VERY),
            BlurryItem(testItem(3), 500f, BlurScore.Level.SHARP),
            BlurryItem(testItem(4), 0f, BlurScore.Level.UNKNOWN),
        ))
        assertEquals(listOf(2L, 1L), list.map { it.item.id })
    }
}

class CleanupFormatTest {
    private val us = java.util.Locale.US

    @Test
    fun sizesReadLikeTheDesignCopy() {
        assertEquals("6.2 GB", CleanupFormat.size(6_200_000_000, us))
        assertEquals("1.1 GB", CleanupFormat.size(1_120_000_000, us))
        assertEquals("412 MB", CleanupFormat.size(412_300_000, us))
        assertEquals("9 MB", CleanupFormat.size(9_000_000, us))
        assertEquals("820 KB", CleanupFormat.size(820_000, us))
        assertEquals("512 B", CleanupFormat.size(512, us))
        // No "1000 MB" and no "1000 KB": the next unit takes over.
        assertEquals("1.0 GB", CleanupFormat.size(999_700_000, us))
        assertEquals("1 MB", CleanupFormat.size(999_600, us))
        assertEquals("12.4 GB", CleanupFormat.size(12_400_000_000, us))
        assertEquals("0 B", CleanupFormat.size(-5, us))
    }

    @Test
    fun spokenSizesSayTheUnit() {
        assertEquals("6.2 gigabytes", CleanupFormat.spokenSize(6_200_000_000, us))
        assertEquals("1 megabyte", CleanupFormat.spokenSize(1_000_000, us))
        assertEquals("388 megabytes", CleanupFormat.spokenSize(388_000_000, us))
    }

    @Test
    fun countsGroupAndAgree() {
        assertEquals("1,904 items", CleanupFormat.count(1904, "item", "items", us))
        assertEquals("1 set", CleanupFormat.count(1, "set", "sets", us))
    }

    @Test
    fun kindsComeFromTheirRoutes() {
        assertEquals(CleanupKind.SCREENSHOTS, CleanupKind.fromRoute("screenshots"))
        assertEquals(CleanupKind.LARGE, CleanupKind.fromRoute("LARGE"))
        assertEquals(null, CleanupKind.fromRoute("photos"))
        assertEquals(null, CleanupKind.fromRoute(null))
    }
}
