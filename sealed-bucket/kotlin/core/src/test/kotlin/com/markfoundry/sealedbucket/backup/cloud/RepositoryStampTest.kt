package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The stamp names the records a phone already holds for its key and place: a new build must find them under the same string. */
class RepositoryStampTest {
    @get:Rule val tmp = TemporaryFolder()

    private val wrap = FakeDeviceWrap()
    private val place = Destination("s3.example.com", "b", "phone/", "us-west-004")
    private val keep by lazy { tmp.newFolder() }
    private val loads = ArrayList<Pair<ByteArray, CloudCode>>()
    @Volatile private var allowed = true

    private fun host() = Host(keep, tmp.newFolder(), wrap, { _, _ -> null }, { _, _ -> allowed })

    private fun repository() = CoreKit.watchedRepository(host(), { place }, loads)

    private fun save(master: ByteArray = ByteArray(32) { (it + 1).toByte() }, targetId: String = "cloud:s3.example.com/b/phone/") =
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save("id", "k", CloudCode.generate(), master, targetId)

    private fun assertWiped() {
        assertTrue("something was loaded", loads.isNotEmpty())
        for ((master, code) in loads) assertTrue(master.all { it == 0.toByte() } && CoreKit.codeBytes(code).all { it == 0.toByte() })
    }

    @Test
    fun theStampOfAFixedKeyAndPlaceIsTheStringTheTrunkMade() {
        save()
        // The public constructor reads the file a phone holds now.
        assertEquals(MADE_BY_THE_TRUNK, Repository(host(), { place }).stamp())
        assertEquals(MADE_BY_THE_TRUNK, repository().stamp())
        assertWiped()
    }

    @Test
    fun noStampWhenNothingCouldStart() {
        assertNull("no secrets", repository().stamp())
        save(targetId = "cloud:s3.example.com/b/")
        assertNull("kept for another place", repository().stamp())
        save(master = ByteArray(32))
        assertNull("a master key of zeros", repository().stamp())
        save()
        allowed = false
        assertNull("no consent", repository().stamp())
        assertEquals(3, loads.size)
        assertWiped()
    }

    private companion object {
        /** `CloudKeys(bytes 1..32).stamp("cloud:s3.example.com/b/phone/")` on `split/integ` df2affff, before the move. */
        const val MADE_BY_THE_TRUNK = "c0852f9448fcce06da8cd441430aff01"
    }
}
