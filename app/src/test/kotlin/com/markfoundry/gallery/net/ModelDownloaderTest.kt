package com.markfoundry.gallery.net

import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.NetError
import java.io.File
import java.security.MessageDigest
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
 * The downloader against a real HTTP server on 127.0.0.1 (tests only): resume with Range, validators, redirects, the size
 * and fingerprint checks, cancel and pause, and what is left on disk each time. Never against a real host.
 */
class ModelDownloaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val server = FakeModelServer()
    private val local = HostPolicy.forTests(setOf("http"), exact = setOf("127.0.0.1"), ports = setOf(server.port))

    @After
    fun stop() = server.close()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun bytes(n: Int, seed: Int = 7) = ByteArray(n) { (it * 31 + seed).toByte() }

    private fun remote(body: ByteArray, name: String = "m.onnx", path: String = "/$name") =
        RemoteFile(name, body.size.toLong(), sha(body), server.base + path)

    private fun dir() = File(tmp.root, "models").also { it.mkdirs() }

    private fun downloader(consent: Boolean = true, free: Long = Long.MAX_VALUE / 4) = ModelDownloader(
        ModelGateway(local, LoopbackNet.transport(), ConsentCheck { consent }),
        freeSpace = { free },
        chunk = 16 * 1024,
    )

    private fun leftovers(d: File = dir()) = d.list().orEmpty().sorted()

    private fun failure(r: DownloadResult): DownloadFailure = (r as DownloadResult.Failed).failure

    @Test
    fun aWholeFileIsDownloadedVerifiedAndRenamed() {
        val body = bytes(300_000)
        server.serve("/m.onnx", body)
        val seen = ArrayList<Long>()
        val r = downloader().downloadFile("clip", remote(body), dir(), onBytes = { seen += it })
        assertEquals(DownloadResult.Done, r)
        assertTrue(File(dir(), "m.onnx").readBytes().contentEquals(body))
        assertEquals(listOf("m.onnx"), leftovers())
        assertTrue(seen.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(body.size.toLong(), seen.last())
    }

    @Test
    fun aFileAtItsFinalNameWithOtherBytesOfTheRightSizeIsReplacedNotTrusted() {
        // Review 25 Dec, P2 2: the skip for "already in place" looked at the size only.
        val body = bytes(50_000)
        server.serve("/m.onnx", body)
        File(dir(), "m.onnx").writeBytes(ByteArray(body.size) { 3 })
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertTrue(File(dir(), "m.onnx").readBytes().contentEquals(body))
        assertEquals(1, server.requests.size)
    }

    @Test
    fun aSideloadsPartFileIsLeftAloneByADownload() {
        val body = bytes(50_000)
        server.serve("/m.onnx", body)
        val sideload = File(dir(), "m.onnx.part").also { it.writeBytes(ByteArray(777) { 5 }) }
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertEquals(777L, sideload.length())
        assertEquals(listOf("m.onnx", "m.onnx.part"), leftovers())
    }

    @Test
    fun aVerifiedFileAlreadyInPlaceIsNotFetchedAgain() {
        val body = bytes(50_000)
        File(dir(), "m.onnx").writeBytes(body)
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertEquals(0, server.requests.size)
    }

    @Test
    fun theRequestIsAPlainGetWithNothingAboutTheUser() {
        val body = bytes(40_000)
        server.serve("/m.onnx", body)
        downloader().downloadFile("clip", remote(body), dir())
        val req = server.requests.single()
        assertEquals("GET", req.method)
        assertEquals("Photos-model-download", req.headers["user-agent"])
        assertEquals("identity", req.headers["accept-encoding"])
        // cache-control and pragma: the fixed "no-cache" pair the JVM (not Android) adds because the transport turns caching off.
        val allowed = setOf("host", "user-agent", "accept", "accept-encoding", "connection", "range", "if-range", "cache-control", "pragma")
        assertEquals(emptySet<String>(), req.headers.keys - allowed)
        assertNull(req.headers["cookie"])
        assertNull(req.headers["referer"])
        assertNull(req.headers["range"])
    }

    @Test
    fun aFileOfAnotherSizeIsRefusedFromItsHeaderAndNothingIsKept() {
        val body = bytes(50_000)
        server.serve("/m.onnx", bytes(60_000))
        val r = downloader().downloadFile("clip", remote(body), dir())
        assertEquals(DownloadFailure.SizeMismatch("m.onnx", 50_000, 60_000), failure(r))
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun aShorterFileThatEndsCleanlyIsRefusedToo() {
        val body = bytes(50_000)
        server.serve("/m.onnx", bytes(30_000))
        val r = downloader().downloadFile("clip", remote(body), dir())
        assertTrue(failure(r).toString(), failure(r) is DownloadFailure.SizeMismatch)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun theRightSizeWithOtherContentsIsDeletedNotInstalled() {
        val body = bytes(80_000)
        server.serve("/m.onnx", bytes(80_000, seed = 9))
        val r = downloader().downloadFile("clip", remote(body), dir())
        assertEquals(DownloadFailure.HashMismatch("m.onnx"), failure(r))
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun aDroppedConnectionKeepsThePartAndTheNextRunResumesWithRange() {
        val body = bytes(200_000)
        server.serve("/m.onnx", FakeModelServer.Body(body, cutAfter = 70_000))
        val first = downloader().downloadFile("clip", remote(body), dir())
        val net = failure(first) as DownloadFailure.Net
        assertTrue(net.error.toString(), net.error is NetError.Unreachable && net.error.retryable)
        val part = File(dir(), "m.onnx.dl")
        assertTrue(part.isFile)
        assertTrue(part.length() in 1 until body.size.toLong())
        assertFalse(File(dir(), "m.onnx").exists())

        server.serve("/m.onnx", body)
        val kept = part.length()
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        val second = server.requests.last()
        assertEquals("bytes=$kept-", second.headers["range"])
        assertEquals("\"v1\"", second.headers["if-range"])
        assertTrue(File(dir(), "m.onnx").readBytes().contentEquals(body))
        assertEquals(listOf("m.onnx"), leftovers())
    }

    @Test
    fun aChangedFileOnTheServerRestartsFromTheStartInsteadOfMixingTwoFiles() {
        val old = bytes(150_000, seed = 1)
        val new = bytes(150_000, seed = 2)
        server.serve("/m.onnx", FakeModelServer.Body(old, etag = "\"old\"", cutAfter = 60_000))
        downloader().downloadFile("clip", remote(new), dir())
        assertTrue(File(dir(), "m.onnx.dl").isFile)

        // The server now has the new file: the validator no longer matches, so it answers 200 with the whole file.
        server.serve("/m.onnx", FakeModelServer.Body(new, etag = "\"new\""))
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(new), dir()))
        assertNotNull(server.requests.last().headers["range"])
        assertTrue(File(dir(), "m.onnx").readBytes().contentEquals(new))
    }

    @Test
    fun aServerThatIgnoresRangeIsStartedOverFromTheBeginning() {
        val body = bytes(150_000)
        server.serve("/m.onnx", FakeModelServer.Body(body, ranges = false, cutAfter = 50_000))
        downloader().downloadFile("clip", remote(body), dir())
        server.serve("/m.onnx", FakeModelServer.Body(body, ranges = false))
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertTrue(File(dir(), "m.onnx").readBytes().contentEquals(body))
    }

    @Test
    fun withoutAValidatorThereIsNothingToResumeFromSoItStartsOver() {
        val body = bytes(150_000)
        server.serve("/m.onnx", FakeModelServer.Body(body, etag = null, cutAfter = 50_000))
        downloader().downloadFile("clip", remote(body), dir())
        server.serve("/m.onnx", FakeModelServer.Body(body, etag = null))
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertNull(server.requests.last().headers["range"])
        assertNull(server.requests.last().headers["if-range"])
    }

    @Test
    fun aWeakEtagIsNotUsedButLastModifiedIs() {
        val body = bytes(150_000)
        val date = "Thu, 24 Nov 2022 19:22:32 GMT"
        server.serve("/m.onnx", FakeModelServer.Body(body, etag = "W/\"weak\"", lastModified = date, cutAfter = 50_000))
        downloader().downloadFile("clip", remote(body), dir())
        server.serve("/m.onnx", FakeModelServer.Body(body, etag = "W/\"weak\"", lastModified = date))
        // The server's own rule compares If-Range with the strong validator it knows; here only the header sent is checked.
        downloader().downloadFile("clip", remote(body), dir())
        assertEquals(date, server.requests.last().headers["if-range"])
    }

    @Test
    fun aValidatorThatCannotBeSentIsNeverSentAndTheDownloadStartsOver() {
        // Review 25 Dec, P3: a non-ASCII ETag made setRequestProperty throw on Android, which read as "no connection" and retried for ever.
        val body = bytes(150_000)
        server.serve("/m.onnx", FakeModelServer.Body(body, etag = "\"caf\u00e9\"", cutAfter = 50_000))
        val first = downloader().downloadFile("clip", remote(body), dir())
        assertTrue(failure(first).toString(), failure(first).retryable)
        server.serve("/m.onnx", FakeModelServer.Body(body, etag = "\"caf\u00e9\""))
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertNull(server.requests.last().headers["range"])
        assertNull(server.requests.last().headers["if-range"])
        assertTrue(File(dir(), "m.onnx").readBytes().contentEquals(body))
    }

    @Test
    fun aPartWhoseRecordHoldsAValidatorThatCannotBeSentIsNotResumed() {
        val body = bytes(60_000)
        server.serve("/m.onnx", body)
        File(dir(), "m.onnx.dl").writeBytes(body.copyOf(10_000))
        File(dir(), "m.onnx.dl.json").writeText("""{"v":1,"etag":"\"a\nb\"","url":"${server.base}/m.onnx"}""")
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertNull(server.requests.single().headers["range"])
    }

    @Test
    fun aContentRangeTooBigForANumberIsAPermanentFailureNotACrashOrAnEndlessRetry() {
        // Review 25 Dec, P3: toLong() on the digits threw NumberFormatException out of the worker.
        val body = bytes(40_000)
        val huge = "99999999999999999999999"
        for (range in listOf("bytes $huge-$huge/$huge", "bytes 10000-39999/$huge", "bytes 10000-$huge/40000", "bytes 10000-5/40000")) {
            server.requests.clear()
            server.answer("/m.onnx", 206, listOf("Content-Range" to range, "ETag" to "\"v1\""), ByteArray(30_000))
            File(dir(), "m.onnx.dl").writeBytes(body.copyOf(10_000))
            File(dir(), "m.onnx.dl.json").writeText("""{"v":1,"etag":"\"v1\"","url":"${server.base}/m.onnx"}""")
            val r = downloader().downloadFile("clip", remote(body), dir())
            val net = failure(r) as DownloadFailure.Net
            assertTrue("$range: ${net.error}", net.error is NetError.BadAnswer)
            assertFalse(range, net.retryable)
            assertEquals(range, 1, server.requests.size)
            assertEquals(range, emptyList<String>(), leftovers())
        }
    }

    @Test
    fun aPartThatIsAlreadyCompleteIsVerifiedWithoutAnyRequest() {
        val body = bytes(90_000)
        server.serve("/m.onnx", FakeModelServer.Body(body, cutAfter = 90_000 - 1))
        // Build the state by hand: the whole file in .dl and its validators.
        File(dir(), "m.onnx.dl").writeBytes(body)
        File(dir(), "m.onnx.dl.json").writeText("""{"v":1,"etag":"\"v1\"","url":"${server.base}/m.onnx"}""")
        server.requests.clear()
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertEquals(0, server.requests.size)
        assertEquals(listOf("m.onnx"), leftovers())
    }

    @Test
    fun aCompletePartThatDoesNotCheckOutIsReplacedByAFreshDownload() {
        val body = bytes(60_000)
        server.serve("/m.onnx", body)
        // The right size, other contents (the file changed on the server since this part was started).
        File(dir(), "m.onnx.dl").writeBytes(bytes(60_000, seed = 99))
        File(dir(), "m.onnx.dl.json").writeText("""{"v":1,"etag":"\"v1\"","url":"${server.base}/m.onnx"}""")
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertEquals(1, server.requests.size)
        assertNull(server.requests.single().headers["range"])
        assertTrue(File(dir(), "m.onnx").readBytes().contentEquals(body))
    }

    @Test
    fun aPartLongerThanTheFileIsThrownAway() {
        val body = bytes(40_000)
        server.serve("/m.onnx", body)
        File(dir(), "m.onnx.dl").writeBytes(bytes(99_000))
        File(dir(), "m.onnx.dl.json").writeText("""{"v":1,"etag":"\"v1\"","url":"${server.base}/m.onnx"}""")
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertNull(server.requests.single().headers["range"])
    }

    @Test
    fun aPartWithNoRecordOfItsServerIsNotTrusted() {
        val body = bytes(40_000)
        server.serve("/m.onnx", body)
        File(dir(), "m.onnx.dl").writeBytes(body.copyOf(10_000))
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertNull(server.requests.single().headers["range"])
    }

    @Test
    fun rangeNotSatisfiableIsRetriedOnceFromTheStartThenReported() {
        val body = bytes(40_000)
        server.status("/m.onnx", 416)
        File(dir(), "m.onnx.dl").writeBytes(body.copyOf(10_000))
        File(dir(), "m.onnx.dl.json").writeText("""{"v":1,"etag":"\"v1\"","url":"${server.base}/m.onnx"}""")
        val r = downloader().downloadFile("clip", remote(body), dir())
        assertEquals(DownloadFailure.Net(NetError.HttpStatus(416)), failure(r))
        assertEquals(2, server.requests.size)
        assertNull(server.requests.last().headers["range"])
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun cancelDeletesTheWorkInProgress() {
        val body = bytes(400_000)
        server.serve("/m.onnx", body)
        var chunks = 0
        val r = downloader().downloadFile("clip", remote(body), dir(), stop = { if (chunks > 2) ModelDownloader.Stop.CANCEL else ModelDownloader.Stop.NONE }, onBytes = { chunks++ })
        assertEquals(DownloadFailure.Cancelled, failure(r))
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun pauseKeepsThePartForLaterAndTheNextRunFinishes() {
        val body = bytes(400_000)
        server.serve("/m.onnx", body)
        var chunks = 0
        val r = downloader().downloadFile("clip", remote(body), dir(), stop = { if (chunks > 2) ModelDownloader.Stop.PAUSE else ModelDownloader.Stop.NONE }, onBytes = { chunks++ })
        assertEquals(DownloadFailure.Paused, failure(r))
        assertTrue(File(dir(), "m.onnx.dl").isFile)
        assertTrue(File(dir(), "m.onnx.dl.json").isFile)
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertTrue(server.requests.last().headers["range"]!!.startsWith("bytes="))
        assertTrue(File(dir(), "m.onnx").readBytes().contentEquals(body))
    }

    @Test
    fun httpErrorsAreTypedAndOnlyTheTransientOnesAreRetryable() {
        server.status("/gone", 404)
        server.status("/down", 503)
        server.status("/slow", 429)
        val body = bytes(1000)
        fun code(path: String): NetError.HttpStatus = (failure(downloader().downloadFile("clip", remote(body, path = path), dir())) as DownloadFailure.Net).error as NetError.HttpStatus
        assertFalse(code("/gone").retryable)
        assertTrue(code("/down").retryable)
        assertTrue(code("/slow").retryable)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun withoutConsentTheServerIsNeverContacted() {
        val body = bytes(1000)
        server.serve("/m.onnx", body)
        val r = downloader(consent = false).downloadFile("clip", remote(body), dir())
        assertEquals(DownloadFailure.Net(NetError.ConsentRequired("clip")), failure(r))
        assertEquals(0, server.requests.size)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun aRedirectInsideTheAllowedHostIsFollowed() {
        val body = bytes(30_000)
        server.redirect("/m.onnx", "/real/m.onnx", 302)
        server.serve("/real/m.onnx", body)
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertEquals(listOf("/m.onnx", "/real/m.onnx"), server.requests.map { it.path })
    }

    @Test
    fun aRedirectToAHostOffTheListIsNotFollowed() {
        val body = bytes(30_000)
        // "localhost" is the same machine but not on the list: the hostname is what is checked.
        val other = FakeModelServer()
        try {
            other.serve("/steal", body)
            server.redirect("/m.onnx", "http://localhost:${other.base.substringAfterLast(':')}/steal", 302)
            val r = downloader().downloadFile("clip", remote(body), dir())
            assertEquals(DownloadFailure.Net(NetError.HostNotAllowed("localhost")), failure(r))
            assertEquals(0, other.requests.size)
        } finally {
            other.close()
        }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun notEnoughSpaceIsReportedBeforeAnyRequest() {
        val body = bytes(5_000_000)
        server.serve("/m.onnx", body)
        val r = downloader(free = 1_000_000).downloadFile("clip", remote(body), dir())
        val f = failure(r) as DownloadFailure.NoSpace
        assertEquals(1_000_000L, f.free)
        assertTrue(f.needed >= body.size)
        assertEquals(0, server.requests.size)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun aFileAlreadyInPlaceIsNotFetchedAgain() {
        val body = bytes(20_000)
        File(dir(), "m.onnx").writeBytes(body)
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertEquals(0, server.requests.size)
    }

    @Test
    fun aFileOfTheWrongSizeInPlaceIsReplaced() {
        val body = bytes(20_000)
        server.serve("/m.onnx", body)
        File(dir(), "m.onnx").writeBytes(body.copyOf(500))
        assertEquals(DownloadResult.Done, downloader().downloadFile("clip", remote(body), dir()))
        assertTrue(File(dir(), "m.onnx").readBytes().contentEquals(body))
    }

    @Test
    fun aModelWithSeveralFilesReportsOneProgressAndSkipsWhatIsThere() {
        val a = bytes(100_000, 1)
        val b = bytes(60_000, 2)
        val c = bytes(10_000, 3)
        server.serve("/a.bin", a)
        server.serve("/b.bin", b)
        server.serve("/c.bin", c)
        File(dir(), "c.bin").writeBytes(c)
        val files = listOf(remote(a, "a.bin"), remote(b, "b.bin"), remote(c, "c.bin"))
        val seen = ArrayList<Pair<Long, Long>>()
        assertEquals(DownloadResult.Done, downloader().downloadAll("clip", files, dir()) { done, total -> seen += done to total })
        assertTrue(seen.all { it.second == 170_000L })
        assertEquals(170_000L, seen.last().first)
        assertTrue(seen.zipWithNext().all { (x, y) -> y.first >= x.first })
        assertEquals(listOf("a.bin", "b.bin", "c.bin"), leftovers())
        assertEquals(listOf("/a.bin", "/b.bin"), server.requests.map { it.path })
    }

    @Test
    fun aFailureInTheSecondFileLeavesTheFirstInPlace() {
        val a = bytes(10_000, 1)
        val b = bytes(10_000, 2)
        server.serve("/a.bin", a)
        server.status("/b.bin", 404)
        val r = downloader().downloadAll("clip", listOf(remote(a, "a.bin"), remote(b, "b.bin")), dir())
        assertEquals(DownloadFailure.Net(NetError.HttpStatus(404)), failure(r))
        assertEquals(listOf("a.bin"), leftovers())
    }

    @Test
    fun aDownloadNeverWritesOutsideItsFolder() {
        val body = bytes(1000)
        server.serve("/m.onnx", body)
        val bad = RemoteFile("../escape.onnx", body.size.toLong(), sha(body), server.base + "/m.onnx")
        val r = downloader().downloadFile("clip", bad, dir())
        assertTrue(failure(r).toString(), failure(r) is DownloadFailure.Storage)
        assertFalse(File(tmp.root, "escape.onnx").exists())
        assertEquals(0, server.requests.size)
    }
}
