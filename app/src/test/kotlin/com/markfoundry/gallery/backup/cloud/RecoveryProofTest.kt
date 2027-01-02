@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.ui.backup.CloudText
import com.markfoundry.gallery.ui.backup.RecoveryText
import com.markfoundry.gallery.vault.DeviceKey
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.engine.CodeVerdict
import com.markfoundry.sealedbucket.backup.cloud.engine.KeptCode
import com.markfoundry.sealedbucket.backup.cloud.engine.keptCode
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The check that the user holds a copy of the recovery code: the last four characters, or all of it, compared with the code the phone has sealed. */
class RecoveryProofTest {
    @get:Rule val tmp = TemporaryFolder()
    private val code = CoreKit.newCode()
    private val place = "cloud:s3.example.com/bucket-name/"

    /** What [typed] is to both: the engine through a repository over the same sealed file, and the Kotlin oracle. */
    private fun both(phone: Phone, typed: String, at: String = place): Pair<CodeVerdict, CodeVerdict> =
        SavedCode.check(phone.repository, typed, at) to KotlinRecoveryProof.check(phone.file, typed, at)

    private fun both(verdict: CodeVerdict) = verdict to verdict

    private fun assertAccepted(accepted: Boolean, typed: List<String>) {
        val phone = phoneStore()
        val want = both(if (accepted) CodeVerdict.RIGHT else CodeVerdict.WRONG)
        for (text in typed) {
            assertEquals("[$text]", accepted, KotlinRecoveryProof.accepts(code, text))
            assertEquals("[$text]", want, both(phone, text))
        }
    }

    @Test
    fun theLastFourAreAcceptedHoweverTheyAreTyped() {
        val tail = code.lastFour
        assertAccepted(true, listOf(tail, tail.lowercase(), " ${tail.lowercase()} ", tail.replace('0', 'O').replace('1', 'l'), "${tail.take(2)}-${tail.drop(2)}"))
    }

    @Test
    fun theWholeCodeIsAcceptedHoweverItIsTypedOrPasted() {
        val whole = code.text
        assertAccepted(true, listOf(whole, whole.lowercase(), whole.replace("-", " "), whole.replace("-", ""), whole.replace('0', 'O').replace('1', 'I') + "\r\n", whole.groupsPerLine()))
    }

    @Test
    fun anythingElseIsRefused() {
        val groups = code.groups
        val wrong = (if (groups.last().first() == 'A') "B" else "A") + groups.last().drop(1)
        assertAccepted(
            false,
            listOf(
                "", "   ", groups.first(), groups[3], wrong, groups.last().dropLast(1), groups.last() + "0",
                code.text.dropLast(1), code.text + "0", wrong.let { groups.dropLast(1).joinToString("") + it },
                CoreKit.newCode().text, CoreKit.newCode().lastFour.let { if (it == groups.last()) "ZZZZ" else it },
                fullWidth(groups.last()),
            ),
        )
    }

    /** The comparison is the engine's (its own tests hold it to constant time): the app's file has none of its own and opens nothing itself. */
    @Test
    fun theAppComparesAndOpensNothingItself() {
        val text = SourceScan.code(SourceScan.appFiles().first { it.first == "backup/cloud/RecoveryProof.kt" }.second)
        assertTrue(text.contains("repository.checkCode(typed, place)") && text.contains("keptCode()"))
        assertFalse(text, Regex("""CloudSecrets|\.load\(\)|master|==|\.equals\(|isEqual|contentEquals|startsWith|endsWith""").containsMatchIn(text))
        assertFalse("nothing is stored or logged", text.contains("Log.") || text.contains("filesDir") || text.contains("SharedPreferences"))
    }

    // ---------------------------------------------------------------------------------------------------- the sealed code

    private class Phone(val file: CloudSecrets, val repository: Repository)

    private fun phoneStore(key: DeviceKey = FakeDeviceKey(), saveFor: String? = place): Phone {
        val folder = tmp.newFolder()
        val file = CloudSecrets(File(folder, CloudStores.SECRETS_FILE), key)
        if (saveFor != null) file.save("key-id-value", "app-key-value", code, CloudRepo.newMaster(), saveFor)
        return Phone(file, CloudSession.repository({ CloudConfig() }, folder, tmp.newFolder(), key))
    }

    @Test
    fun theTypedCopyIsComparedWithTheCodeReadFromTheSealedFileAtThatMoment() {
        val s = phoneStore()
        assertEquals(both(CodeVerdict.RIGHT), both(s, code.lastFour))
        assertEquals(both(CodeVerdict.RIGHT), both(s, code.text))
        assertEquals(both(CodeVerdict.WRONG), both(s, "ZZZZ"))
        assertEquals(both(CodeVerdict.WRONG), both(s, CoreKit.newCode().text))
        assertEquals(code.text, (s.repository.keptCode() as KeptCode.Ok).code.text)
    }

    @Test
    fun thereIsNothingToCheckWhenTheCodeIsNotOnThePhoneForThisDestination() {
        assertEquals("no file", both(CodeVerdict.NO_CODE), both(phoneStore(saveFor = null), code.lastFour))
        assertEquals("keys of another destination", both(CodeVerdict.NO_CODE), both(phoneStore(), code.lastFour, "cloud:s3.example.com/other-bucket/"))
    }

    /** Kotlin cannot tell this from no file; the engine can, and the words then claim neither a wrong code nor a lost one. */
    @Test
    fun aKeystoreKeyThatIsGoneIsAFileThatDidNotOpen() {
        val key = FakeDeviceKey()
        val lost = phoneStore(key)
        key.lose()
        assertEquals(CodeVerdict.UNREADABLE to CodeVerdict.NO_CODE, both(lost, code.lastFour))
        assertEquals(KeptCode.Unreadable, lost.repository.keptCode())
        assertEquals(RecoveryText.CHECK_UNREADABLE, RecoveryText.problem(CodeVerdict.UNREADABLE))
        assertEquals(RecoveryText.CODE_UNREADABLE, RecoveryText.noCode(KeptCode.Unreadable))
    }

    @Test
    fun aFileFromABuildThatNamedNoDestinationIsStillChecked() {
        assertEquals(both(CodeVerdict.RIGHT), both(phoneStore(saveFor = ""), code.lastFour))
        assertEquals(both(CodeVerdict.WRONG), both(phoneStore(saveFor = ""), "ZZZZ"))
    }

    /** A key that is gone for good stays "unreadable": trying again is not the only way said. */
    @Test
    fun aKeyThatStaysUnreadableHasAWayOut() {
        for (words in listOf(RecoveryText.CHECK_UNREADABLE, RecoveryText.CODE_UNREADABLE)) {
            assertTrue(words, words.contains("whole code") && words.indexOf("Stop using") in 0 until words.indexOf("set the backup up again"))
        }
    }

    @Test
    fun eachAnswerHasItsOwnWords() {
        assertNull(RecoveryText.problem(CodeVerdict.RIGHT))
        assertEquals(CodeVerdict.entries.size - 1, CodeVerdict.entries.mapNotNull(RecoveryText::problem).toSet().size)
        val kept = listOf(null, KeptCode.NoCode, KeptCode.Unreadable, KeptCode.Unavailable)
        assertEquals(kept.size, kept.map(RecoveryText::noCode).toSet().size)
        assertTrue(RecoveryText.noCode(KeptCode.Unavailable).startsWith(CloudText.FORMAT_UNAVAILABLE_TITLE))
    }

    /** The same letters as full-width forms: they look like the code and are not it. */
    private fun fullWidth(text: String): String = text.map { (it.code + 0xFEE0).toChar() }.joinToString("")

    /** The whole code as a pasted note: four groups on two lines. */
    private fun String.groupsPerLine(): String = split("-").chunked(4).joinToString("\n") { it.joinToString(" ") }
}
