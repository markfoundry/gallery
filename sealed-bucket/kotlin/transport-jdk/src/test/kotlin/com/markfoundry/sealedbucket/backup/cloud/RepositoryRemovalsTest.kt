package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The writer of deletions as a host's repository makes it: the requests that wait and the purge's records are kept **for each place**, so using another
 * place never takes them, and a Forget of a place takes its own and no other's.
 */
class RepositoryRemovalsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val keep by lazy { tmp.newFolder() }
    private val wrap = FakeDeviceWrap()
    private val consent = BucketConsent { _, _ -> true }
    private val here by lazy { Destination("127.0.0.1", rig.server.bucket, rig.prefix, rig.server.region) }
    private val there by lazy { Destination("127.0.0.1", rig.server.bucket, "elsewhere/", rig.server.region) }
    private var place: Destination? = null
    private val opened = ArrayList<Repository.RemovalsOpen.Ready>()

    @After
    fun stop() {
        opened.forEach { it.close() }
        rig.close()
    }

    private fun doors() = BucketDoors { to, access -> BucketGateway(LoopbackNet.bucketPolicy(to.host, to.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region) }

    private fun repository() = Repository(Host(keep, tmp.newFolder(), wrap, doors(), consent)) { place }

    /** The place in use is [to], with the same key (the secrets are kept for one place at a time). */
    private fun use(to: Destination) {
        place = to
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, rig.master, to.targetId)
    }

    private fun removals(): Removals = (repository().removals(MemoryLedger()) as Repository.RemovalsOpen.Ready).also { opened += it }.removals

    private fun waiting() = removals().pending().flatMap { row -> row.items.map { it.id } }

    private val one = "1a".repeat(32)
    private val two = "2b".repeat(32)

    @Test
    fun usingAnotherPlaceAndComingBackKeepsWhatWaitedForTheFirst() {
        use(here)
        assertTrue(removals().request(listOf(one), RemovalMode.Delete(30)) is Asked.Queued)
        // Another place is used for a while, with requests of its own, and nothing was forgotten in between.
        use(there)
        assertEquals("a request never follows a change of place", emptyList<String>(), waiting())
        assertTrue(removals().request(listOf(two), RemovalMode.Delete(7)) is Asked.Queued)
        assertEquals(listOf(two), waiting())
        use(here)
        assertEquals("the first place's request is still there", listOf(one), waiting())
        use(there)
        assertEquals(listOf(two), waiting())
    }

    @Test
    fun aForgetTakesTheRequestsAndTheRecordsOfItsPlaceAndNoOthers() {
        use(there)
        assertTrue(removals().request(listOf(two), RemovalMode.Delete(7)) is Asked.Queued)
        use(here)
        assertTrue(removals().request(listOf(one), RemovalMode.Delete(30)) is Asked.Queued)
        fun kept() = keep.listFiles()!!.map { it.name }.filter { it.startsWith("cloud-remov") }
        assertEquals("a queue for each place: ${kept()}", 2, kept().size)
        repository().forgetLocal(FakeRestorePhone())
        // The same place set up again with the same key: nothing of the old queue comes back.
        use(here)
        assertEquals(emptyList<String>(), waiting())
        assertEquals("only the other place's file is left", 1, kept().size)
        use(there)
        assertEquals("and the other place's request is still its own", listOf(two), waiting())
    }
}
