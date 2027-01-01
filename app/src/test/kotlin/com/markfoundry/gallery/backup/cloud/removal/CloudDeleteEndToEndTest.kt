@file:OptIn(SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud.removal

import com.markfoundry.gallery.ui.cloudlib.DeleteCardPage
import com.markfoundry.gallery.ui.cloudlib.DeleteText
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CloudState
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.FakeDeviceWrap
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.RemovalEnd
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.Tombstone
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.BucketPolicy
import java.io.File
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Delete from cloud from end to end on the JVM, through the app's own two entry points and the package's **real writer** (the Rust engine, through its library) against a fake cloud on
 * loopback: what a confirm sheet saves ([DeleteRequests]), what the work does with it ([CloudDeleteRun], as the worker calls it: no look for
 * items to erase before the cloud held a delete), what the card then reads, the card's Cancel, a put back, and Stop using while a run is going.
 */
class CloudDeleteEndToEndTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder(), host = CloudRig.NAMED).also { it.writeRepo() } }
    private val keep by lazy { tmp.newFolder("keep") }
    private val cache by lazy { tmp.newFolder("cache") }
    private val wrap = FakeDeviceWrap()
    private val consent = BucketConsent { _, _ -> true }
    private val place by lazy { Destination(rig.host, rig.server.bucket, rig.prefix, rig.server.region) }
    private val doors = BucketDoors { to, access -> BucketGateway(checkNotNull(BucketPolicy.forDestination(to.host, to.bucket)), rig.newTransport(), consent, access, to.region) }
    private val ledger = MemoryLedger()
    private val phone = MemoryPhone()
    private val gate = DeleteRunGate()
    private val uk = Locale.UK
    private var asks = 0
    private var n = 0L
    private val ended = ArrayList<String>()
    private val forgot = ArrayList<String>()

    @After
    fun stop() {
        rig.server.onRequest = null
        rig.close()
    }

    private fun repository() = Repository(Host(keep, cache, wrap, doors, consent, transports = rig::newTransport)) { place }

    /** The phone keeps this cloud's key, as after a setup. */
    private fun setUp() {
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, rig.master, place.targetId)
    }

    private val notesFile get() = File(keep, DeleteNotes.FILE_NAME)

    private fun notes() = repository().stamp()?.let { DeleteNotes(notesFile, it) }

    private fun requests() = DeleteRequests(open = { repository().removals(ledger) }, notes = ::notes, gate = gate, saved = { asks++ })

    private fun sawFormat() = CloudState(File(keep, "cloud-state.json"), repository().stamp()).format()

    /** One piece of the worker's work, as `CloudDeleteWorker.run` does it once its network check passed. [atEnd]: told its end before it leaves the gate. */
    private fun work(stop: () -> Boolean = { gate.closing }, atEnd: (RemovalEnd) -> Unit = {}): RemovalEnd? = gate.within({ RemovalEnd.BUSY }) {
        val repository = repository()
        val notes = notes() ?: return@within null
        val settled = DeleteSettled(endRestores = { ended += it }, forgetSaved = { forgot += it })
        CloudDeleteRun.once(repository, ledger, notes, settled, ::sawFormat, System.currentTimeMillis(), stop).also(atEnd)
    }

    private fun card() = CloudDeleteRun.state(repository(), ledger, notes())

    /** [count] photos of 200 bytes backed up to the cloud; their object ids. */
    private fun backup(count: Int): List<String> {
        val made = (1..count).map { phone.add(++n, size = 200) }
        assertEquals(BackupEnd.Complete, BackupEngine(rig.target(), ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { rig.nowMs }.run(made).end)
        return made.map(rig::idOf)
    }

    private fun item(id: String) = DeleteItem(id, 200, isVideo = false, onPhone = true)

    private fun line(id: String): Tombstone? = rig.index().read().view!!.of(id).tombstone

    private fun deleted(id: String) = rig.index().read().view!!.of(id).deleted

    private fun removedPlaces() = ledger.removed(place.targetId).values.map { it.destPath }.toSet()

    private fun writes(from: Int) = rig.server.requests.drop(from).filter { it.method != "GET" && it.method != "HEAD" }.map { "${it.method} ${it.key.take(2)}" }

    @Test
    fun theFirstDeleteEverIsHeldAndSaidSoByARunThatDoesNotLookForItemsToErase() {
        setUp()
        val ids = backup(2)
        val from = rig.server.requests.size
        assertEquals(DeleteAsked.Saved(1), requests().saveDelete(listOf(item(ids[0]))))
        assertEquals("the work is asked for", 1, asks)
        assertEquals("a tap reaches no cloud", from, rig.server.requests.size)
        assertEquals(DeletesState(waitingDeletes = 1, cancellable = 1), card())
        // A second request that names the waiting item is refused whole, and the answer keeps why: how many already wait.
        assertEquals(DeleteAsked.Refused(alreadyAsked = 1), requests().saveDelete(listOf(item(ids[0]), item(ids[1]))))
        assertEquals("1 of these already waits for an earlier request. Nothing was changed.", DeleteText.refused(DeleteAsked.Refused(alreadyAsked = 1), uk))
        assertEquals("nothing of it was saved", DeletesState(waitingDeletes = 1, cancellable = 1), card())
        assertFalse("no delete was ever seen in this cloud: the run does not look for items to erase", CloudDeleteGate.looks(sawFormat(), notes()!!.lookedAtMs(), System.currentTimeMillis()))

        assertEquals(RemovalEnd.DONE, work())
        assertEquals("it took no look", 0L, notes()!!.lookedAtMs())
        assertTrue(deleted(ids[0]))
        assertFalse(deleted(ids[1]))
        val state = card()
        assertEquals("nothing waits", 0, state.waiting)
        // What the card says is what happened: held for the 30 days, and nobody put it back.
        val result = state.result!!
        assertEquals(1, result.held)
        assertEquals(200L, result.heldBytes)
        assertEquals(30, result.holdDays)
        assertEquals("nobody put it back", 0, result.putBackElsewhere)
        assertEquals(0, result.erasing + result.erased)
        assertTrue(DeleteCardPage.of(state, uk)!!.isResult)
        assertEquals("the phone's file is never sent again", setOf("o/${ids[0]}"), removedPlaces())
        assertEquals("a restore that waits for it is told", listOf(ids[0]), ended)
        assertEquals("held: its saved copies stay", emptyList<String>(), forgot)
        assertTrue("nothing is erased", rig.server.objects.containsKey("o/${ids[0]}") && rig.server.objects.containsKey("t/${ids[0]}"))
        assertEquals("the marker, then one segment", listOf("PUT re", "PUT x/"), writes(from))
    }

    @Test
    fun anUndoBeforeTheRunTakesTheRequestBackAndNothingReachesTheCloud() {
        setUp()
        val ids = backup(1)
        assertEquals(DeleteAsked.Saved(1), requests().saveDelete(listOf(item(ids[0]))))
        val from = rig.server.requests.size
        assertEquals(DeleteCancelled(cancelled = 1), requests().cancel())
        assertNull("nothing to say: the card is gone", DeleteText.cancelSaid(DeleteCancelled(cancelled = 1)))
        assertEquals(DeletesState(), card())
        assertEquals(RemovalEnd.DONE, work())
        assertEquals("the run found nothing to do and wrote nothing", emptyList<String>(), writes(from))
        assertFalse(deleted(ids[0]))
        assertEquals(emptySet<String>(), removedPlaces())
        assertNull("no card", DeleteCardPage.of(card(), uk))
    }

    @Test
    fun aPutBackIsAppliedAndTheCardsCancelNeverDropsIt() {
        setUp()
        val ids = backup(2)
        assertEquals(DeleteAsked.Saved(1), requests().saveDelete(listOf(item(ids[0]))))
        assertEquals(RemovalEnd.DONE, work())
        val shown = line(ids[0])!!
        // Put back from the list of deleted items, exactly the line it showed; and another item is asked to be deleted.
        val held = HeldItem(ids[0], shown.atMs, shown.purgeAfterMs, HeldKind.HELD)
        assertEquals(DeleteAsked.Saved(1), requests().savePutBack(listOf(held)))
        assertEquals(DeleteAsked.Saved(1), requests().saveDelete(listOf(item(ids[1]))))
        val both = card()
        assertEquals(1, both.waitingDeletes)
        assertEquals(1, both.waitingPutBacks)
        assertEquals("only the delete can be taken back", 1, both.cancellable)
        assertTrue("and the card says what Cancel leaves alone", DeleteCardPage.of(both, uk)!!.text.endsWith(DeleteText.CANCEL_KEEPS_PUT_BACKS))

        assertEquals("the delete went, the put back stayed", DeleteCancelled(cancelled = 1), requests().cancel())
        val left = card()
        assertEquals(0, left.waitingDeletes)
        assertEquals(1, left.waitingPutBacks)
        assertFalse("a put back has no Cancel on the card", DeleteCardPage.of(left, uk)!!.canCancel)
        assertEquals("a second Cancel takes nothing either", DeleteCancelled(cancelled = 0), requests().cancel())
        assertEquals(1, card().waitingPutBacks)

        assertEquals(RemovalEnd.DONE, work())
        assertFalse("it is back in the cloud library", deleted(ids[0]))
        assertFalse("and the delete that was cancelled never happened", deleted(ids[1]))
        assertEquals(1, card().result!!.putBack)
        assertEquals("the phone's file counts as backed up again", emptySet<String>(), removedPlaces())
    }

    @Test
    fun aCancelAfterARunHasStartedSaysSoAndDoesNotInviteASecondTry() {
        setUp()
        val ids = backup(1)
        assertEquals(DeleteAsked.Saved(1), requests().saveDelete(listOf(item(ids[0]))))
        // The run is held at the request that stores its line: it has taken the item by then.
        val atSegment = CountDownLatch(1)
        val go = CountDownLatch(1)
        rig.server.onRequest = { r ->
            if (r.method == "PUT" && r.key.startsWith("x/")) {
                atSegment.countDown()
                go.await(20, TimeUnit.SECONDS)
            }
        }
        val end = AtomicReference<RemovalEnd?>()
        val run = thread { end.set(work()) }
        try {
            assertTrue(atSegment.await(20, TimeUnit.SECONDS))
            val state = card()
            assertEquals(1, state.waitingDeletes)
            assertEquals("a run has taken it: it is not Cancel's any more", 0, state.cancellable)
            assertFalse(DeleteCardPage.of(state, uk)!!.canCancel)
            // A Cancel tapped a moment before the card changed.
            val answer = requests().cancel()
            assertEquals(DeleteCancelled(cancelled = 0, startedDeletes = 1), answer)
            assertEquals("It already started, so it cannot be taken back. You can put it back after.", DeleteText.cancelSaid(answer))
        } finally {
            go.countDown()
            run.join(30_000)
        }
        assertEquals(RemovalEnd.DONE, end.get())
        assertTrue("and it did go ahead, as the words said", deleted(ids[0]))
        assertEquals(1, card().result!!.held)
    }

    @Test
    fun stopUsingDuringARunWaitsForItToLeaveAndNothingIsMadeAgain() {
        setUp()
        val ids = backup(1)
        assertEquals(DeleteAsked.Saved(1), requests().saveDelete(listOf(item(ids[0]))))
        // The run is held inside its first write to the cloud (the marker), well before its line is stored.
        val atMarker = CountDownLatch(1)
        val go = CountDownLatch(1)
        rig.server.onRequest = { r ->
            if (r.method == "PUT" && r.key == "repo.json") {
                atMarker.countDown()
                go.await(20, TimeUnit.SECONDS)
            }
        }
        val end = AtomicReference<RemovalEnd?>()
        val run = thread { work(atEnd = end::set) }
        assertTrue(atMarker.await(20, TimeUnit.SECONDS))

        // Stop using, in the order of CloudStores.forgetNow: the gate is held (the work is cancelled, the run waited for), then everything goes.
        // The request the run is inside is answered a while after the stop: a forget that did not wait would be done by then.
        val stopped = gate.hold(20_000) { thread { Thread.sleep(400); go.countDown() } }
        try {
            assertTrue("the run left before anything was cleared", stopped)
            assertEquals("it had ended by then, as stopped", RemovalEnd.UNREACHABLE, end.get())
            assertEquals("nothing starts while the destination is being forgotten", RemovalEnd.BUSY, work())
            assertEquals("and no request is saved for it", DeleteAsked.Refused(), requests().saveDelete(listOf(item(ids[0]))))
            assertTrue(repository().forgetKeys())
            repository().forgetLocal(FakeRestorePhone())
            notesFile.delete()
        } finally {
            gate.release()
        }
        run.join(30_000)
        assertFalse(run.isAlive)
        assertEquals("nothing of this cloud is left on the phone, and nothing was made again", emptyList<String>(), keep.list()!!.filter { it.startsWith("cloud-") }.sorted())
        assertFalse("the delete never reached the cloud's list", deleted(ids[0]))
        assertEquals(emptySet<String>(), removedPlaces())
        assertNotNull("the gate is open again for the next destination", gate.within({ null }) { Unit })
        assertTrue("which this phone has no key for", requests().saveDelete(listOf(item(ids[0]))) is DeleteAsked.Refused)
    }

    @Test
    fun leavingWifiDuringARunEndsItAtOnceAndTheRequestWaits() {
        setUp()
        val ids = backup(1)
        assertEquals(DeleteAsked.Saved(1), requests().saveDelete(listOf(item(ids[0]))))
        val reading = CountDownLatch(1)
        val go = CountDownLatch(1)
        rig.server.onRequest = { r ->
            if (r.method == "GET" && r.key.startsWith("x/")) {
                reading.countDown()
                go.await(20, TimeUnit.SECONDS)
            }
        }
        val link = AtomicReference(Link.UNMETERED)
        val end = AtomicReference<RemovalEnd?>()
        // The stop as the worker asks it.
        val run = thread { end.set(work(stop = { CloudDeleteGate.stops(workStopped = false, link = link.get()) })) }
        assertTrue(reading.await(20, TimeUnit.SECONDS))
        link.set(Link.METERED)
        run.join(5_000)
        val alive = run.isAlive
        val sent = rig.server.requests.size
        go.countDown()
        run.join(20_000)
        assertFalse("not waited for on mobile data", alive)
        assertEquals(RemovalEnd.UNREACHABLE, end.get())
        assertEquals("nothing is sent on mobile data", sent, rig.server.requests.size)
        assertTrue("the work is asked for again", CloudDeleteGate.again(end.get(), stopped = false, attempt = 0))
        assertEquals(1, card().waitingDeletes)
        assertFalse(deleted(ids[0]))
    }
}
