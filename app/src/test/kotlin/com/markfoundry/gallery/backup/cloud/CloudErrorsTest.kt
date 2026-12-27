package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.net.NetError
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudErrorsTest {
    private fun why(e: IOException): CloudWhy? = (CloudErrors.classify(e) as? CloudFailure)?.why

    @Test
    fun aWrongKeyIsA401OrA403WithAKeyCode() {
        assertEquals(CloudWhy.WRONG_KEY, why(S3Error(401, null)))
        assertEquals(CloudWhy.WRONG_KEY, why(S3Error(403, "InvalidAccessKeyId")))
        assertEquals(CloudWhy.WRONG_KEY, why(S3Error(403, "SignatureDoesNotMatch")))
        assertEquals(CloudWhy.WRONG_KEY, why(S3Error(403, "AccessDenied")))
        assertEquals(CloudWhy.WRONG_KEY, why(S3Error(403, null)))
    }

    @Test
    fun aCapOrQuotaIsAFullBucketWhateverTheStatus() {
        assertEquals(CloudWhy.FULL, why(S3Error(507, "InsufficientStorage")))
        assertEquals(CloudWhy.FULL, why(S3Error(403, "AccessDenied", "Cannot upload files, storage cap exceeded")))
        assertEquals(CloudWhy.FULL, why(S3Error(403, "AccessDenied", "You have exceeded your quota")))
        assertEquals(CloudWhy.FULL, why(S3Error(403, "cap_exceeded")))
        assertEquals(CloudWhy.FULL, why(S3Error(400, "QuotaExceeded")))
        assertTrue(CloudErrors.classify(S3Error(403, "AccessDenied", "quota")) is CloudFull)
        assertEquals(CloudWhy.WRONG_KEY, why(S3Error(403, "AccessDenied", "Access Denied")))
    }

    @Test
    fun aMissingBucketIsNotAMissingObject() {
        assertEquals(CloudWhy.NO_BUCKET, why(S3Error(404, "NoSuchBucket")))
        assertEquals(null, why(S3Error(404, "NoSuchKey")))
        assertEquals(null, why(S3Error(404, null)))
    }

    @Test
    fun aRedirectOrARegionProblemIsAWrongEndpoint() {
        assertEquals(CloudWhy.WRONG_ENDPOINT, why(NetError.HttpStatus(307)))
        assertEquals(CloudWhy.WRONG_ENDPOINT, why(NetError.HttpStatus(301)))
        assertEquals(CloudWhy.WRONG_ENDPOINT, why(S3Error(400, "AuthorizationHeaderMalformed")))
        assertEquals(CloudWhy.WRONG_ENDPOINT, why(S3Error(301, "PermanentRedirect")))
        assertEquals(CloudWhy.WRONG_ENDPOINT, why(NetError.HostNotAllowed("x")))
        assertEquals(CloudWhy.WRONG_ENDPOINT, why(NetError.InsecureUrl("http")))
        assertEquals(CloudWhy.WRONG_ENDPOINT, why(NetError.BadUrl()))
    }

    @Test
    fun noConsentIsNotAllowed() {
        assertEquals(CloudWhy.NOT_ALLOWED, why(NetError.ConsentRequired("bucket")))
    }

    @Test
    fun aFailureOfOneFileOrAStopPassesThroughUnchanged() {
        for (e in listOf<IOException>(S3Error(400, "InvalidArgument"), S3Error(500, "InternalError"), S3Error(503, "SlowDown"), NetError.HttpStatus(404), InterruptedIOException("stopped"), IOException("x"))) {
            assertSame(e.toString(), e, CloudErrors.classify(e))
        }
        val already = CloudUnavailable(CloudWhy.WRONG_CODE)
        assertSame(already, CloudErrors.classify(already))
    }

    @Test
    fun onlyWhatCanClearUpCountsTowardUnreachable() {
        assertTrue(CloudErrors.isTransient(NetError.Unreachable(IOException("x"))))
        assertTrue(CloudErrors.isTransient(S3Error(503, "SlowDown")))
        assertTrue(CloudErrors.isTransient(S3Error(500, null)))
        assertTrue(CloudErrors.isTransient(S3Error(429, null)))
        assertFalse(CloudErrors.isTransient(S3Error(403, "AccessDenied")))
        assertFalse(CloudErrors.isTransient(S3Error(404, null)))
        assertFalse(CloudErrors.isTransient(S3Error(501, null)))
    }

    @Test
    fun theMessageNamesTheStatusAndCodeAndNeverTheErrorText() {
        val e = S3Error(403, "AccessDenied", "the secret is hunter2")
        assertEquals("the bucket answered 403 AccessDenied", e.message)
    }

    @Test
    fun aSecureConnectionThatFailsOnACertificatesDatesIsTheClockAndIsNotTriedAgain() {
        val failed = javax.net.ssl.SSLHandshakeException("handshake failed").also {
            it.initCause(java.security.cert.CertPathValidatorException("validation", java.security.cert.CertificateNotYetValidException("not yet valid")))
        }
        assertTrue(com.markfoundry.gallery.net.JdkTransport.certificateDatesWrong(failed))
        val untrusted = javax.net.ssl.SSLHandshakeException("handshake failed").also { it.initCause(java.security.cert.CertPathValidatorException("Trust anchor for certification path not found.")) }
        assertFalse("an untrusted certificate is not the clock", com.markfoundry.gallery.net.JdkTransport.certificateDatesWrong(untrusted))
        assertFalse("a dropped connection is not the clock", com.markfoundry.gallery.net.JdkTransport.certificateDatesWrong(java.net.SocketException("reset")))
        assertFalse("only a failed secure connection is", com.markfoundry.gallery.net.JdkTransport.certificateDatesWrong(IOException("x", java.security.cert.CertificateExpiredException("expired"))))
        // What a failed request is made of, in the transport itself.
        val transport = com.markfoundry.gallery.net.JdkTransport(allowCleartext = true)
        assertTrue(transport.failureOf(failed) is NetError.CertificateDates)
        assertTrue(transport.failureOf(java.net.SocketTimeoutException("read timed out")) is NetError.Unreachable)
        transport.cancelAll()
        assertTrue("a closed transport's failure is a stop", transport.failureOf(java.net.SocketException("socket closed")) is com.markfoundry.gallery.net.RequestStopped)
        val dates = NetError.CertificateDates(failed)
        assertFalse("trying again cannot help until the clock is set", dates.retryable)
        assertFalse(CloudErrors.isTransient(dates))
        assertEquals(CloudWhy.CLOCK, why(dates))
    }
}
