package com.markfoundry.gallery.backup.cloud.share

import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.share.ShareExpiry.Fixed
import com.markfoundry.gallery.net.FakeShareService
import com.markfoundry.gallery.net.JdkTransport
import com.markfoundry.gallery.net.ShareGateway
import com.markfoundry.gallery.net.ShareGatewayTest
import com.markfoundry.gallery.net.SharePolicy
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.json.JSONObject

/**
 * The owner calls of the share service (docs/WEB_SHARING.md section 6, API version 2) against the fake owner function: each call's exact request and
 * expected status, every other answer as a plain failure, nothing tried again, and logs that never hold the token, an id or a key. Then a tier 2 link made
 * by the real creator through this registrar, and its fallback when the service fails.
 */
class ServiceRegistrarTest {
    @get:Rule val tmp = TemporaryFolder()

    private val owner = ShareGatewayTest.token(3)
    private val service = FakeShareService(owner)
    private val consent = AtomicBoolean(true)
    private val logged = CopyOnWriteArrayList<String>()
    private val id = ShareId.parse("0123456789abcdef".repeat(2))!!

    @After
    fun stop() = service.close()

    private fun registrar(token: String? = owner) = ServiceRegistrar(
        ShareGateway(SharePolicy.forLocalService("127.0.0.1", service.port), JdkTransport(allowCleartext = true), { consent.get() }, { token }, FakeShareService.AGENT),
        log = { logged += it },
    )

    private fun why(block: () -> Unit): ServiceWhy = try {
        block()
        fail("the call was taken")
        error("unreachable")
    } catch (e: ServiceFailed) {
        e.why
    }

    private fun keys(n: Int) = listOf(id.objectName) + (1..n).flatMap { listOf("o/" + "%064x".format(it), "t/" + "%064x".format(it)) }

    @Test
    fun aRegistrationPutsExactlyTheEndAndTheKeysAndASecondOneWithTheSameIdIsRefused() {
        val r = registrar()
        r.register(id, 1_900_000_000_000L, keys(2))
        val seen = service.requests.single()
        assertEquals("PUT", seen.method)
        assertEquals("/api/owner/shares/${id.hex}", seen.path)
        val body = JSONObject(String(seen.body))
        assertEquals(setOf("exp", "keys"), body.keys().asSequence().toSet())
        assertEquals(1_900_000_000_000L, body.getLong("exp"))
        assertEquals(keys(2), (0 until body.getJSONArray("keys").length()).map { body.getJSONArray("keys").getString(it) })
        assertEquals(keys(2), service.shares.getValue(id.hex).keys)
        assertEquals(ServiceWhy.ID_EXISTS, why { r.register(id, 0, keys(1)) })
        assertEquals("never tried again", 2, service.requests.size)
        assertEquals(emptyList<String>(), service.problems)
    }

    @Test
    fun pingCancelAndCancelAllExpectTheirOwnStatus() {
        val r = registrar()
        r.ping()
        r.cancel(id)
        r.cancelAll()
        assertEquals(listOf("GET /api/owner/ping", "DELETE /api/owner/shares/${id.hex}", "DELETE /api/owner/shares"), service.requests.map { it.toString() })
        assertTrue(id.hex in service.revoked)
        assertEquals(1, service.revokedBefore)
        // A 200 for a cancel is not the contract's 204: the call is not taken as done.
        service.fault = FakeShareService.Fault.Status(200, """{"ok":true}""")
        assertEquals(ServiceWhy.SERVICE_ERROR, why { r.cancel(id) })
    }

    @Test
    fun everyOtherAnswerIsAPlainFailure() {
        assertEquals(ServiceWhy.TOKEN_REFUSED, why { registrar(ShareGatewayTest.token(9)).ping() })
        val cases = listOf(
            FakeShareService.Fault.Status(404, """{"error":"not_found"}""") to ServiceWhy.NOT_A_SERVICE,
            FakeShareService.Fault.Status(200, "<html>a page</html>") to ServiceWhy.NOT_A_SERVICE,
            FakeShareService.Fault.Status(200, """{"ok":true,"v":3}""") to ServiceWhy.NOT_A_SERVICE,
            FakeShareService.Fault.Status(200, """{"ok":true,"v":2,"x":1}""") to ServiceWhy.NOT_A_SERVICE,
            FakeShareService.Fault.Status(200, """{"ok":true,"v":2,"v":2}""") to ServiceWhy.NOT_A_SERVICE,
            FakeShareService.Fault.Status(400, """{"error":"invalid"}""") to ServiceWhy.INVALID,
            FakeShareService.Fault.Status(403) to ServiceWhy.TOKEN_REFUSED,
            FakeShareService.Fault.Status(500, """{"error":"server"}""") to ServiceWhy.SERVICE_ERROR,
            FakeShareService.Fault.Status(503) to ServiceWhy.SERVICE_ERROR,
            FakeShareService.Fault.Status(302, headers = listOf("Location" to "http://127.0.0.1:1/")) to ServiceWhy.SERVICE_ERROR,
            FakeShareService.Fault.Huge(ShareGateway.MAX_ANSWER + 10) to ServiceWhy.SERVICE_ERROR,
        )
        for ((fault, expected) in cases) {
            service.fault = fault
            assertEquals("$fault", expected, why { registrar().ping() })
        }
        assertEquals("nothing tried again", 1 + cases.size, service.requests.size)
        consent.set(false)
        assertEquals(ServiceWhy.NOT_ALLOWED, why { registrar().ping() })
        consent.set(true)
        assertEquals(ServiceWhy.NO_TOKEN, why { registrar(null).ping() })
        assertEquals("no socket without consent or a token", 1 + cases.size, service.requests.size)
        service.fault = FakeShareService.Fault.Drop
        assertEquals(ServiceWhy.UNREACHABLE, why { registrar().ping() })
        // A PUT whose connection closed with no answer is not sent again: the caller decides (a new id, or a tier 1 link).
        val before = service.requests.size
        assertEquals(ServiceWhy.UNREACHABLE, why { registrar().register(id, 0, keys(1)) })
        assertEquals(before + 1, service.requests.size)
    }

    @Test
    fun theLogsNameTheCallAndTheStatusOnlyNeverTheTokenAnIdOrAKey() {
        val r = registrar()
        r.ping()
        r.register(id, 0, keys(3))
        r.cancel(id)
        service.fault = FakeShareService.Fault.Status(500)
        runCatching { r.cancelAll() }
        service.fault = FakeShareService.Fault.Drop
        runCatching { r.ping() }
        service.fault = null
        assertEquals(listOf("ping: 200", "register: 201", "cancel: 204", "cancelAll: 500", "ping: Unreachable"), logged)
        val hex = Regex("[0-9a-f]{16,}")
        for (line in logged) {
            assertFalse(line, line.contains(owner) || line.contains(id.hex) || hex.containsMatchIn(line) || line.contains("/api/"))
        }
    }

    @Test
    fun aTierTwoLinkIsRegisteredThroughTheServiceAndAFailedOneFallsBackToANewTierOneLink() {
        val rig = CloudRig(tmp.newFolder(), prefix = "phone/").also { it.writeRepo() }
        try {
            val a = ShareKit.put(rig, 1)
            val b = ShareKit.put(rig, 2, thumb = false)
            val at = Instant.parse("2026-12-29T10:30:00Z").toEpochMilli()
            val random = java.util.Random(5)
            val creator = ShareCreator(
                rig.reader(), { name, bytes -> rig.s3().put(name, bytes) },
                ShareSigning(rig.server.credentials, rig.server.region, "127.0.0.1:${rig.server.port}", rig.server.bucket, rig.prefix),
                registrar(), { at }, { n -> ByteArray(n).also(random::nextBytes) },
            )
            val request = ShareRequest(listOf(a.entry, b.entry), Fixed.DAYS_30, ShareTier.SERVICE, "https://viewer.example")
            val made = creator.create(request)
            assertEquals(ShareTier.SERVICE, made.link.tier)
            val share = service.shares.getValue(made.link.id.hex)
            assertEquals(listOf(made.link.id.objectName, "o/${a.entry.id}", "t/${a.entry.id}", "o/${b.entry.id}"), share.keys)
            assertEquals(at + 30 * 86_400_000L, share.exp)
            assertEquals("127.0.0.1", made.record.serviceHost)
            // The service fails: the creator says so, and the tier 1 link offered after it has a new id and S, and a cancel of the failed id was sent.
            service.fault = FakeShareService.Fault.Status(500)
            val failed = try {
                creator.create(request)
                fail("made")
                error("unreachable")
            } catch (e: ShareRegistrationFailed) {
                e
            }
            assertEquals(ServiceWhy.SERVICE_ERROR, (failed.cause as ServiceFailed).why)
            val back = creator.fallBack(failed, ShareRequest(listOf(a.entry, b.entry), Fixed.DAYS_7, ShareTier.PRESIGNED, "https://viewer.example"))
            assertEquals(ShareTier.PRESIGNED, back.link.tier)
            assertFalse(back.link.id == failed.id)
            assertTrue(failed.id.hex in service.revoked)
            assertEquals(emptyList<String>(), service.problems)
        } finally {
            rig.close()
        }
    }

    @Test
    fun aRetryAnswerToARegistrationIsItsOwnReasonAndOnlyThatExactAnswerIs() {
        service.retries = 1
        assertEquals(ServiceWhy.RETRY, why { registrar().register(id, 0, keys(1)) })
        assertTrue("not registered", service.shares.isEmpty())
        // Not the same id again: the caller makes a new link (ShareSheetModelTest); the next PUT goes through.
        val other = ShareId.random { ByteArray(it) { 6 } }
        registrar().register(other, 0, listOf(other.objectName))
        assertEquals(setOf(other.hex), service.shares.keys)
        for (body in listOf("", """{"error":"server"}""", """{"error":"retry","x":1}""", """{"error":"retry","error":"retry"}""")) {
            service.fault = FakeShareService.Fault.Status(503, body)
            assertEquals(body, ServiceWhy.SERVICE_ERROR, why { registrar().register(id, 0, keys(1)) })
        }
        service.fault = FakeShareService.Fault.Status(503, """{"error":"retry"}""")
        assertEquals("a ping is not a registration", ServiceWhy.SERVICE_ERROR, why { registrar().ping() })
    }
}
