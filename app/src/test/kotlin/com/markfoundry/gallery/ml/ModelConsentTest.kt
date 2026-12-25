package com.markfoundry.gallery.ml

import com.markfoundry.gallery.settings.AppSettings
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelConsentTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun everythingIsOffByDefault() {
        val c = ModelConsent()
        assertFalse(c.allowAll)
        assertFalse(c.mobileData)
        assertTrue(c.models.isEmpty())
        for (m in ModelCatalog.all) assertFalse(m.id, c.allows(m.id))
        assertFalse(c.allows("anything"))
    }

    @Test
    fun acceptingTheSheetAllowsThatModelOnly() {
        val c = ModelConsent().accept("clip-vit-b32")
        assertTrue(c.allows("clip-vit-b32"))
        assertFalse(c.allows("ppocr-v4"))
        assertFalse(c.allowAll)
        assertFalse(c.revoke("clip-vit-b32").allows("clip-vit-b32"))
    }

    @Test
    fun allowAllIsAnExplicitSeparateChoiceAndOffMeansAskAgainForEverything() {
        val all = ModelConsent().withAllowAll(true)
        assertTrue(all.allows("u2netp"))
        assertTrue(all.allows("clip-vit-b32"))
        val off = ModelConsent().accept("clip-vit-b32").withAllowAll(true).withAllowAll(false)
        assertFalse(off.allowAll)
        // Switching it off withdraws the earlier permissions too, so "off" always means "ask first".
        assertEquals(emptySet<String>(), off.models)
        assertFalse(off.allows("clip-vit-b32"))
    }

    @Test
    fun mobileDataIsItsOwnSwitchAndOffByDefault() {
        assertTrue(ModelConsent().withMobileData(true).mobileData)
        assertFalse(ModelConsent().withMobileData(true).withMobileData(false).mobileData)
        assertFalse(ModelConsent().withAllowAll(true).mobileData)
    }

    @Test
    fun itRoundTripsThroughJson() {
        val c = ModelConsent().accept("a").accept("b").withMobileData(true)
        assertEquals(c, ModelConsent.fromJson(c.toJson()))
        val all = ModelConsent().withAllowAll(true)
        assertEquals(all, ModelConsent.fromJson(all.toJson()))
        assertEquals(1, JSONObject(c.toJson()).getInt("version"))
    }

    @Test
    fun anythingUnreadableMeansNoConsent() {
        for (text in listOf("", "nonsense", "[]", "{}", """{"version":1,"allowAll":"yes","models":"x"}""", """{"version":1,"models":[1,null,{}]}""")) {
            val c = ModelConsent.fromJson(text)
            assertFalse(text, c.allowAll)
            assertEquals(text, emptySet<String>(), c.models)
            assertFalse(text, c.mobileData)
        }
    }

    @Test
    fun theStoreWritesDurablyAndReadsItBack() {
        val file = File(tmp.root, "model-consent.json")
        val store = ModelConsentStore(file)
        assertEquals(ModelConsent(), store.flow.value)
        assertFalse(file.exists())
        store.update { it.accept("clip-vit-b32") }
        assertTrue(ModelConsentStore(file).flow.value.allows("clip-vit-b32"))
        store.update { it.withMobileData(true) }
        assertTrue(ModelConsentStore(file).flow.value.mobileData)
        assertEquals(listOf("model-consent.json"), tmp.root.list()!!.toList())
    }

    @Test
    fun aDamagedFileIsKeptAsideAndConsentIsOff() {
        val file = File(tmp.root, "model-consent.json")
        file.writeText("{{ not json")
        val store = ModelConsentStore(file)
        assertEquals(ModelConsent(), store.flow.value)
        assertTrue(File(tmp.root, "model-consent.json.bak").isFile)
    }

    @Test
    fun aFileFromANewerVersionIsReadButNeverWritten() {
        val file = File(tmp.root, "model-consent.json")
        val text = """{"version":9,"allowAll":false,"mobileData":false,"models":["clip-vit-b32"],"future":true}"""
        file.writeText(text)
        val store = ModelConsentStore(file)
        assertTrue(store.flow.value.allows("clip-vit-b32"))
        store.update { it.revoke("clip-vit-b32") }
        assertFalse(store.flow.value.allows("clip-vit-b32"))
        assertEquals(text, file.readText())
    }

    @Test
    fun consentIsNotPartOfTheSettingsFileSoARestoredBackupCannotTurnDownloadsOn() {
        val json = JSONObject(AppSettings().toJson())
        for (key in listOf("allowAll", "mobileData", "models", "modelConsent", "allowModelDownloads", "downloadOnMobileData")) assertFalse(key, json.has(key))
        assertNull(json.optJSONArray("models"))
    }
}
