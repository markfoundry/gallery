package com.markfoundry.gallery.ui.models

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.FailureKind
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.WorkFailure
import com.markfoundry.gallery.ui.settings.SmartSearchText
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTextTest {
    private val us = Locale.US
    private val clip = ModelCatalog.CLIP

    @Test
    fun theSheetNamesEveryFileWithItsExactSizeAndFingerprintPrefix() {
        val lines = ModelsText.fileLines(clip, us)
        assertEquals(5, lines.size)
        assertEquals("vision_model_quantized.onnx: 89,117,001 bytes, SHA-256 583fd1110a51", lines.first())
        assertEquals("preprocessor_config.json: 520 bytes, SHA-256 6f638fb9401a", lines.last())
        assertEquals("155 MB in 5 files (155,008,975 bytes)", ModelsText.totalLine(clip, us))
        assertEquals("4.6 MB in 1 file (4,574,861 bytes)", ModelsText.totalLine(ModelCatalog.CUTOUT, us))
    }

    @Test
    fun theSheetNamesTheSourceHostAndWhereItMayHandTheDownloadOn() {
        assertEquals("Source: huggingface.co. It may pass the download to a server of *.hf.co or *.huggingface.co.", ModelsText.sourceLine(clip))
        assertEquals(
            "Source: github.com. It may pass the download to a server of objects.githubusercontent.com or release-assets.githubusercontent.com.",
            ModelsText.sourceLine(ModelCatalog.CUTOUT),
        )
    }

    @Test
    fun theSheetNamesTheLicence() {
        assertEquals("Licence: MIT License (OpenAI CLIP).", ModelsText.licenceLine(clip))
    }

    @Test
    fun theSheetSaysWhatIsSentAndWhatIsChecked() {
        // Review 25 Dec, P3: "one plain GET for each file" was false: a redirect and a resume are more requests.
        assertTrue(ModelsText.SENT.startsWith("What is sent: plain GET requests, at least one for each file"))
        assertTrue(ModelsText.SENT.contains("passes the download on to another server"))
        assertTrue(ModelsText.SENT.contains("resumes"))
        assertTrue(ModelsText.SENT.contains("ETag or date the server gave"))
        assertFalse(ModelsText.SENT.contains("one plain GET"))
        assertTrue(ModelsText.SENT.contains("nothing about your photos"))
        assertTrue(ModelsText.SENT.contains("IP address"))
        assertTrue(ModelsText.CHECKED.contains("size and SHA-256"))
        assertEquals("Download the Smart search model?", ModelsText.sheetTitle(clip))
        assertEquals("Download", ModelsText.DOWNLOAD)
        assertEquals("Not now", ModelsText.NOT_NOW)
    }

    @Test
    fun theNetworkLineFollowsTheMobileDataChoice() {
        assertTrue(ModelsText.networkLine(mobileData = false).contains("Wi-Fi"))
        assertTrue(ModelsText.networkLine(mobileData = false).contains("battery"))
        assertTrue(ModelsText.networkLine(mobileData = true).contains("mobile data"))
        assertTrue(ModelsText.networkLine(mobileData = true).contains("never while roaming"))
    }

    @Test
    fun everyStateHasWordsAndNoneSaysThereIsNoInternet() {
        val states = listOf(
            ModelUi.Ready, ModelUi.Missing(0, 5), ModelUi.Missing(2, 5), ModelUi.Corrupt(listOf("vocab.json")),
            ModelUi.Waiting(false), ModelUi.Waiting(true), ModelUi.Retrying(2), ModelUi.Downloading(52_700_000, 155_008_975),
            ModelUi.Failed(WorkFailure(FailureKind.NETWORK)),
        )
        for (s in states) {
            val line = ModelsText.stateLine(s, clip, 0, us)
            assertTrue("$s: $line", line.length in 8..200)
            assertFalse(line, line.contains("no internet", ignoreCase = true))
        }
        assertEquals("Not downloaded. About 150 MB", ModelsText.stateLine(ModelUi.Missing(0, 5), clip, 0, us))
        assertEquals("2 of 5 files are here. Download gets the rest", ModelsText.stateLine(ModelUi.Missing(2, 5), clip, 0, us))
        assertEquals("Downloaded. 155 MB on this phone", ModelsText.stateLine(ModelUi.Ready, clip, 155_008_975, us))
        assertEquals("Waiting for Wi-Fi", ModelsText.stateLine(ModelUi.Waiting(false), clip, 0, us))
        assertEquals("Waiting for a connection", ModelsText.stateLine(ModelUi.Waiting(true), clip, 0, us))
        assertEquals("Downloading 33%: 52.7 MB of 155 MB", ModelsText.stateLine(ModelUi.Downloading(52_700_000, 155_008_975), clip, 0, us))
        assertEquals("The connection dropped. Trying again soon", ModelsText.stateLine(ModelUi.Retrying(2), clip, 0, us))
    }

    @Test
    fun anUnfinishedPartIsOfferedAsResume() {
        assertEquals("Not downloaded. About 150 MB. 52.7 MB of it is already here", ModelsText.stateLine(ModelUi.Missing(0, 5), clip, 0, us, partialBytes = 52_700_000))
        assertEquals("Resume", ModelsText.downloadLabel(clip, partialBytes = 1))
        assertEquals("Download (about 150 MB)", ModelsText.downloadLabel(clip, partialBytes = 0))
        assertEquals(SmartSearchText.DOWNLOAD, ModelsText.downloadLabel(clip, partialBytes = 0))
    }

    @Test
    fun theDownloadButtonOnSmartSearchSaysAboutOneHundredFiftyMb() {
        assertEquals("Download (about 150 MB)", ModelsText.downloadLabelRounded(clip))
        assertEquals("Download (about 5 MB)", ModelsText.downloadLabelRounded(ModelCatalog.CUTOUT))
        assertEquals("Download (about 16 MB)", ModelsText.downloadLabelRounded(ModelCatalog.OCR))
    }

    @Test
    fun eachFailureSaysWhatHappenedAndWhatToDo() {
        fun line(f: WorkFailure) = ModelsText.failureLine(f, clip, us)
        assertEquals("Not enough free space. It needs about 160 MB and 80.0 MB is free. Free some space and try again.", line(WorkFailure(FailureKind.NO_SPACE, needed = 160_000_000, free = 80_000_000)))
        assertTrue(line(WorkFailure(FailureKind.HASH, name = "vocab.json")).startsWith("vocab.json did not match its fingerprint, so it was deleted."))
        assertTrue(line(WorkFailure(FailureKind.HASH, name = "vocab.json")).contains("Nothing was installed"))
        assertTrue(line(WorkFailure(FailureKind.SIZE, name = "vocab.json")).contains("not the size"))
        assertEquals("The server no longer has the file (404). Update ${AppInfo.NAME} and try again.", line(WorkFailure(FailureKind.HTTP, code = 404)))
        assertEquals("The server is busy (503). Try again later.", line(WorkFailure(FailureKind.HTTP, code = 503)))
        assertEquals("The connection failed. Check it and try again.", line(WorkFailure(FailureKind.NETWORK)))
        assertTrue(line(WorkFailure(FailureKind.HOST)).contains("not one of the download sources"))
        assertTrue(line(WorkFailure(FailureKind.STORAGE)).contains("could not be saved"))
        assertTrue(line(WorkFailure(FailureKind.NO_CONSENT)).contains("Allow model downloads"))
        assertEquals("The server's answer could not be used, so the download stopped. Nothing was installed. Try again later.", line(WorkFailure(FailureKind.BAD_ANSWER)))
    }

    @Test
    fun theRetryButtonOnlyAppearsWhereTryingAgainCanHelp() {
        for (k in listOf(FailureKind.NETWORK, FailureKind.NO_SPACE, FailureKind.STORAGE, FailureKind.HASH, FailureKind.SIZE, FailureKind.BAD_ANSWER)) {
            assertTrue(k.name, ModelsText.canRetry(WorkFailure(k)))
        }
        assertTrue(ModelsText.canRetry(WorkFailure(FailureKind.HTTP, code = 503)))
        assertFalse(ModelsText.canRetry(WorkFailure(FailureKind.HTTP, code = 404)))
        assertFalse(ModelsText.canRetry(WorkFailure(FailureKind.HOST)))
        assertFalse(ModelsText.canRetry(WorkFailure(FailureKind.NO_CONSENT)))
    }

    @Test
    fun percentIsClampedAndSpokenInTenPercentSteps() {
        assertEquals(0, ModelsText.percent(0, 0))
        assertEquals(100, ModelsText.percent(200, 100))
        assertEquals(33, ModelsText.percent(52_700_000, 155_008_975))
        assertEquals("Downloading 30 percent", ModelsText.spoken(ModelUi.Downloading(52_700_000, 155_008_975)))
    }

    @Test
    fun theSettingsRowsExplainTheSwitches() {
        assertEquals("Off. ${AppInfo.NAME} asks before it downloads each model file.", ModelsText.allowLine(allowAll = false, allowed = 0))
        assertEquals("Off. ${AppInfo.NAME} asks before it downloads each model file. Allowed so far: 2.", ModelsText.allowLine(allowAll = false, allowed = 2))
        assertTrue(ModelsText.allowLine(allowAll = true, allowed = 0).startsWith("On. ${AppInfo.NAME} downloads the model files its features need, from the sources named in Privacy"))
        // The line does not repeat the switch ("On.", "Off."): the switch is beside it.
        assertEquals("Downloads wait for Wi-Fi", ModelsText.mobileLine(false))
        assertEquals("Downloads may use mobile data, but never while roaming", ModelsText.mobileLine(true))
        // The row's one sentence; the whole line above is behind Details while the switch is on.
        assertEquals("${AppInfo.NAME} asks before it downloads each model file", ModelsText.allowBrief(allowAll = false, allowed = 0))
        assertEquals("${AppInfo.NAME} asks before it downloads each model file. Allowed so far: 2", ModelsText.allowBrief(allowAll = false, allowed = 2))
        assertEquals("Downloads model files without asking. Turning it off makes each model ask again", ModelsText.allowBrief(allowAll = true, allowed = 0))
        for (brief in listOf(ModelsText.allowBrief(true, 0), ModelsText.allowBrief(false, 12), ModelsText.mobileLine(true), ModelsText.mobileLine(false))) {
            assertTrue(brief, brief.length < 90 && !brief.startsWith("On") && !brief.startsWith("Off"))
        }
        // The sheet's one line on what is sent says no more than the whole paragraph does.
        assertTrue(ModelsText.SENT.contains("no identifier of you or your phone, and nothing about your photos") && ModelsText.SENT.contains("can see your phone's IP address, as any website can"))
        assertTrue(ModelsText.SENT_BRIEF.contains("IP address") && ModelsText.SENT_BRIEF.startsWith("Nothing about you, your phone or your photos is sent"))
        // The master switch, said plainly: off withdraws every permission given on a sheet too.
        assertEquals(
            "This is one switch for every model. Turning it off also withdraws the permissions you gave on earlier prompts, so each model asks again.",
            ModelsText.OFF_WITHDRAWS,
        )
        assertTrue(ModelsText.allowLine(allowAll = true, allowed = 0).endsWith(ModelsText.OFF_WITHDRAWS))
    }

    @Test
    fun theDeleteDialogsNameWhatGoes() {
        assertEquals("Delete the Smart search model?", ModelsText.deleteTitle(clip))
        assertEquals(
            "The 155 MB of this model are deleted. Smart search stops until you download or add the files again, and ${AppInfo.NAME} asks first. The index is kept.",
            ModelsText.deleteBody(clip, 155_008_975, us),
        )
        assertEquals("Delete all downloaded models?", ModelsText.DELETE_ALL_TITLE)
        assertEquals(
            "Deletes 160 MB of model files. Features that need them stop until you download them again, and ${AppInfo.NAME} asks first. Your photos are not touched.",
            ModelsText.deleteAllBody(160_000_000, us),
        )
    }

    /** Delete withdraws the permission for the model (ModelConsent.afterDelete), so the dialog says the sheet comes back; with the master switch on it does not. */
    @Test
    fun theDeleteDialogsSayThatTheSheetComesBackUnlessEveryDownloadIsAllowed() {
        assertEquals("The 4.6 MB of this model are deleted. Cutout stops until you download it again, and ${AppInfo.NAME} asks first.", ModelsText.deleteBody(ModelCatalog.CUTOUT, 4_574_861, us))
        assertEquals("The 4.6 MB of this model are deleted. Cutout stops until you download it again.", ModelsText.deleteBody(ModelCatalog.CUTOUT, 4_574_861, us, allowAll = true))
        assertFalse(ModelsText.deleteBody(clip, 1, us, allowAll = true).contains("asks"))
        assertFalse(ModelsText.deleteAllBody(1, us, allowAll = true).contains("asks"))
    }

    /** A failed download is never a dead end on the Cut out panel: every failure offers another try; Settings keeps its narrower rule. */
    @Test
    fun everyFailureHasAWayForwardOnTheCutOutPanel() {
        for (kind in FailureKind.entries) {
            val f = WorkFailure(kind, code = if (kind == FailureKind.HTTP) 404 else 0)
            val button = ModelsText.failureButton(f, retryAny = true)
            assertEquals("$kind", if (kind == FailureKind.NO_CONSENT) FailureButton.DOWNLOAD else FailureButton.TRY_AGAIN, button)
        }
        // Settings (no retryAny): a 404 and a refused address show their reason and no button.
        assertEquals(FailureButton.NONE, ModelsText.failureButton(WorkFailure(FailureKind.HTTP, code = 404)))
        assertEquals(FailureButton.NONE, ModelsText.failureButton(WorkFailure(FailureKind.HTTP, code = 403)))
        assertEquals(FailureButton.NONE, ModelsText.failureButton(WorkFailure(FailureKind.HOST)))
        assertEquals(FailureButton.TRY_AGAIN, ModelsText.failureButton(WorkFailure(FailureKind.NETWORK)))
        assertEquals(FailureButton.TRY_AGAIN, ModelsText.failureButton(WorkFailure(FailureKind.HTTP, code = 503)))
        assertEquals(FailureButton.DOWNLOAD, ModelsText.failureButton(WorkFailure(FailureKind.NO_CONSENT)))
    }

    @Test
    fun allowingEveryDownloadIsConfirmedWithTheSourcesAndTheHonestSentence() {
        val body = ModelsText.allowBody()
        // The sources and the servers they hand the files to: every host of the allow-list the catalogue uses.
        assertTrue(body, body.contains("from huggingface.co and github.com and the download servers they hand the files to ("))
        for (host in ModelCatalog.all.flatMap { it.hosts + it.cdnHosts }.distinct()) assertTrue("$host is not named", host in body)
        assertTrue(body.contains("A model download never sends your photos, data or any identifier."))
        // Not "only to download model files": the cloud backup connects too, in the words of About's Network row.
        assertTrue(body, body.contains("The only connections ${AppInfo.NAME} makes are a model download you allowed and, only if you set them up and allow them, a cloud backup to a bucket of your own and a share service of your own."))
        assertTrue(body.endsWith("withdraws the permissions you gave on earlier prompts, so each model asks again."))
        assertEquals("Allow all model downloads?", ModelsText.ALLOW_TITLE)
    }

    private fun CatalogModel.unused() = Unit
}
