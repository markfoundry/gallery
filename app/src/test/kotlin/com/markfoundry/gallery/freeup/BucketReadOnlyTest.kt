package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F1 never writes to the bucket (sealed-bucket/spec/CLOUD_DELETE.md section 11): a scan of every file of Free up space and of the package's check
 * for it. No call there can put, delete, erase, upload or tombstone anything, and the bucket's reads it makes are the four that only
 * read (CopyCheckTest holds the same at run time: the fake bucket sees GET and HEAD only). The package is imported in one app file.
 */
class BucketReadOnlyTest {
    private val files = SourceScan.files().toMap()

    private fun code(rel: String): String = SourceScan.code(files.getValue(rel))

    /** Every Free up space file of the app, the bucket's words, and the package's check. */
    private val f1 = files.keys.filter { it.startsWith("freeup/") } + listOf("ui/freeup/BucketText.kt", "backup/cloud/library/CopyCheck.kt")

    @Test
    fun nothingInFreeUpSpaceCanWriteDeleteOrTombstoneInTheBucket() {
        assertTrue("the check is there", "backup/cloud/library/CopyCheck.kt" in files)
        // Also what could reach a writer: the backup's target, a setup, links and their writer, and the session that carries one.
        val writes = Regex(
            """\b(putObject|putMarker|putHead|putChunk|uploadPart|uploadMemory|deleteObject|deleteObjects|erase\w*|tombstone\w*|Tombstone\w*|Removals|BucketBackupTarget|CloudSetup|ShareCreator|SealedStore|S3Client|setReconciled|abortFailed""" +
                """|backupTarget|CloudBackup|ShareTools|ShareSigning|writer|Reader\.Ready)\b|\bCloudSession\.(target|setup)\b|\.links\b|\.share\b|\.backup\(""",
        )
        for (rel in f1) {
            // The check reads the tombstones of the list (the parsed segment's `tombstones`, and its own map of them): that one word is a read.
            // Making one (`Tombstone(`), a writer of them or an erase is still found.
            val found = writes.findAll(code(rel)).map { it.value }.filterNot { rel == "backup/cloud/library/CopyCheck.kt" && it == "tombstones" }.toList()
            assertEquals(rel, emptyList<String>(), found)
            assertEquals("$rel: nothing here makes a tombstone", 0, Regex("""\bTombstone\s*\(""").findAll(code(rel)).count())
        }
        // The check on a phone is the engine's (what it may send is pinned in Rust, over the same fake bucket). What follows is its Kotlin oracle.
        // The check's own calls on the bucket: list, get, a ranged get and a head, and the marker. Nothing else of the reads is named.
        val check = SourceScan.code(SourceScan.oracle("backup/cloud/library/KotlinCopyCheck.kt"))
        val reads = Regex("""reads\.(\w+)\(""").findAll(check).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("marker", "list", "get", "getRanged", "head"), reads)
        // The reads it makes are BucketReads': none of them sends anything but a GET or a HEAD.
        val reader = SourceScan.code(SourceScan.oracle("backup/cloud/library/CloudReader.kt"))
        val bucketReads = reader.substring(reader.indexOf("class BucketReads"))
        val sent = Regex("""s3\.(\w+)\(""").findAll(bucketReads.substring(0, bucketReads.indexOf("\n}"))).map { it.groupValues[1] }.toSet()
        assertTrue(sent.toString(), sent.all { it in setOf("get", "getRanged", "list", "listAll", "head", "getMarker", "getKeyObject", "cancel") })
    }

    @Test
    fun theChecksSessionIsTheOneWithNoWriter() {
        // The Kotlin check opens KotlinRepository.checkReader, never KotlinRepository.reader (whose session carries ShareTools and its PUT writer).
        val check = SourceScan.code(SourceScan.oracle("backup/cloud/library/KotlinCopyCheck.kt"))
        assertEquals(2, Regex("""\(repository as KotlinRepository\)\.checkReader\(""").findAll(check).count())
        assertTrue(Regex("""\.reader\(""").findAll(check).none())
        val repo = SourceScan.code(SourceScan.oracle("backup/cloud/KotlinRepository.kt"))
        val checkReader = repo.substring(repo.indexOf("internal fun checkReader("), repo.indexOf("private fun <T> session("))
        assertTrue(checkReader, Regex("""\b(ShareTools|ShareSigning|writer|put|client)\b""").findAll(checkReader).none())
        // What the session hands on is the reader, whose public reads are GET and HEAD only (CloudReaderTest).
        assertTrue(checkReader.contains("CheckReader.Ready(reader)"))
    }

    @Test
    fun theCloudPackageIsImportedByOneFreeUpFileOnly() {
        // Any of it (the package's, in its own namespace, and the app's own cloud code such as the restore's scheduler): BucketCopies alone names it.
        val pkg = Regex("""^import com\.markfoundry\.(sealedbucket|gallery)\.backup\.cloud\.""", RegexOption.MULTILINE)
        val importing = files.keys.filter { (it.startsWith("freeup/") || it.startsWith("ui/freeup/")) && pkg.containsMatchIn(code(it)) }
        assertEquals(listOf("freeup/BucketCopies.kt"), importing)
    }

    @Test
    fun theOnlyRemovalIsTheSystemTrashAskedThroughTheRequests() {
        // Guard 7: nothing in Free up space deletes a file or empties Trash; the requests are Trash and Restore (BucketMoverTest).
        val deletes = Regex("""\b(createDeleteRequest|contentResolver\.delete|resolver\.delete|deleteDocument|emptyTrash|IS_TRASHED\s*=\s*0)\b""")
        for (rel in files.keys.filter { it.startsWith("freeup/") }) assertEquals(rel, emptyList<String>(), deletes.findAll(code(rel)).map { it.value }.toList())
    }
}
