package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.net.BucketBody
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.NetError
import com.markfoundry.sealedbucket.net.RequestStopped
import com.markfoundry.sealedbucket.ffi.BucketAnswer
import com.markfoundry.sealedbucket.ffi.Field
import com.markfoundry.sealedbucket.ffi.NetworkException
import com.markfoundry.sealedbucket.ffi.TransportPort
import com.markfoundry.sealedbucket.ffi.TransportsPort
import java.io.IOException
import java.io.InputStream
import com.markfoundry.sealedbucket.net.BucketRequest as Request
import com.markfoundry.sealedbucket.ffi.BucketRequest as EngineRequest

/**
 * The host's network for the engine: one request over a [BucketTransport] (on the phone `JdkTransport`), already signed by the engine's own
 * gateway, so nothing here signs, checks a host or follows a redirect (a 3xx is answered as it came). A capped read ([EngineRequest.maxBody])
 * reads at most that many body bytes and closes the connection, never failing on length: the engine needs the byte past to see a body
 * that is too long. A read with no cap stops at [CEILING] (Kotlin's `S3Client` reads an XML answer to the same 8 MiB): past it, and for a
 * body this process cannot hold, the answer is [NetworkException.BadAnswer], not tried again. A stop ([RequestStopped]) is
 * [NetworkException.Stopped], never a broken connection.
 */
internal class TransportPortOf(private val transport: BucketTransport) : TransportPort {
    override fun send(request: EngineRequest): BucketAnswer {
        val body = request.body
        val sent = Request(request.method.name, request.url, request.headers.associate { it.name to it.value }, body?.let { b -> BucketBody(b.size.toLong()) { it.write(b) } })
        val answer = try {
            transport.send(sent)
        } catch (e: IOException) {
            throw engineError(e)
        } catch (e: RuntimeException) {
            throw NetworkException.Unreachable()
        }
        return answer.use { r ->
            val read = try {
                r.body?.let { readAtMost(it, request.maxBody ?: (CEILING + 1)) } ?: ByteArray(0)
            } catch (e: IOException) {
                throw engineError(e)
            } catch (_: OutOfMemoryError) {
                // Not a connection that broke: trying again would fail the same way.
                throw NetworkException.BadAnswer("an answer too large to hold")
            }
            if (request.maxBody == null && read.size > CEILING) throw NetworkException.BadAnswer("an answer longer than the host reads")
            BucketAnswer(r.code.toUShort(), r.fields().map { (n, v) -> Field(n, v) }, if (r.code in 200..299) read else ByteArray(0), r.errorBody)
        }
    }

    /** Never throws: a transport that cannot close what it has open has nothing more to stop. */
    override fun cancelAll() {
        try {
            transport.cancelAll()
        } catch (_: Throwable) {
            // Nothing is left to do for the one who pressed Stop.
        }
    }

    private fun readAtMost(input: InputStream, max: Long): ByteArray {
        val cap = max.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(BUFFER)
        while (out.size() < cap) {
            val n = input.read(buf, 0, minOf(buf.size, cap - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    internal companion object {
        /** The most of an answer read for a request that set no cap. */
        const val CEILING: Long = 8L * 1024 * 1024
        private const val BUFFER = 64 * 1024

        private fun engineError(e: IOException): NetworkException = when (e) {
            is RequestStopped -> NetworkException.Stopped()
            is NetError.ConsentRequired -> NetworkException.ConsentRequired()
            is NetError.BadUrl -> NetworkException.BadUrl()
            is NetError.InsecureUrl -> NetworkException.InsecureUrl()
            is NetError.HostNotAllowed -> NetworkException.HostNotAllowed()
            is NetError.TooManyRedirects -> NetworkException.TooManyRedirects()
            is NetError.HttpStatus -> NetworkException.HttpStatus(e.code.coerceIn(0, UShort.MAX_VALUE.toInt()).toUShort())
            is NetError.BadRequestHeader -> NetworkException.BadRequestHeader(e.header)
            is NetError.BadAnswer -> NetworkException.BadAnswer(e.what)
            is NetError.CertificateDates -> NetworkException.CertificateDates()
            else -> NetworkException.Unreachable()
        }
    }
}

/** A transport of its own for each client the engine makes, so a client's cancel ends only its own connections. */
internal class TransportsPortOf(private val make: () -> BucketTransport) : TransportsPort {
    override fun openTransport(): TransportPort = guarded { TransportPortOf(make()) }
}
