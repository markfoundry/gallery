package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.NetError
import com.markfoundry.sealedbucket.net.RequestStopped
import com.markfoundry.sealedbucket.ffi.Field
import com.markfoundry.sealedbucket.ffi.HttpMethod
import com.markfoundry.sealedbucket.ffi.NetworkException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.markfoundry.sealedbucket.ffi.BucketRequest as EngineRequest

/** The engine's requests over the package's transport: sent as signed, answered as they came, a capped read capped, a stop a stop. */
class TransportPortOfTest {
    private class Recording(private val answer: (BucketRequest) -> HttpResponse) : BucketTransport {
        val sent = mutableListOf<Triple<BucketRequest, ByteArray?, Map<String, String>>>()
        var cancelled = 0

        override fun send(request: BucketRequest): HttpResponse {
            val body = request.body?.let { b -> ByteArrayOutputStream().also { b.writeTo(it) }.toByteArray() }
            sent += Triple(request, body, request.headers)
            return answer(request)
        }

        override fun cancelAll() {
            cancelled++
        }
    }

    private fun get(maxBody: Long? = null) = EngineRequest(HttpMethod.GET, "https://s3.example.com/photos/o/a", listOf(Field("x-amz-date", "20261230T000000Z")), null, maxBody)

    @Test
    fun aRequestIsSentAsTheEngineSignedItAndTheAnswerComesBackWhole() {
        val t = Recording { HttpResponse(200, mapOf("ETag" to "\"abc\"", "x-amz-meta-gcb-m" to "1"), ByteArrayInputStream(byteArrayOf(1, 2, 3))) }
        val put = EngineRequest(HttpMethod.PUT, "https://s3.example.com/photos/o/b", listOf(Field("authorization", "AWS4-HMAC-SHA256 x"), Field("content-length", "2")), byteArrayOf(8, 9), null)
        val answer = TransportPortOf(t).send(put)
        val (request, body, headers) = t.sent.single()
        assertEquals("PUT", request.method)
        assertEquals("https://s3.example.com/photos/o/b", request.url)
        assertEquals(mapOf("authorization" to "AWS4-HMAC-SHA256 x", "content-length" to "2"), headers)
        assertArrayEquals(byteArrayOf(8, 9), body)
        assertEquals(2L, request.body?.length)
        assertEquals(200, answer.status.toInt())
        assertEquals(listOf(Field("ETag", "\"abc\""), Field("x-amz-meta-gcb-m", "1")), answer.headers)
        assertArrayEquals(byteArrayOf(1, 2, 3), answer.body)
        assertEquals("an answer with no body (a HEAD)", 0, TransportPortOf(Recording { HttpResponse(200, emptyMap(), null) }).send(get()).body.size)
    }

    @Test
    fun aCappedReadTakesAtMostItsCapAndClosesTheConnection() {
        var closed = 0
        val t = Recording { HttpResponse(206, emptyMap(), ByteArrayInputStream(ByteArray(10_000)), onClose = { closed++ }) }
        assertEquals(11, TransportPortOf(t).send(get(maxBody = 11)).body.size)
        assertEquals(1, closed)
        assertEquals(10_000, TransportPortOf(t).send(get()).body.size)
        assertEquals(0, TransportPortOf(t).send(get(maxBody = 0)).body.size)
    }

    @Test
    fun anErrorAnswerCarriesItsTextAndNoBodyAndARedirectIsNotFollowed() {
        val t = Recording { r ->
            if (r.url.endsWith("/a")) HttpResponse(301, mapOf("Location" to "https://elsewhere.example/a"), null) else HttpResponse(403, emptyMap(), null, "<Error><Code>AccessDenied</Code></Error>".toByteArray())
        }
        val moved = TransportPortOf(t).send(get())
        assertEquals(301, moved.status.toInt())
        assertEquals(1, t.sent.size)
        val refused = TransportPortOf(t).send(get().copy(url = "https://s3.example.com/photos/o/c"))
        assertEquals(403, refused.status.toInt())
        assertEquals(0, refused.body.size)
        assertEquals("<Error><Code>AccessDenied</Code></Error>", String(refused.errorBody))
    }

    @Test
    fun aStopIsAStopAndEveryOtherFailureIsTyped() {
        fun failing(e: IOException) = TransportPortOf(Recording { throw e })
        assertTrue(runCatching { failing(RequestStopped()).send(get()) }.exceptionOrNull() is NetworkException.Stopped)
        assertTrue(runCatching { failing(NetError.Unreachable(IOException("reset"))).send(get()) }.exceptionOrNull() is NetworkException.Unreachable)
        assertTrue(runCatching { failing(NetError.CertificateDates(IOException("dates"))).send(get()) }.exceptionOrNull() is NetworkException.CertificateDates)
        assertTrue(runCatching { failing(NetError.InsecureUrl("http")).send(get()) }.exceptionOrNull() is NetworkException.InsecureUrl)
        assertTrue(runCatching { failing(IOException("plain")).send(get()) }.exceptionOrNull() is NetworkException.Unreachable)
        val header = runCatching { failing(NetError.BadRequestHeader("x-bad")).send(get()) }.exceptionOrNull()
        assertEquals("x-bad", (header as NetworkException.BadRequestHeader).header)
    }

    @Test
    fun aBodyThatBreaksMidReadIsTheTransportsFailure() {
        val breaking = object : InputStream() {
            var left = 3

            override fun read(): Int = if (left-- > 0) 1 else throw RequestStopped()
        }
        val t = Recording { HttpResponse(200, emptyMap(), breaking) }
        assertTrue(runCatching { TransportPortOf(t).send(get()) }.exceptionOrNull() is NetworkException.Stopped)
    }

    @Test
    fun anAnswerWithNoCapIsReadToTheCeilingAndNoFurtherAndOneTooLargeForMemoryIsNotTriedAgain() {
        var read = 0L
        val endless = object : InputStream() {
            override fun read(): Int = 1.also { read++ }

            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { b.fill(1, off, off + len); read += len }
        }
        val long = runCatching { TransportPortOf(Recording { HttpResponse(200, emptyMap(), endless) }).send(get()) }.exceptionOrNull()
        assertTrue("$long", long is NetworkException.BadAnswer)
        assertTrue("read $read", read in TransportPortOf.CEILING..TransportPortOf.CEILING + 64 * 1024)
        val full = object : InputStream() {
            override fun read(): Int = throw OutOfMemoryError("test")
        }
        val oom = runCatching { TransportPortOf(Recording { HttpResponse(200, emptyMap(), full) }).send(get(maxBody = 64L shl 20)) }.exceptionOrNull()
        assertTrue("$oom", oom is NetworkException.BadAnswer)
    }

    @Test
    fun eachClientGetsATransportOfItsOwnAndAStopReachesIt() {
        val made = mutableListOf<Recording>()
        val ports = TransportsPortOf { Recording { HttpResponse(200, emptyMap(), null) }.also { made += it } }
        val a = ports.openTransport()
        val b = ports.openTransport()
        a.cancelAll()
        assertEquals(listOf(1, 0), made.map { it.cancelled })
        b.cancelAll()
        TransportPortOf(object : BucketTransport {
            override fun send(request: BucketRequest): HttpResponse = throw IllegalStateException()

            override fun cancelAll() = throw IllegalStateException()
        }).cancelAll()
    }
}
