package com.markfoundry.gallery.ml

import java.io.File
import java.nio.file.Files
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FaceStoreTest {
    @Test
    fun sealOpensOnlyWithTheSameRowName() {
        val c = testCipher()
        val sealed = c.seal("Asha".toByteArray(), "person/1/name")
        assertEquals("Asha", String(c.open(sealed, "person/1/name")))
        assertEquals(4 + FaceCipher.OVERHEAD, sealed.size)
        try {
            c.open(sealed, "person/2/name")
            fail("a blob moved to another row must not open")
        } catch (_: AEADBadTagException) {
        }
    }

    @Test
    fun tamperingIsDetected() {
        val c = testCipher()
        val sealed = c.seal(ByteArray(256) { it.toByte() }, "face/1/template")
        sealed[40] = (sealed[40].toInt() xor 1).toByte()
        try {
            c.open(sealed, "face/1/template")
            fail("tampered blob must not open")
        } catch (_: AEADBadTagException) {
        }
    }

    @Test
    fun everySealUsesAFreshIv() {
        val c = testCipher()
        val a = c.seal(ByteArray(16), "x")
        val b = c.seal(ByteArray(16), "x")
        assertFalse(a.copyOf(12).contentEquals(b.copyOf(12)))
        assertFalse(a.contentEquals(b))
    }

    @Test
    fun dataKeyIsStoredWrappedAndDestroyedWithItsKeystoreKey() {
        val dir = Files.createTempDirectory("facekey").toFile()
        try {
            val wrapper = FakeKeyWrapper()
            val file = File(dir, "face.key")
            val keys = DataKeyFile(file, wrapper)
            val k1 = keys.loadOrCreate()
            assertEquals(32, k1.size)
            assertTrue(file.isFile)
            // The file holds the wrapped key, never the key itself.
            assertFalse(file.readBytes().toList().windowed(32).any { it == k1.toList() })
            assertArrayEquals(k1, DataKeyFile(file, wrapper).loadOrCreate())
            assertEquals(1, wrapper.wraps)
            keys.destroy()
            assertFalse(file.exists())
            assertTrue(wrapper.destroyed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aLostKeystoreKeyCannotOpenTheOldDataKey() {
        val dir = Files.createTempDirectory("facekey").toFile()
        try {
            val file = File(dir, "face.key")
            DataKeyFile(file, FakeKeyWrapper()).loadOrCreate()
            try {
                DataKeyFile(file, FakeKeyWrapper().also { it.destroy() }).loadOrCreate()
                fail("expected failure")
            } catch (_: Exception) {
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun storeWithFaces(tables: InMemoryFaceTables, cipher: FaceCipher): Clusterer {
        val s = Synth(5)
        val id = s.unit()
        val c = Clusterer()
        for (p in 1L..4L) c.addPhoto(p, listOf(result(s.face(id))))
        c.rename(c.allPersons().first().id, "Asha")
        FaceStore(tables, cipher).commit(c.drainChanges(), markers = (1L..4L).map { PhotoMarker(it, 7, 1) })
        return c
    }

    @Test
    fun aRoundTripKeepsTheGroupingNamesAndVectors() {
        val tables = InMemoryFaceTables()
        val cipher = testCipher()
        val c = storeWithFaces(tables, cipher)
        val c2 = Clusterer()
        val loaded = FaceStore(tables, cipher).load(c2)
        assertEquals(4, loaded.markers.size)
        assertEquals(0, loaded.unreadableFaces)
        assertEquals(c.allFaces().associate { it.id to it.personId }, c2.allFaces().associate { it.id to it.personId })
        assertEquals("Asha", c2.allPersons().single().name)
        for (f in c.allFaces()) {
            val back = c2.face(f.id)!!.embedding
            assertEquals(1f, Vec.dot(f.embedding, back), 1e-4f)
        }
    }

    @Test
    fun rowsHoldNoPlainVectorsOrNames() {
        val tables = InMemoryFaceTables()
        val c = storeWithFaces(tables, testCipher())
        for (row in tables.faces.values) {
            assertEquals(256 + FaceCipher.OVERHEAD, row.template.size)
            assertFalse(row.template.copyOfRange(12, 12 + 256).contentEquals(Float16.encode(c.face(row.id)!!.embedding)))
        }
        val name = tables.persons.values.single().name!!
        assertFalse(String(name, Charsets.ISO_8859_1).contains("Asha"))
    }

    @Test
    fun aBlobCopiedOntoAnotherFaceIsDroppedAndItsPhotoRescanned() {
        val tables = InMemoryFaceTables()
        val cipher = testCipher()
        storeWithFaces(tables, cipher)
        val (a, b) = tables.faces.values.take(2)
        tables.faces[b.id] = FaceRow(b.id, b.photoId, b.box, b.score, b.yaw, b.personId, b.userAssigned, b.confidence, a.template)
        val c2 = Clusterer()
        val loaded = FaceStore(tables, cipher).load(c2)
        assertEquals(1, loaded.unreadableFaces)
        assertNull(c2.face(b.id))
        assertFalse(b.photoId in loaded.markers)
        assertFalse(b.id in tables.faces)
    }

    @Test
    fun aFailedCommitLeavesTheOldRows() {
        val tables = InMemoryFaceTables()
        val cipher = testCipher()
        val c = storeWithFaces(tables, cipher)
        val before = tables.faces.keys.toSet()
        c.forgetPhotos(listOf(1L, 2L))
        tables.failNextTransaction = true
        try {
            FaceStore(tables, cipher).commit(c.drainChanges(), forgottenPhotos = listOf(1L, 2L))
            fail("expected failure")
        } catch (_: IllegalStateException) {
        }
        assertEquals(before, tables.faces.keys)
        assertEquals(4, tables.photos.size)
    }

    @Test
    fun deletingPhotosDeletesTheirFacesAndMarkers() {
        val tables = InMemoryFaceTables()
        val cipher = testCipher()
        val c = storeWithFaces(tables, cipher)
        c.forgetPhotos(listOf(3L))
        FaceStore(tables, cipher).commit(c.drainChanges(), forgottenPhotos = listOf(3L))
        assertTrue(tables.faces.values.none { it.photoId == 3L })
        assertFalse(3L in tables.photos)
        assertEquals(3, tables.faces.size)
    }

    @Test
    fun modelFingerprintIsKept() {
        val tables = InMemoryFaceTables()
        val store = FaceStore(tables, testCipher())
        assertNull(store.modelFingerprint)
        store.modelFingerprint = "abc"
        assertEquals("abc", FaceStore(tables, testCipher()).modelFingerprint)
        assertNotEquals("def", store.modelFingerprint)
    }
}
