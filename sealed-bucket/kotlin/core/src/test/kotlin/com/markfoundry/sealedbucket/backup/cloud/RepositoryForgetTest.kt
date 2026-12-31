package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.sealedbucket.backup.cloud.restore.Step
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Stop using and a new destination, as a host gets them from its repository: the keys go on their own, and what else the device keeps for the
 * destination goes in the design's order (the saved list, the restore's queue with its hidden rows first, the caches, the links and the share
 * site, then the journal and the state), under the names a phone already holds, with no key read and nothing else of the host's touched.
 */
class RepositoryForgetTest {
    @get:Rule val tmp = TemporaryFolder()

    private val keep by lazy { tmp.newFolder("keep") }
    private val cache by lazy { tmp.newFolder("cache") }
    private val wrap = FakeDeviceWrap()
    private val log = RecordingLog()
    private val place = Destination("s3.example.com", "b", "phone/", "r1")
    private val loads = ArrayList<Pair<ByteArray, CloudCode>>()

    private fun repository() = CoreKit.watchedRepository(Host(keep, cache, wrap, { _, _ -> null }, { _, _ -> true }, log), { place }, loads)

    private fun put(dir: File, name: String): File = File(dir, name).apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(3) { 7 })
    }

    private fun saveSecrets() = CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save("id", "k", CloudCode.generate(), ByteArray(32) { 1 }, place.targetId)

    /** A queue whose items name [uris], the files a restore made and has not published yet. */
    private fun queue(uris: List<String>) {
        val q = RestoreQueueFile(File(keep, "cloud-restore.json"), "s".repeat(32))
        val data = checkNotNull(q.begin(uris.indices.map { "%064x".format(it + 1) to 10L }, allowMetered = false))
        // One save an item, as a run makes them: each row is named only in the queue's log.
        var now = data
        for (i in uris.indices) {
            now = now.copy(items = now.items.mapIndexed { n, item -> if (n == i) item.copy(step = Step.WRITING, uri = uris[i]) else item })
            q.save(now)
        }
        check(uris.isEmpty() || File(keep, "cloud-restore.json.log").isFile)
    }

    /** The phone port, noting at each delete what was still there: the queue, the saved list and the journal. */
    private class Phone(val keep: File) : FakeRestorePhone() {
        val deleted = ArrayList<String>()
        val seen = ArrayList<List<Boolean>>()

        override fun delete(uri: String) {
            deleted += uri
            seen += listOf(File(keep, "cloud-restore.json").isFile, File(keep, "cloud-library").exists(), File(keep, "cloud-index.journal").isFile)
            super.delete(uri)
        }
    }

    private val keepNames = listOf(
        "cloud-library/seg-1", "cloud-restore.json", "cloud-restore.json.log", "cloud-shares.json", "cloud-shares.json.tmp", "share-site.bin", "share-site.bin.tmp",
        "cloud-index.journal", "cloud-state.json", "cloud-state.json.tmp",
    )
    private val cacheNames = listOf("cloud-thumbs/s/" + "a".repeat(64), "cloud-open/" + "b".repeat(32) + "/0", "cloud-media/s/x")

    @Test
    fun forgetLocalTakesWhatTheDeviceKeepsForTheDestinationInTheDesignsOrderAndLeavesTheKeysAndTheHostsOwn() {
        saveSecrets()
        for (n in keepNames - "cloud-restore.json" - "cloud-restore.json.log") put(keep, n)
        queue(listOf("content://media/1", "content://media/2"))
        for (n in cacheNames) put(cache, n)
        val mine = listOf(put(keep, "vault/keys.json"), put(cache, "share/x.jpg"))
        val phone = Phone(keep)
        loads.clear()
        repository().forgetLocal(phone)
        assertEquals(emptyList<String>(), keepNames.filter { File(keep, it).exists() })
        assertEquals("the folders go too", emptyList<String>(), listOf("cloud-library", "cloud-thumbs", "cloud-open", "cloud-media").filter { File(keep, it).exists() || File(cache, it).exists() })
        assertEquals(listOf("content://media/1", "content://media/2"), phone.deleted)
        assertEquals("each hidden row goes with the queue still there, after the saved list and before the journal", List(2) { listOf(true, false, true) }, phone.seen)
        assertTrue("the keys stay", File(keep, "cloud-secrets.bin").isFile)
        assertTrue("and the host's own files", mine.all { it.isFile })
        assertTrue("no key is read", loads.isEmpty())
        assertTrue(log.lines.toString(), log.lines.isEmpty())
    }

    @Test
    fun forgetLocalTakesTheRemovalFilesOfItsPlaceAndWithNoPlaceThoseOfEveryPlace() {
        val other = Destination("s3.example.com", "b", "tablet/", "r1")
        fun names(to: Destination) = listOf(RepoFiles.removalQueue(to.targetId), RepoFiles.removalRecords(to.targetId)).flatMap { listOf(it, "$it.tmp") }
        assertEquals("a place has files of its own", emptySet<String>(), names(place).toSet() intersect names(other).toSet())
        for (n in names(place) + names(other)) put(keep, n)
        loads.clear()
        repository().forgetLocal(Phone(keep))
        assertEquals("this place's queue and records go", emptyList<String>(), names(place).filter { File(keep, it).exists() })
        assertEquals("another place's stay", names(other), names(other).filter { File(keep, it).exists() })
        assertTrue("no key is read", loads.isEmpty())
        // No place in use (the choices were reset first): nothing that could be applied later is left, whatever place it was for.
        for (n in names(place) + listOf("cloud-removals.json", "cloud-removed.json")) put(keep, n)
        val mine = put(keep, "cloud-removals-notes.txt")
        CoreKit.watchedRepository(Host(keep, cache, wrap, { _, _ -> null }, { _, _ -> true }, log), { null }, loads).forgetLocal(Phone(keep))
        assertEquals(emptyList<String>(), keep.list()!!.filter { it.startsWith("cloud-remov") && it != mine.name })
        assertTrue("a file that is not the writer's is left alone", mine.isFile)
        assertTrue(log.lines.toString(), log.lines.isEmpty())
    }

    @Test
    fun aQueueFileThatStaysIsLoggedAndTheRestGoesAllTheSame() {
        put(keep, "cloud-restore.json/stuck")
        for (n in listOf("cloud-library/seg-1", "cloud-shares.json", "cloud-index.journal", "cloud-state.json")) put(keep, n)
        for (n in cacheNames) put(cache, n)
        repository().forgetLocal(Phone(keep))
        assertTrue(File(keep, "cloud-restore.json").isDirectory)
        assertEquals(listOf("forgetLocal: the restore queue could not be removed, IOException"), log.lines)
        assertEquals(emptyList<String>(), (listOf("cloud-library", "cloud-shares.json", "cloud-index.journal", "cloud-state.json").filter { File(keep, it).exists() }) + cacheNames.filter { File(cache, it).exists() })
    }

    @Test
    fun forgetKeysTakesTheSecretsOnlyAndTheDeviceKeyStays() {
        saveSecrets()
        put(keep, "cloud-secrets.bin.tmp")
        val others = (keepNames - "cloud-restore.json").map { put(keep, it) }
        assertEquals(null, repository().cannotStart())
        repository().forgetKeys()
        assertEquals(emptyList<String>(), listOf("cloud-secrets.bin", "cloud-secrets.bin.tmp").filter { File(keep, it).exists() })
        assertTrue("nothing else goes", others.all { it.isFile })
        assertEquals(CloudWhy.NO_SECRETS, repository().cannotStart())
        val ad = "test".toByteArray()
        assertArrayEquals("the device key still seals and opens", byteArrayOf(1, 2), wrap.open(wrap.seal(byteArrayOf(1, 2), ad), ad))
    }
}
