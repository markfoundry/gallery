package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.ui.backup.CodeAccess.Ask
import com.markfoundry.gallery.ui.backup.CodeAccess.Next
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who may see the recovery code on Back up photos, and the guard that closes it when the app is left. */
class CodeAccessTest {
    @Test
    fun aPhoneWithAScreenLockAsksForItBeforeAnythingOpens() {
        assertEquals(Next.ConfirmLock, CodeAccess.onAsk(Ask.SHOW, deviceSecure = true))
        assertEquals(Next.ConfirmLock, CodeAccess.onAsk(Ask.CHECK, deviceSecure = true))
    }

    @Test
    fun aPhoneWithNoScreenLockNeverShowsTheCodeButStillLetsTheUserTypeACopy() {
        assertEquals(Next.NeedsLock, CodeAccess.onAsk(Ask.SHOW, deviceSecure = false))
        assertEquals("typing proves the user holds a copy and reveals nothing", Next.Type, CodeAccess.onAsk(Ask.CHECK, deviceSecure = false))
    }

    @Test
    fun onlyAConfirmedLockOpensWhatItWasAskedFor() {
        assertEquals(Ask.SHOW, CodeAccess.onLockResult(Ask.SHOW, confirmed = true))
        assertEquals(Ask.CHECK, CodeAccess.onLockResult(Ask.CHECK, confirmed = true))
        assertNull("a cancelled or failed confirmation", CodeAccess.onLockResult(Ask.SHOW, confirmed = false))
        assertNull("a result nobody asked for (the screen was rebuilt meanwhile)", CodeAccess.onLockResult(null, confirmed = true))
    }

    @Test
    fun theReminderShowsForABucketWhoseCodeIsOnThePhoneUntilTheCheckIsDone() {
        val todo = CloudConfig()
        assertTrue(CodeAccess.reminderShown(isCloud = true, keyRead = true, configRead = true, config = todo))
        assertFalse("done", CodeAccess.reminderShown(true, true, true, todo.copy(codeConfirmed = true)))
        assertFalse("a drive has no recovery code", CodeAccess.reminderShown(false, true, true, todo))
        assertFalse("no code on the phone to compare with", CodeAccess.reminderShown(true, false, true, todo))
        assertFalse("not read yet: no flash for a user who is done", CodeAccess.reminderShown(true, null, true, todo))
        assertFalse("the settings are not read yet", CodeAccess.reminderShown(true, true, false, todo))
    }

    @Test
    fun aCopyIsWorthCheckingOnlyAsTheLastFourOrAllOfTheCode() {
        val whole = CoreKit.newCode().text
        assertTrue(CodeAccess.canCheck("ab12"))
        assertTrue(CodeAccess.canCheck(" a-b 12 "))
        assertTrue(CodeAccess.canCheck(whole))
        assertTrue(CodeAccess.canCheck(whole.lowercase().replace("-", " ")))
        for (typed in listOf("", "abc", "abcde", whole.dropLast(1), whole + "1")) assertFalse("[$typed]", CodeAccess.canCheck(typed))
    }

    @Test
    fun theCodeDialogOpensInOnePlaceOnlyTheLockResultOfTheAskThatBeganIt() {
        val page = SourceScan.code(SourceScan.appFiles().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertEquals("showCode is set to true once: $page", 1, Regex("""showCode\s*=\s*true""").findAll(page).count())
        val handler = page.substringAfter("val lock = rememberLauncherForActivityResult(").substringBefore("val overview")
        assertTrue("and it is in the lock launcher's answer: $handler", Regex("""showCode\s*=\s*true""").containsMatchIn(handler))
        assertTrue("answered by the rule: $handler", handler.contains("CodeAccess.onLockResult(") && handler.contains("Activity.RESULT_OK"))
        assertFalse("the code's state is not saved across a rebuilt screen", Regex("""rememberSaveable[^\n]*(showCode|checkCode|asked)""").containsMatchIn(page))
    }

    @Test
    fun theGuardClosesTheCodeWhenTheAppLeavesTheFront() {
        val clock = Clock()
        val guard = CodeViewGuard(clock::now)
        assertTrue(guard.stopped())
        assertFalse("nothing left, nothing to close", guard.started())
    }

    @Test
    fun leavingToSaveOrPrintKeepsTheCodeForAWhileAndNoLonger() {
        val clock = Clock()
        val guard = CodeViewGuard(clock::now, awayLimitMs = 1000)
        guard.leavingOnPurpose()
        assertFalse("the picker comes in front", guard.stopped())
        clock.at = 900
        assertFalse("back in time", guard.started())
        assertTrue("the next time the app leaves, the promise is spent", guard.stopped())

        guard.leavingOnPurpose()
        assertFalse(guard.stopped())
        clock.at = 5000
        assertTrue("away for too long", guard.started())
    }

    @Test
    fun aPromiseToComeBackThatWasNeverKeptDoesNotKeepTheCodeOpenLater() {
        val clock = Clock()
        val guard = CodeViewGuard(clock::now, awayLimitMs = 1000)
        guard.leavingOnPurpose()
        clock.at = 1001
        assertTrue("the picker never opened, and the phone is put down later", guard.stopped())
    }

    @Test
    fun aPrintThatDidNotStartGivesTheAllowanceBack() {
        val clock = Clock()
        val guard = CodeViewGuard(clock::now, awayLimitMs = 1000)
        guard.leavingOnPurpose()
        guard.stayed()
        clock.at = 10
        assertTrue("nothing came in front, so leaving now is leaving", guard.stopped())
        val actions = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/RecoverySheetActions.kt" }.second)
        assertTrue("a print that fails to start calls it", Regex("""if \(!RecoverySheetPrint\.print\([^\n]*\{\s*guard\?\.stayed\(\)""").containsMatchIn(actions))
    }

    private class Clock(var at: Long = 0) {
        fun now() = at
    }
}
