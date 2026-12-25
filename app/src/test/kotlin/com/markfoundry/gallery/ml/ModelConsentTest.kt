package com.markfoundry.gallery.ml

import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SettingsBackup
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

    /** Delete takes the permission with the files: opening the feature again asks on the sheet (`ModelDownloads.request` raises it when `allows` is false). */
    @Test
    fun deletingAModelWithdrawsItsPermissionAndTheNextRequestAsks() {
        for (m in ModelCatalog.all) {
            val allowed = ModelConsent().accept(m.consentKey)
            assertTrue(m.id, allowed.allows(m.consentKey))
            val after = allowed.afterDelete(m)
            assertFalse("${m.id}: a request after Delete must ask again", after.allows(m.consentKey))
        }
    }

    @Test
    fun deletingOneModelLeavesTheOthersPermissionsAndTheSwitchesAlone() {
        val c = ModelConsent().accept(ModelCatalog.CLIP.consentKey).accept(ModelCatalog.OCR.consentKey).accept(ModelCatalog.CUTOUT.consentKey).withMobileData(true)
        val after = c.afterDelete(ModelCatalog.CUTOUT)
        assertFalse(after.allows(ModelCatalog.CUTOUT.consentKey))
        assertTrue(after.allows(ModelCatalog.CLIP.consentKey))
        assertTrue(after.allows(ModelCatalog.OCR.consentKey))
        assertTrue(after.mobileData)
        // "Allow model downloads" is the user's own master switch: Delete does not turn it off.
        val master = ModelConsent().withAllowAll(true).afterDelete(ModelCatalog.CUTOUT)
        assertTrue(master.allowAll)
        assertTrue(master.allows(ModelCatalog.CUTOUT.consentKey))
    }

    @Test
    fun theWithdrawalReachesTheDiskSoItSurvivesARestart() {
        val file = File(tmp.root, "model-consent.json")
        val store = ModelConsentStore(file)
        store.update { it.accept(ModelCatalog.CUTOUT.consentKey) }
        assertTrue(ModelConsentStore(file).flow.value.allows(ModelCatalog.CUTOUT.consentKey))
        store.update { it.afterDelete(ModelCatalog.CUTOUT) }
        assertFalse(ModelConsentStore(file).flow.value.allows(ModelCatalog.CUTOUT.consentKey))
    }

    /** ModelRuntime needs Android, so the one line that matters is read from the source: Delete must withdraw the permission. */
    @Test
    fun theRuntimesDeleteWithdrawsThePermission() {
        val src = File("src/main/kotlin/com/markfoundry/gallery/ml/ModelRuntime.kt").readText()
        val start = src.indexOf("suspend fun delete(model: CatalogModel)")
        assertTrue("ModelRuntime.delete not found", start > 0)
        val body = src.substring(start, src.indexOf("suspend fun deleteAll", start))
        assertTrue("ModelRuntime.delete must call consent.update { it.afterDelete(model) }", body.contains("consent.update { it.afterDelete(model) }"))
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
    fun aFileFromANewerVersionMeansNoConsentAndIsKeptAside() {
        // Review 25 Dec, P3: a newer file used to be read but never written, so switching "off" only changed memory and the
        // old "allow all" came back after a restart. Now a file this version cannot read means no consent, whatever it grants.
        val file = File(tmp.root, "model-consent.json")
        val text = """{"version":9,"allowAll":true,"mobileData":true,"models":["clip-vit-b32"],"future":true}"""
        file.writeText(text)
        val store = ModelConsentStore(file)
        assertEquals(ModelConsent(), store.flow.value)
        assertEquals("the newer file is kept for the newer app", text, File(tmp.root, "model-consent.json.bak").readText())
        store.update { it.accept("clip-vit-b32") }
        assertTrue(ModelConsentStore(file).flow.value.allows("clip-vit-b32"))
        store.update { it.revoke("clip-vit-b32") }
        assertFalse("a change reaches the disk", ModelConsentStore(file).flow.value.allows("clip-vit-b32"))
        assertEquals(1, JSONObject(file.readText()).getInt("version"))
    }

    @Test
    fun aFileFromANewerVersionNeverComesBackAfterARestart() {
        val file = File(tmp.root, "model-consent.json")
        file.writeText("""{"version":2,"allowAll":true,"models":[]}""")
        ModelConsentStore(file).update { it.withAllowAll(false) }
        assertFalse(ModelConsentStore(file).flow.value.allowAll)
    }

    @Test
    fun anUnreadableFileMeansNoConsentToo() {
        val file = File(tmp.root, "model-consent.json")
        file.mkdirs() // a folder where the file should be: cannot be read, cannot be moved aside
        val store = ModelConsentStore(file)
        assertEquals(ModelConsent(), store.flow.value)
        store.update { it.withAllowAll(true) }
        assertTrue("allowed for this run only", store.flow.value.allowAll)
    }

    @Test
    fun consentIsNotPartOfTheSettingsFileSoARestoredBackupCannotTurnDownloadsOn() {
        val json = JSONObject(AppSettings().toJson())
        for (key in listOf("allowAll", "mobileData", "models", "modelConsent", "allowModelDownloads", "downloadOnMobileData")) assertFalse(key, json.has(key))
        assertNull(json.optJSONArray("models"))
    }

    @Test
    fun aSettingsBackupCarryingConsentKeysIsParsedAndTheKeysAreIgnored() {
        // Review 25 Dec, P3: the test above looked at the output of toJson only. This feeds a backup file that tries to
        // turn downloads on through the real restore path and checks that nothing of it lands in the settings or the consent.
        val defaults = AppSettings()
        val text = """{"format":"photos-settings","formatVersion":1,"settings":{"amoled":true,"allowAll":true,"mobileData":true,"models":["clip-vit-b32","ppocr-v4"],"modelConsent":{"allowAll":true},"allowModelDownloads":true,"downloadOnMobileData":true}}"""
        val r = SettingsBackup.parse(text, defaults) as SettingsBackup.Result.Ok
        assertEquals(defaults.copy(amoled = true), r.settings)
        assertTrue("every consent key is reported as unknown: ${r.notes}", r.notes.any { it.startsWith("Skipped 6 settings") })
        val restored = JSONObject(r.settings.toJson())
        for (key in listOf("allowAll", "mobileData", "models", "modelConsent", "allowModelDownloads", "downloadOnMobileData")) assertFalse(key, restored.has(key))
        // And the consent file is not a thing a restore can reach: a fresh store beside it still says no.
        assertEquals(ModelConsent(), ModelConsentStore(File(tmp.root, "model-consent.json")).flow.value)
    }
}
