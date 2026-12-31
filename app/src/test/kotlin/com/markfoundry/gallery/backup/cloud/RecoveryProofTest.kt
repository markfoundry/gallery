@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.vault.DeviceKey
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The check that the user holds a copy of the recovery code: the last four characters, or all of it, compared with the code the phone has sealed. */
class RecoveryProofTest {
    @get:Rule val tmp = TemporaryFolder()
    private val code = CoreKit.newCode()
    private val place = "cloud:s3.example.com/bucket-name/"

    @Test
    fun theLastFourAreAcceptedHoweverTheyAreTyped() {
        val tail = code.lastFour
        for (typed in listOf(tail, tail.lowercase(), " ${tail.lowercase()} ", tail.replace('0', 'O').replace('1', 'l'), "${tail.take(2)}-${tail.drop(2)}")) {
            assertTrue("[$typed]", RecoveryProof.accepts(code, typed))
        }
    }

    @Test
    fun theWholeCodeIsAcceptedHoweverItIsTypedOrPasted() {
        val whole = code.text
        for (typed in listOf(whole, whole.lowercase(), whole.replace("-", " "), whole.replace("-", ""), whole.replace('0', 'O').replace('1', 'I') + "\r\n", whole.groupsPerLine())) {
            assertTrue("[$typed]", RecoveryProof.accepts(code, typed))
        }
    }

    @Test
    fun anythingElseIsRefused() {
        val groups = code.groups
        val wrong = (if (groups.last().first() == 'A') "B" else "A") + groups.last().drop(1)
        val refused = listOf(
            "", "   ", groups.first(), groups[3], wrong, groups.last().dropLast(1), groups.last() + "0",
            code.text.dropLast(1), code.text + "0", wrong.let { groups.dropLast(1).joinToString("") + it },
            CoreKit.newCode().text, CoreKit.newCode().lastFour.let { if (it == groups.last()) "ZZZZ" else it },
            fullWidth(groups.last()),
        )
        for (typed in refused) assertFalse("[$typed]", RecoveryProof.accepts(code, typed))
    }

    @Test
    fun theComparisonIsInConstantTimeAndKeepsNoCopyOfTheCode() {
        val text = SourceScan.code(SourceScan.appFiles().first { it.first == "backup/cloud/RecoveryProof.kt" }.second)
        val proof = text.substringAfter("object RecoveryProof").substringBefore("object SavedCode")
        assertTrue("byte arrays compared with MessageDigest.isEqual: $proof", proof.contains("MessageDigest.isEqual(") && proof.indexOf("isEqual(") != proof.lastIndexOf("isEqual("))
        assertFalse("never a String comparison that stops at the first difference: $proof", Regex("""==|\.equals\(|startsWith|endsWith|contentEquals""").containsMatchIn(proof.substringAfter("fun accepts(")))
        assertTrue("the arrays made for the comparison are zeroed", Regex("""finally\s*\{[^}]*want\.fill\(0\)[^}]*\}""").containsMatchIn(proof))
    }

    // ---------------------------------------------------------------------------------------------------- the sealed code

    private fun phoneStore(key: DeviceKey = FakeDeviceKey(), saveFor: String? = place): CloudSecrets {
        val file = CloudSecrets(File(tmp.newFolder(), "sealed.bin"), key)
        if (saveFor != null) file.save("key-id-value", "app-key-value", code, CloudRepo.newMaster(), saveFor)
        return file
    }

    @Test
    fun theTypedCopyIsComparedWithTheCodeReadFromTheSealedFileAtThatMoment() {
        val s = phoneStore()
        assertEquals(SavedCode.Verdict.Right, SavedCode.check(s, code.lastFour, place))
        assertEquals(SavedCode.Verdict.Right, SavedCode.check(s, code.text, place))
        assertEquals(SavedCode.Verdict.Wrong, SavedCode.check(s, "ZZZZ", place))
        assertEquals(SavedCode.Verdict.Wrong, SavedCode.check(s, CoreKit.newCode().text, place))
    }

    @Test
    fun thereIsNothingToCheckWhenTheCodeIsNotOnThePhoneForThisDestination() {
        assertEquals("no file", SavedCode.Verdict.NoCode, SavedCode.check(phoneStore(saveFor = null), code.lastFour, place))
        val key = FakeDeviceKey()
        val lost = phoneStore(key)
        key.lose()
        assertEquals("a Keystore key that is gone", SavedCode.Verdict.NoCode, SavedCode.check(lost, code.lastFour, place))
        assertEquals("keys of another destination", SavedCode.Verdict.NoCode, SavedCode.check(phoneStore(), code.lastFour, "cloud:s3.example.com/other-bucket/"))
    }

    @Test
    fun aFileFromABuildThatNamedNoDestinationIsStillChecked() {
        assertEquals(SavedCode.Verdict.Right, SavedCode.check(phoneStore(saveFor = ""), code.lastFour, place))
        assertEquals(SavedCode.Verdict.Wrong, SavedCode.check(phoneStore(saveFor = ""), "ZZZZ", place))
    }

    @Test
    fun theCodeAndTheMasterKeyThatComeWithItAreZeroedWhateverTheAnswer() {
        val text = SourceScan.code(SourceScan.appFiles().first { it.first == "backup/cloud/RecoveryProof.kt" }.second)
        val saved = text.substringAfter("object SavedCode")
        val check = saved.substringAfter("fun check(store").substringBefore("fun check(context")
        assertTrue("the master key goes at once: $check", check.contains("master.fill(0)"))
        assertTrue("and the code with it", check.contains("code.wipe()"))
        assertTrue("in a finally, so a throw does not skip it: $check", Regex("""finally\s*\{[^}]*master\.fill\(0\)[^}]*code\.wipe\(\)""").containsMatchIn(check))
        assertTrue("the key that comes with a shown code is zeroed before the code is handed on: $saved", saved.substringAfter("fun read(").contains("saved.master.fill(0)"))
        assertFalse("nothing is stored or logged", saved.contains("Log.") || saved.contains("filesDir") || saved.contains("SharedPreferences"))
    }

    /** The same letters as full-width forms: they look like the code and are not it. */
    private fun fullWidth(text: String): String = text.map { (it.code + 0xFEE0).toChar() }.joinToString("")

    /** The whole code as a pasted note: four groups on two lines. */
    private fun String.groupsPerLine(): String = split("-").chunked(4).joinToString("\n") { it.joinToString(" ") }
}
