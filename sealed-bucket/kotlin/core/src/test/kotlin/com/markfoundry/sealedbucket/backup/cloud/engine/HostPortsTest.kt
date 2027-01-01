package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.SecretWrap
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.ffi.Cancel
import com.markfoundry.sealedbucket.ffi.HostException
import java.security.GeneralSecurityException
import java.security.ProviderException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.markfoundry.sealedbucket.ffi.Destination as EngineDestination
import com.markfoundry.sealedbucket.ffi.Link as EngineLink

/** The engine's simple ports over the package's own types. The clock waits on a real `Cancel`, made and pressed in the Rust library. */
class HostPortsTest {
    @Test
    fun everyReasonARestoreItemDidNotLandHasItsOwnWordInThePackage() {
        val engine = com.markfoundry.sealedbucket.ffi.RestoreWhy.entries
        val worded = engine.map { it.worded() }
        assertEquals("each by its own name, in the package's order", com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy.entries.toList(), worded)
        assertEquals(engine.map { it.name }, worded.map { it.name })
        assertEquals("deleted on purpose is its own reason", "DELETED_FROM_BACKUP", com.markfoundry.sealedbucket.ffi.RestoreWhy.DELETED_FROM_BACKUP.worded().name)
    }

    @Test
    fun theClockSaysMillisecondsOfTheWallClock() {
        val before = System.currentTimeMillis()
        val now = SystemClock().nowMs()
        assertTrue(now in before..System.currentTimeMillis())
    }

    @Test
    fun theElapsedClockIsTheHostsOwnAndNeverTheWallClock() {
        var at = 41_000L
        val clock = SystemClock(elapsed = { at })
        assertEquals(41_000L, clock.elapsedMs())
        at += 250
        assertEquals("asked at each call", 41_250L, clock.elapsedMs())
        val before = System.nanoTime() / 1_000_000
        assertTrue("the default only goes forward", SystemClock().elapsedMs() in before..System.nanoTime() / 1_000_000)
    }

    @Test
    fun anElapsedClockThatThrowsCrossesAsAFixedTextWithNothingOfTheHostInIt() {
        val thrown = try {
            SystemClock(elapsed = { throw IllegalStateException("/data/user/0/somewhere") }).elapsedMs()
            null
        } catch (e: PortFailed) {
            e
        }
        assertTrue(thrown != null && "somewhere" !in thrown.stackTraceToString())
    }

    @Test
    fun aWaitLastsItsLengthWhenNobodyStopsIt() {
        val start = System.nanoTime()
        assertTrue(SystemClock(step = 5).sleepMs(60, Cancel()))
        assertTrue((System.nanoTime() - start) / 1_000_000 >= 60)
    }

    @Test
    fun aStopPressedOnAnotherThreadEndsTheWaitSoon() {
        val cancel = Cancel()
        Thread {
            Thread.sleep(50)
            cancel.cancel()
        }.start()
        val start = System.nanoTime()
        assertFalse(SystemClock(step = 5).sleepMs(60_000, cancel))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 10_000)
        assertFalse("a stopped wait answers at once", SystemClock().sleepMs(60_000, cancel))
    }

    @Test
    fun anInterruptEndsTheWaitAsAStopAndLaterWaitsAreStopsNotSkips() {
        val answers = mutableListOf<Boolean>()
        var flagKept = false
        val waiter = Thread {
            val clock = SystemClock(step = 5)
            answers += clock.sleepMs(60_000, Cancel())
            answers += clock.sleepMs(60_000, Cancel())
            flagKept = Thread.currentThread().isInterrupted
        }
        waiter.start()
        Thread.sleep(50)
        waiter.interrupt()
        waiter.join(10_000)
        assertFalse("the waits ended", waiter.isAlive)
        assertEquals("the interrupt is a stop, and so is every wait after it on that thread", listOf(false, false), answers)
        assertTrue("the thread's interrupt is kept for its owner", flagKept)
    }

    @Test
    fun aNegativeWaitIsNoWait() {
        assertTrue(SystemClock().sleepMs(-5, Cancel()))
    }

    @Test
    fun theSecretHandedToTheDeviceKeyIsWipedOnceSealedOrRefused() {
        val plain = byteArrayOf(1, 2, 3)
        val sealed = SecretWrapPortOf(object : SecretWrap {
            override fun seal(plain: ByteArray, ad: ByteArray): ByteArray = ad + plain.map { (it + 1).toByte() }

            override fun open(sealed: ByteArray, ad: ByteArray): ByteArray = throw GeneralSecurityException()
        }).seal(plain, byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9, 2, 3, 4), sealed)
        assertArrayEquals("this side's copy of the secret", ByteArray(3), plain)
        val refused = byteArrayOf(5, 6)
        val broken = SecretWrapPortOf(object : SecretWrap {
            override fun seal(plain: ByteArray, ad: ByteArray): ByteArray = throw ProviderException("the key store is locked")

            override fun open(sealed: ByteArray, ad: ByteArray): ByteArray = throw ProviderException("the key store is locked")
        })
        assertTrue(runCatching { broken.seal(refused, byteArrayOf()) }.exceptionOrNull() is HostException.Failed)
        assertArrayEquals(ByteArray(2), refused)
    }

    @Test
    fun logLinesReachTheCoreLogAndAFailingLogLosesOnlyTheLine() {
        val lines = mutableListOf<String>()
        val port = CoreLogPort(object : CoreLog {
            override fun d(tag: String, message: String) {
                lines += "d $tag $message"
            }

            override fun i(tag: String, message: String) {
                lines += "i $tag $message"
            }

            override fun w(tag: String, message: String) {
                lines += "w $tag $message"
            }
        })
        port.d("T", "one")
        port.i("T", "two")
        port.w("T", "three")
        assertEquals(listOf("d T one", "i T two", "w T three"), lines)
        val broken = CoreLogPort(object : CoreLog {
            override fun d(tag: String, message: String) = throw IllegalStateException()

            override fun i(tag: String, message: String) = throw IllegalStateException()

            override fun w(tag: String, message: String) = throw IllegalStateException()
        })
        broken.w("T", "lost")
    }

    @Test
    fun consentIsAskedEveryTimeAndOneThatThrowsIsNo() {
        var allowed = true
        val asked = mutableListOf<Pair<String, String>>()
        val port = ConsentPortOf(BucketConsent { host, bucket -> asked += host to bucket; allowed })
        assertTrue(port.allows("s3.example.com", "photos"))
        allowed = false
        assertFalse(port.allows("s3.example.com", "photos"))
        assertEquals(listOf("s3.example.com" to "photos", "s3.example.com" to "photos"), asked)
        assertFalse(ConsentPortOf(BucketConsent { _, _ -> throw IllegalStateException() }).allows("s3.example.com", "photos"))
    }

    @Test
    fun theDestinationIsReadAtEachCallFieldForField() {
        var to: Destination? = Destination("s3.example.com", "photos", "phone/", "eu-central-003")
        val port = PlacesPortOf { to }
        assertEquals(EngineDestination("s3.example.com", "photos", "phone/", "eu-central-003"), port.destination())
        to = null
        assertNull(port.destination())
        assertNull(PlacesPortOf { throw IllegalStateException() }.destination())
    }

    @Test
    fun theDeviceKeySealsAndOpensAndARefusalIsAFailureNeverAKey() {
        val wrap = object : SecretWrap {
            override fun seal(plain: ByteArray, ad: ByteArray): ByteArray = ad + plain.map { (it + 1).toByte() }

            override fun open(sealed: ByteArray, ad: ByteArray): ByteArray {
                if (!sealed.copyOfRange(0, ad.size).contentEquals(ad)) throw GeneralSecurityException("changed")
                return sealed.copyOfRange(ad.size, sealed.size).map { (it - 1).toByte() }.toByteArray()
            }
        }
        val port = SecretWrapPortOf(wrap)
        val sealed = port.seal(byteArrayOf(1, 2, 3), byteArrayOf(9))
        assertArrayEquals(byteArrayOf(1, 2, 3), port.unseal(sealed, byteArrayOf(9)))
        assertTrue(runCatching { port.unseal(sealed, byteArrayOf(8)) }.exceptionOrNull() is HostException.Failed)
        val broken = SecretWrapPortOf(object : SecretWrap {
            override fun seal(plain: ByteArray, ad: ByteArray): ByteArray = throw ProviderException("the key store is locked")

            override fun open(sealed: ByteArray, ad: ByteArray): ByteArray = throw ProviderException("the key store is locked")
        })
        assertTrue(runCatching { broken.seal(byteArrayOf(1), byteArrayOf()) }.exceptionOrNull() is HostException.Failed)
    }

    @Test
    fun theNetworkNowIsTheEnginesLinkAndNoneIsOffline() {
        var link = Link.UNMETERED
        val port = LinkSourcePortOf { link }
        assertEquals(EngineLink.UNMETERED, port.link())
        link = Link.METERED
        assertEquals(EngineLink.METERED, port.link())
        link = Link.NONE
        assertEquals(EngineLink.OFFLINE, port.link())
        assertEquals(EngineLink.OFFLINE, LinkSourcePortOf { throw IllegalStateException() }.link())
        assertArrayEquals(arrayOf(Link.UNMETERED, Link.METERED, Link.NONE), Link.values())
    }
}
