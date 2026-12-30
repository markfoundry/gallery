package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.backup.FakeDocumentProvider
import com.markfoundry.gallery.backup.SafBackupTarget
import com.markfoundry.sealedbucket.backup.BackupTarget
import com.markfoundry.sealedbucket.backup.TargetEntry
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The drive's side of a check over the real [SafBackupTarget] and a fake provider: strict where the backup is lenient (a failed
 * listing is never "there", an unknown size is decided by the read), and every read from a fresh listing.
 */
class DriveCopyReaderTest {
    private val provider = FakeDocumentProvider()
    private val tree = FakeCopies.TREE
    private val dropped = mutableListOf<InputStream>()

    private fun reader() = DriveCopyReader(SafBackupTarget(provider, tree, "root") { null }, FakeCopies.DEST, provider::reachable) { dropped += it }

    private val bytes = FakeLibrary.bytesOf(1)
    private val path = "2025/11/IMG_1.jpg"

    private fun put(b: ByteArray = bytes) = provider.put("Photos backup/$path", b)

    @Test
    fun theWholeCopyIsReadThroughAFreshListingAndItsCacheIsDropped() {
        put()
        val r = reader().read(path, bytes.size.toLong()) { false } as CopyRead.Read
        assertEquals(Fingerprint.of(bytes.inputStream()), r.print)
        assertEquals("IMG_1.jpg", r.name)
        assertEquals(1, dropped.size)
    }

    @Test
    fun aCopyReplacedSinceTheLastListingIsReadAsItIsNow() {
        val node = put()
        val reader = reader()
        assertTrue(reader.read(path, bytes.size.toLong()) { false } is CopyRead.Read)
        // Someone deleted the copy on a computer and put another file of the same name and size there: a new document id.
        provider.delete(node.id)
        val other = bytes.copyOf().also { it[0] = 9 }
        put(other)
        val r = reader.read(path, bytes.size.toLong()) { false } as CopyRead.Read
        assertEquals(Fingerprint.of(other.inputStream()), r.print)
    }

    @Test
    fun missingAFolderInItsPlaceOrAnotherSizeAreToldApart() {
        assertEquals(CopyRead.Missing, reader().read(path, 3000) { false })
        provider.put("Photos backup/$path/") // a folder with the photo's name
        assertEquals(CopyRead.Missing, reader().read(path, 3000) { false })
        val p2 = "2025/12/IMG_2.jpg"
        provider.put("Photos backup/$p2", ByteArray(10))
        assertEquals(CopyRead.OtherSize(10), reader().read(p2, 3000) { false })
        assertEquals(CopyRead.Missing, reader().read("../IMG_1.jpg", 3000) { false })
    }

    @Test
    fun aSizeTheDriveDoesNotGiveIsDecidedByTheRead() {
        put(bytes.copyOf(1200))
        provider.sizeUnknown = true
        val r = reader().read(path, bytes.size.toLong()) { false } as CopyRead.Read
        assertEquals(1200, r.print.size)
    }

    @Test
    fun aDriveThatIsGoneEndsTheCheckAndAFailedOpenIsNotChecked() {
        put()
        provider.openReadOfPhotosThrows = IllegalStateException("odd provider")
        assertEquals(CopyRead.NotChecked, reader().read(path, bytes.size.toLong()) { false })
        provider.openReadOfPhotosThrows = null
        provider.online = false
        try {
            reader().read(path, bytes.size.toLong()) { false }
            fail("a drive that is gone must end the check")
        } catch (e: TargetUnavailable) {
            // expected
        }
        try {
            reader().prepare()
            fail("prepare must say the drive is gone")
        } catch (e: TargetUnavailable) {
            // expected
        }
        // Listed a moment ago, then the open fails because the drive went away: the check ends, the copy is not "not checked".
        provider.online = true
        provider.openReadOfPhotosThrows = IllegalStateException("unplugged")
        val unplugged = DriveCopyReader(SafBackupTarget(provider, tree, "root") { null }, FakeCopies.DEST, reachable = { false })
        try {
            unplugged.read(path, bytes.size.toLong()) { false }
            fail("an open that fails on a drive that went away must end the check")
        } catch (e: TargetUnavailable) {
            // expected
        }
    }

    @Test
    fun aStopMidReadIsAStop() {
        put()
        assertEquals(CopyRead.Stopped, reader().read(path, bytes.size.toLong()) { true })
    }

    @Test
    fun aNameIsFoundWhateverItsCaseOnlyWhenItIsTheOnlyOne() {
        provider.put("Photos backup/2025/11/img_1.JPG", bytes)
        assertEquals("img_1.JPG", (reader().read(path, bytes.size.toLong()) { false } as CopyRead.Read).name)
        provider.put("Photos backup/2025/11/IMG_1.JPG", bytes)
        assertEquals(CopyRead.Missing, reader().read(path, bytes.size.toLong()) { false })
    }

    @Test
    fun theQuickLookListsEachFolderOnceAndBelievesNoUnknownSize() {
        put()
        provider.put("Photos backup/2025/11/IMG_2.jpg", ByteArray(5))
        val calls = provider.childrenCalls
        val looks = reader().look(mapOf(path to bytes.size.toLong(), "2025/11/IMG_2.jpg" to 9, "2025/11/IMG_3.jpg" to 1))
        assertEquals(CopyLook.THERE, looks[path])
        assertEquals(CopyLook.OTHER_SIZE, looks["2025/11/IMG_2.jpg"])
        assertEquals(CopyLook.MISSING, looks["2025/11/IMG_3.jpg"])
        assertTrue("one listing per folder (and the folders above it once)", provider.childrenCalls - calls <= 4)
        provider.sizeUnknown = true
        assertEquals(CopyLook.NOT_CHECKED, reader().look(mapOf(path to bytes.size.toLong()))[path])
        provider.online = false
        try {
            reader().look(mapOf(path to 1L))
            fail("a drive that is gone must say so")
        } catch (e: TargetUnavailable) {
            // expected
        }
    }

    @Test
    fun aListingThatFailsWhileTheDriveAnswersIsNeverThere() {
        put()
        val inner = SafBackupTarget(provider, tree, "root") { null }
        val failing = object : BackupTarget by inner {
            override fun list(dir: List<String>): List<TargetEntry> = throw IOException("the provider failed this folder")
        }
        val reader = DriveCopyReader(failing, FakeCopies.DEST, provider::reachable)
        assertEquals(CopyRead.NotChecked, reader.read(path, bytes.size.toLong()) { false })
        assertEquals(CopyLook.NOT_CHECKED, reader.look(mapOf(path to bytes.size.toLong()))[path])
    }
}
