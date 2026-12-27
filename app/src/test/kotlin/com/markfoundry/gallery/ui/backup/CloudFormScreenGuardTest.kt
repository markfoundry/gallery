package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/** The form's fields never suggest or correct what is typed: a key ID or a bucket name is not a word, and a suggestion strip would keep a copy of it. */
class CloudFormScreenGuardTest {
    private val page = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/CloudSetupPage.kt" }.second)

    @Test
    fun everyPlainFieldOfTheFormTurnsCorrectionOffAndTheKeyIdIsOneOfThem() {
        val field = page.substring(page.indexOf("private fun Field("))
        assertTrue(field.substring(0, field.indexOf("\n}\n")).contains("autoCorrectEnabled = false"))
        assertTrue("the key ID uses it", page.contains("""Field("Key ID", keyId,"""))
        val keyIdField = page.substringAfter("""Field("Key ID", keyId,""").substringBefore("\n")
        assertTrue("and a keyboard that shows no suggestions and learns nothing: $keyIdField", keyIdField.contains("keyboard = KeyboardType.Password"))
    }

    @Test
    fun theSecretFieldIsAPasswordKeyboard() {
        val at = page.indexOf("\"Application key\"")
        assertTrue(at > 0)
        val secret = page.substring(at, at + 300)
        assertTrue(secret.contains("keyboard = KeyboardType.Password"))
    }
}
