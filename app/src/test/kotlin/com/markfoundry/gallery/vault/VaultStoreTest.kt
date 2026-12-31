package com.markfoundry.gallery.vault

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultStoreTest {
    private val env = TestEnv()
    private val dir = File(env.dir, "store").apply { mkdirs() }
    private val keys = VaultKeys.generate()
    private val store = VaultStore(dir, "vault-1", keys, env.durability)

    @After
    fun tearDown() = env.cleanup()

    private fun put(bytes: ByteArray, name: String = "IMG_1.jpg", thumb: ByteArray? = "t".toByteArray()): VaultItem {
        val uuid = VaultStore.newUuid()
        val (sha, size) = store.writeMedia(uuid, ByteArrayInputStream(bytes))
        thumb?.let { store.writeThumb(uuid, it) }
        val item = VaultItem(uuid, name, "image/jpeg", false, size, sha, 1, 4000, 3000, 0, "Camera", "DCIM/Camera/", false, 1, thumb != null)
        store.commit(item)
        return item
    }

    private fun readAll(uuid: String) = store.openMedia(uuid).use { it.readBytes() }

    private fun assertUnreadable(uuid: String) {
        try {
            readAll(uuid)
            throw AssertionError("expected the read to fail")
        } catch (_: IOException) {
        } catch (_: GeneralSecurityException) {
        }
        assertFalse(store.verify(uuid))
    }

    @Test
    fun mediaRoundTripsAndHashes() {
        val bytes = bytesOf(2_500_000, 1)
        val item = put(bytes)
        assertArrayEquals(bytes, readAll(item.uuid))
        assertEquals(sha256Hex(ByteArrayInputStream(bytes)), store.hashMedia(item.uuid))
        assertTrue(store.verify(item.uuid))
        assertEquals(bytes.size.toLong(), item.sizeBytes)
    }

    @Test
    fun seekingReadsAnyRangeAcrossSegments() {
        val bytes = bytesOf(3_400_000, 2)
        val item = put(bytes)
        store.openMediaSeekable(item.uuid).use { ch ->
            assertEquals(bytes.size.toLong(), ch.size())
            for (pos in listOf(0L, 1_048_570L, 2_097_000L, 3_399_990L, 1_000L)) {
                val buf = ByteBuffer.allocate(10.coerceAtMost((bytes.size - pos).toInt()))
                ch.position(pos)
                while (buf.hasRemaining() && ch.read(buf) > 0) Unit
                assertArrayEquals("at $pos", bytes.copyOfRange(pos.toInt(), pos.toInt() + buf.capacity()), buf.array())
            }
        }
    }

    @Test
    fun aFlippedBitAnywhereFails() {
        val item = put(bytesOf(1_500_000, 3))
        val f = store.mediaFile(item.uuid)
        RandomAccessFile(f, "rw").use { raf ->
            raf.seek(1_200_000)
            val b = raf.read()
            raf.seek(1_200_000)
            raf.write(b xor 0x01)
        }
        assertUnreadable(item.uuid)
    }

    @Test
    fun aTruncatedFileFails() {
        val item = put(bytesOf(2_200_000, 4))
        val f = store.mediaFile(item.uuid)
        RandomAccessFile(f, "rw").use { it.setLength(it.length() - 100) }
        assertUnreadable(item.uuid)
        // Cut exactly at a segment boundary: every remaining segment is intact, only the end is missing.
        RandomAccessFile(f, "rw").use { it.setLength(2L * 1_048_576) }
        assertUnreadable(item.uuid)
    }

    @Test
    fun swappedSegmentsFail() {
        val item = put(bytesOf(3_500_000, 5))
        val seg = 1_048_576
        RandomAccessFile(store.mediaFile(item.uuid), "rw").use { raf ->
            val a = ByteArray(seg).also { raf.seek(seg.toLong()); raf.readFully(it) }
            val b = ByteArray(seg).also { raf.seek(2L * seg); raf.readFully(it) }
            raf.seek(seg.toLong()); raf.write(b)
            raf.seek(2L * seg); raf.write(a)
        }
        assertUnreadable(item.uuid)
    }

    @Test
    fun aFileUnderAnotherItemsNameFails() {
        val a = put(bytesOf(10_000, 6), "a.jpg")
        val b = put(bytesOf(10_000, 7), "b.jpg")
        store.mediaFile(a.uuid).copyTo(store.mediaFile(b.uuid), overwrite = true)
        assertUnreadable(b.uuid)
    }

    @Test
    fun aThumbnailCannotPassForAnotherItemsThumbnail() {
        val a = put(bytesOf(100, 8), thumb = "thumb-a".toByteArray())
        val b = put(bytesOf(100, 9), thumb = "thumb-b".toByteArray())
        assertEquals("thumb-a", String(store.readThumb(a.uuid)!!))
        File(dir, "${a.uuid}.thumb").copyTo(File(dir, "${b.uuid}.thumb"), overwrite = true)
        assertNull(store.readThumb(b.uuid))
    }

    @Test
    fun theIndexIsRebuiltFromItemMetadataWhenMissingOrDamaged() {
        val a = put(bytesOf(100, 10))
        val b = put(bytesOf(100, 11))
        File(dir, "index.bin").writeBytes(Rng.bytes(200))
        val again = VaultStore(dir, "vault-1", keys, env.durability)
        val report = again.load()
        assertTrue(report.rebuiltIndex)
        assertEquals(setOf(a.uuid, b.uuid), again.items.value.map { it.uuid }.toSet())
        File(dir, "index.bin").delete()
        assertEquals(2, VaultStore(dir, "vault-1", keys, env.durability).load().items)
    }

    @Test
    fun loadRemovesLeftoversButNeverFilesOfCommittedOrProtectedItems() {
        val kept = put(bytesOf(100, 12))
        val orphan = VaultStore.newUuid()
        store.writeMedia(orphan, ByteArrayInputStream(bytesOf(100, 13))) // never committed
        val busy = VaultStore.newUuid()
        store.writeMedia(busy, ByteArrayInputStream(bytesOf(100, 14))) // an import in progress
        val unreadable = VaultStore.newUuid()
        store.writeMedia(unreadable, ByteArrayInputStream(bytesOf(100, 15)))
        File(dir, "$unreadable.meta").writeBytes(Rng.bytes(64))
        File(dir, "${VaultStore.newUuid()}.part").writeBytes(ByteArray(3))
        File(dir, "index.bin.tmp").writeBytes(ByteArray(3)) // a crash mid atomic write
        File(dir, "notes.txt").writeBytes(ByteArray(3)) // not ours to judge: kept

        val report = VaultStore(dir, "vault-1", keys, env.durability).load(protectedUuids = setOf(busy))
        assertEquals(3, report.removedLeftovers)
        assertTrue(File(dir, "notes.txt").isFile)
        assertEquals(1, report.unreadable)
        assertTrue(store.mediaFile(kept.uuid).isFile)
        assertFalse(store.mediaFile(orphan).isFile)
        assertTrue(store.mediaFile(busy).isFile)
        assertTrue(store.mediaFile(unreadable).isFile)
    }

    @Test
    fun removeTakesTheItemOutThenDeletesItsFiles() {
        val a = put(bytesOf(100, 16))
        store.remove(listOf(a.uuid))
        assertTrue(store.items.value.isEmpty())
        assertTrue(dir.listFiles()!!.none { it.name.startsWith(a.uuid) })
    }

    @Test
    fun aLockDuringARemoveStopsItAndLeavesTheItemsNotReached() {
        val (a, b, c) = listOf(put(bytesOf(100, 20)), put(bytesOf(100, 21)), put(bytesOf(100, 22)))
        assertThrows(VaultLockedException::class.java) {
            store.remove(listOf(a.uuid, b.uuid, c.uuid)) { if (it == b.uuid) store.close() } // the vault locks before the second
        }
        assertFalse(store.hasMeta(a.uuid))
        assertTrue(store.hasMeta(b.uuid))
        assertTrue(store.hasMeta(c.uuid))
        assertTrue(store.mediaFile(b.uuid).isFile)
    }

    @Test
    fun theNextLoadClearsWhatAnInterruptedRemoveLeftAndKeepsTheRest() {
        val (a, b) = listOf(put(bytesOf(100, 23)), put(bytesOf(100, 24)))
        assertThrows(VaultLockedException::class.java) { store.remove(listOf(a.uuid, b.uuid)) { if (it == b.uuid) store.close() } }
        val reopened = VaultStore(dir, "vault-1", keys, env.durability)
        val report = reopened.load()
        assertEquals(listOf(b.uuid), reopened.items.value.map { it.uuid }) // the stale index does not bring the first back
        assertTrue(report.removedLeftovers >= 1)
        assertTrue(dir.listFiles()!!.none { it.name.startsWith(a.uuid) })
        assertTrue(reopened.verify(b.uuid))
    }

    @Test
    fun aStaleIndexOnAFullDiskStillLoadsTheItems() {
        val (a, b) = listOf(put(bytesOf(100, 25)), put(bytesOf(100, 26)))
        File(dir, VaultStore.INDEX).delete() // the cache is gone: load must rebuild it
        env.durability.failSync = { true } // and the disk cannot take the rebuilt one
        val reopened = VaultStore(dir, "vault-1", keys, env.durability)
        val report = reopened.load()
        env.durability.failSync = null
        assertEquals(setOf(a.uuid, b.uuid), reopened.items.value.map { it.uuid }.toSet())
        assertTrue(report.rebuiltIndex)
        assertTrue(reopened.verify(a.uuid))
        VaultStore(dir, "vault-1", keys, env.durability).load() // room again: the next load writes it
        assertTrue(File(dir, VaultStore.INDEX).isFile)
    }

    @Test
    fun deletingOnAFullDiskStillRemovesTheItemsAndTheNextLoadFixesTheIndex() {
        val (a, b) = listOf(put(bytesOf(100, 27)), put(bytesOf(100, 28)))
        env.durability.failSync = { true }
        store.remove(listOf(a.uuid)) // freeing space is what the person is doing: no crash
        env.durability.failSync = null
        assertEquals(listOf(b.uuid), store.items.value.map { it.uuid })
        assertTrue(dir.listFiles()!!.none { it.name.startsWith(a.uuid) })
        val reopened = VaultStore(dir, "vault-1", keys, env.durability)
        reopened.load()
        assertEquals(listOf(b.uuid), reopened.items.value.map { it.uuid }) // the stale index does not bring it back
    }

    @Test
    fun anItemThatCouldNotBeShownIsDamagedOnlyWhenItsFileFailsTheCheck() {
        // The viewer failed to draw it (memory, a format, the player): the stored file is whole, so it is not damaged.
        val intact = put(bytesOf(300_000, 21))
        assertEquals(ViewFailure.CANNOT_SHOW, store.whyNotShown(intact.uuid))
        val broken = put(bytesOf(300_000, 22))
        store.mediaFile(broken.uuid).flipByte(150_000, 0x01)
        assertEquals(ViewFailure.DAMAGED, store.whyNotShown(broken.uuid))
        val missing = put(bytesOf(100, 23))
        assertTrue(store.mediaFile(missing.uuid).delete())
        assertEquals(ViewFailure.DAMAGED, store.whyNotShown(missing.uuid))
    }

    @Test
    fun anItemIsNeverCalledDamagedWhenTheCheckCouldNotRun() {
        val a = put(bytesOf(100, 24))
        // Not an item of this vault (removed meanwhile): nothing to judge.
        assertEquals(ViewFailure.CANNOT_SHOW, store.whyNotShown(VaultStore.newUuid()))
        // Locked: the keys are gone, so a failed read says nothing about the file.
        store.close()
        assertEquals(ViewFailure.CANNOT_SHOW, store.whyNotShown(a.uuid))
    }

    @Test
    fun aClosedStoreRefusesEverything() {
        val a = put(bytesOf(100, 17))
        store.close()
        assertFalse(store.isOpen)
        assertTrue(store.items.value.isEmpty())
        assertThrows(VaultLockedException::class.java) { store.openMedia(a.uuid) }
        assertThrows(VaultLockedException::class.java) { store.readThumb(a.uuid) }
    }

    @Test
    fun nothingOnDiskIsPlainText() {
        val marker = "PLAINTEXT-MARKER-0123456789".toByteArray()
        put(marker + bytesOf(5_000, 18), name = "holiday-secret.jpg", thumb = marker)
        for (f in dir.listFiles()!!) {
            assertFalse(f.name, f.containsBytes(marker))
            assertFalse(f.name, f.containsBytes("holiday-secret".toByteArray()))
            assertFalse(f.name, f.containsBytes("Camera".toByteArray()))
        }
    }

    @Test
    fun aStoppedWriteLeavesNoFile() {
        val uuid = VaultStore.newUuid()
        assertThrows(StoppedException::class.java) {
            store.writeMedia(uuid, ByteArrayInputStream(bytesOf(1_000_000, 19)), shouldStop = { true })
        }
        assertTrue(dir.listFiles()!!.none { it.name.startsWith(uuid) })
    }
}
