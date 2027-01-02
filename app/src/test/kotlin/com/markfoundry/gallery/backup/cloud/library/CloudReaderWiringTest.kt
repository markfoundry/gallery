@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.S3Client
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** How the session wires the reader's tries (the package's Repository.reader, which the app's visit reaches through Repository.library with a Context, so both are read). */
class CloudReaderWiringTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }

    @After
    fun stop() = rig.close()

    private fun code(file: String) = SourceScan.code(SourceScan.files().first { it.first == file }.second)

    /** The body of `fun [name](` in [text], which must be there: a missing one would leave a check reading the whole file. */
    private fun body(text: String, name: String): String {
        val at = text.indexOf("fun $name(")
        assertTrue("fun $name( is there", at >= 0)
        val open = text.indexOf('{', SourceScan.close(text, text.indexOf('(', at)))
        return text.substring(at, SourceScan.close(text, open) + 1)
    }

    /** How often [what] is in [text]: a scan that names the number cannot pass on a file that no longer holds the code. */
    private fun count(text: String, what: String) = Regex(Regex.escape(what)).findAll(text).count()

    @Test
    fun theSessionAsksForTheInteractiveTriesAndThePhonesSessionPassesThemOn() {
        val asked = ArrayList<Int>()
        val keys = com.markfoundry.sealedbucket.backup.cloud.CloudKeys(rig.master)
        CloudReader({ stop, tries -> asked += tries; rig.s3() }, keys, rig.code.copy(), "s", "t", { Link.UNMETERED }).use { it.newReads() }
        assertEquals(listOf(2, 2), asked)
        // The session is the Kotlin oracle's KotlinRepository.reader (RepositoryReaderTest runs it); the app's visit needs a Context, so both are read here.
        // Its body is Repository.session, which Free up space's checkReader shares (the same session with no share writer).
        val repo = SourceScan.code(SourceScan.oracle("backup/cloud/KotlinRepository.kt"))
        assertEquals("the screens' reader is the shared session", 1, count(body(repo, "reader"), "= session(scope, link, Reader::Cannot)"))
        val made = body(repo, "<T> session")
        assertEquals("the tries the reader asks for reach each client's S3Client", 1, count(made, "to.prefix, stop, maxTries = tries, log = host.log, clock = BucketClock(host.elapsedMs))"))
        assertEquals("the reader is closed with the screen's scope", 1, count(made, "reader.closeWith(job)"))
        assertEquals("a visit's sessions are the repository's", 1, count(repo, "fun libraryParts(parts: LibraryHost): LibraryParts = caches.parts(parts, ::reader)"))
        assertEquals("the phone's visit is the package's, over the run's repository (folders, key, consent)", 1, count(code("ui/cloudlib/PhoneLibrary.kt"), "CloudSession.phoneRepository(context).library(phoneLibraryHost(context))"))
    }
}
