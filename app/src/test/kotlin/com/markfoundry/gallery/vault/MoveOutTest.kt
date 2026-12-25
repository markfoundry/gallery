package com.markfoundry.gallery.vault

import com.markfoundry.gallery.vault.android.requirePublished
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MoveOutTest {
    private val env = TestEnv()

    @After
    fun tearDown() = env.cleanup()

    private class FakeWriter : LibraryWriter {
        val published = LinkedHashMap<String, ByteArray>()
        val discarded = ArrayList<String>()
        var corruptReadBack = false
        var failBegin = false
        var failPublish = false

        override fun begin(item: VaultItem): LibraryWrite {
            if (failBegin) throw IOException("no space")
            val buf = ByteArrayOutputStream()
            return object : LibraryWrite {
                override fun open(): OutputStream = buf
                override fun readBack(): InputStream {
                    val b = buf.toByteArray()
                    if (corruptReadBack && b.isNotEmpty()) b[0] = (b[0].toInt() xor 1).toByte()
                    return ByteArrayInputStream(b)
                }
                override fun publish() {
                    if (failPublish) throw NotPublishedException(item.name)
                    published[item.name] = buf.toByteArray()
                }
                override fun discard() {
                    discarded += item.name
                }
            }
        }
    }

    private fun filled(): Pair<Vault, FakeLibrary> {
        val (vault, _) = env.created()
        val lib = FakeLibrary()
        runBlocking { vault.importer(lib, lib) { Long.MAX_VALUE }.start(listOf(lib.add(1, bytesOf(1_200_000, 1)), lib.add(2, bytesOf(10, 2)))) }
        return vault to lib
    }

    @Test
    fun itemsGoBackToTheLibraryVerifiedAndLeaveTheVault() {
        val (vault, lib) = filled()
        val w = FakeWriter()
        val r = moveOut(vault.store!!, vault.store!!.items.value, w)
        assertEquals(MoveOutResult(2, emptyList()), r)
        assertArrayEquals(lib.files.getValue(1), w.published.getValue("IMG_1.jpg"))
        assertTrue(vault.store!!.items.value.isEmpty())
        assertTrue(vault.dir.list()!!.none { it.endsWith(".meta") })
    }

    @Test
    fun aLockMidWayStopsWithoutThrowingAndLosesNothing() {
        val (vault, lib) = filled()
        val store = vault.store!!
        val items = store.items.value
        val w = object : LibraryWriter {
            val inner = FakeWriter()
            override fun begin(item: VaultItem): LibraryWrite {
                val write = inner.begin(item)
                return object : LibraryWrite by write {
                    override fun publish() {
                        write.publish()
                        vault.lock() // the vault locks between publishing the copy and removing the vault item
                    }
                }
            }
        }
        val r = moveOut(store, items, w)
        assertTrue(r.stopped)
        assertEquals(1, w.inner.published.size) // the second item was not started
        assertEquals(UnlockResult.Opened, vault.unlockWithPin("135790"))
        // The published item is in the library, and in the vault too unless it counts as moved: never in neither.
        assertEquals(items.size - r.moved, vault.store!!.items.value.size)
        assertTrue(lib.files.isNotEmpty())
    }

    @Test
    fun exportingACopyWritesTheSameVerifiedBytesAndKeepsTheVaultItem() {
        val (vault, lib) = filled()
        val w = FakeWriter()
        val before = vault.store!!.items.value
        val r = moveOut(vault.store!!, before, w, keepInVault = true)
        assertEquals(MoveOutResult(2, emptyList()), r)
        assertArrayEquals(lib.files.getValue(1), w.published.getValue("IMG_1.jpg"))
        assertEquals(before, vault.store!!.items.value)
        for (item in before) assertTrue(vault.store!!.verify(item.uuid))
    }

    @Test
    fun aCopyThatDoesNotReadBackStaysInTheVault() {
        val (vault, _) = filled()
        val w = FakeWriter().apply { corruptReadBack = true }
        val r = moveOut(vault.store!!, vault.store!!.items.value, w)
        assertEquals(0, r.moved)
        assertEquals(2, r.failed.size)
        assertEquals(2, w.discarded.size)
        assertTrue(w.published.isEmpty())
        assertEquals(2, vault.store!!.items.value.size)
    }

    @Test
    fun aCopyThatNeverBecameVisibleStaysInTheVault() {
        // MediaStore changed no row when the copy was published (row gone, access lost): the vault copy is the only one.
        val (vault, _) = filled()
        val before = vault.store!!.items.value
        val w = FakeWriter().apply { failPublish = true }
        val r = moveOut(vault.store!!, before, w)
        assertEquals(MoveOutResult(0, before.map { it.name }), r)
        assertEquals(2, w.discarded.size)
        assertTrue(w.published.isEmpty())
        assertEquals(before, vault.store!!.items.value)
        for (item in before) assertTrue(vault.store!!.verify(item.uuid))
    }

    @Test
    fun theLibraryWriterRefusesAPublishThatShowedNothing() {
        // MediaStoreWriter.publish: zero rows or a throw from the IS_PENDING update must throw, so moveOut keeps the copy.
        for (update in listOf({ 0 }, { throw SecurityException("access lost") })) {
            try {
                requirePublished("IMG_1.jpg", update)
                fail("expected NotPublishedException")
            } catch (_: NotPublishedException) {
            }
        }
        requirePublished("IMG_1.jpg") { 1 }
    }

    @Test
    fun aWriterThatCannotStartKeepsEverything() {
        val (vault, _) = filled()
        val r = moveOut(vault.store!!, vault.store!!.items.value, FakeWriter().apply { failBegin = true })
        assertEquals(2, r.failed.size)
        assertEquals(2, vault.store!!.items.value.size)
    }

    @Test
    fun restoredItemsGoWhereMediaStoreAcceptsThem() {
        val photo = VaultItem("u", "a.jpg", "image/jpeg", false, 1, "s", 0, 0, 0, 0, "Camera", "DCIM/Camera/", false, 0, false)
        assertEquals("DCIM/Camera/", restorePath(photo))
        assertEquals("Pictures/Screenshots/", restorePath(photo.copy(relativePath = "Pictures/Screenshots")))
        assertEquals("Pictures/Restored/", restorePath(photo.copy(relativePath = "Download/")))
        assertEquals("Pictures/Restored/", restorePath(photo.copy(relativePath = "")))
        assertEquals("Movies/Restored/", restorePath(photo.copy(isVideo = true, relativePath = "Download/")))
        assertEquals("Movies/", restorePath(photo.copy(isVideo = true, relativePath = "Movies/")))
    }
}
