package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/** The form's fields never suggest or correct what is typed: a key ID or a bucket name is not a word, and a suggestion strip would keep a copy of it. */
class CloudFormScreenGuardTest {
    private val page = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/CloudSetupPage.kt" }.second)

    /** The line that closes a multi-line call, at whatever indentation it has. */
    private val callEnd = Regex("\n\\s*\\)\n")

    @Test
    fun everyPlainFieldOfTheFormTurnsCorrectionOffAndTheKeyIdIsOneOfThem() {
        val field = page.substring(page.indexOf("private fun Field("))
        assertTrue(field.substring(0, field.indexOf("\n}\n")).contains("autoCorrectEnabled = false"))
        // The labels say what the provider calls the keys (CloudText.keyIdLabel), so the pin is the call and not a literal.
        assertTrue("the key ID uses it", page.contains("CloudText.keyIdLabel(provider), keyId,"))
        val keyIdField = page.substringAfter("CloudText.keyIdLabel(provider), keyId,").split(callEnd).first()
        assertTrue("and a keyboard that shows no suggestions and learns nothing: $keyIdField", keyIdField.contains("keyboard = KeyboardType.Password"))
    }

    @Test
    fun theSecretFieldIsAPasswordKeyboard() {
        val at = page.indexOf("CloudText.secretLabel(provider), secret,")
        assertTrue(at > 0)
        val secret = page.substring(at).split(callEnd).first()
        assertTrue(secret.contains("keyboard = KeyboardType.Password"))
    }

    @Test
    fun backEndsTheSetupThatIsRunningInsteadOfWaitingForTheBucket() {
        val back = page.substringAfter("fun back() {").substringBefore("\n    }\n")
        assertTrue("Back is not ignored while busy: $back", !back.contains("if (busy) return"))
        // The step that is running is cancelled (its connection is closed); one that already began to keep its secrets finishes first.
        assertTrue(back, back.contains("if (busy && attempt?.cancel() == false) return"))
        assertTrue("the Test connection that is running is cancelled too: $back", back.contains("testing?.cancel()"))
        assertTrue(back, back.contains("pending?.discard()"))
        val leaving = page.substringAfter("onDispose {").substringBefore("\n        }\n")
        assertTrue("leaving the page cancels the Test connection: $leaving", leaving.contains("testing?.cancel()"))
        assertTrue("the Test connection is started with the cancel Back holds", page.contains("flow.look(ok, consent = true, cancel = stop)") && page.contains("testing = stop"))
    }
}
