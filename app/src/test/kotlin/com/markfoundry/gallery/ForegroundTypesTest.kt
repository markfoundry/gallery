package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android 15 gives each foreground service type its own time a day (six hours in twenty-four for `dataSync`). Work on photos on the phone itself
 * (the scans, the converters) must not spend the hours a backup or a restore needs: it runs as `mediaProcessing` where that type exists.
 */
class ForegroundTypesTest {
    private val dataSync = 1
    private val mediaProcessing = 1 shl 13

    @Test
    fun workOnThePhoneItselfIsMediaProcessingFromAndroid15AndDataSyncBefore() {
        assertEquals(dataSync, ForegroundTypes.TRANSFER)
        for (sdk in 30..34) assertEquals("Android API $sdk has no such type, and no daily limit either", dataSync, ForegroundTypes.media(sdk))
        for (sdk in 35..37) assertEquals("API $sdk", mediaProcessing, ForegroundTypes.media(sdk))
    }

    /** Each of the ten foreground workers, and the type its notice asks for: verified one by one against what the work does. */
    private val transfers = listOf(
        "backup/BackupWorker.kt", // sends to a bucket, or copies to a drive
        "backup/cloud/restore/RestoreWorker.kt", // downloads from the bucket
        "ui/drives/DriveCopyWorker.kt", // copies from a drive to the phone
        "freeup/FreeUpWorker.kt", // reads the backup's copies back to check them
        "ml/ModelDownloadWorker.kt", // downloads model files
    )
    private val media = listOf(
        "ml/ScanWorker.kt", // People: faces in photos on the phone
        "ml/smart/SmartScanWorker.kt", // Smart search: embeds photos on the phone
        "ml/ocr/LiveTextWorker.kt", // Live Text: reads text in photos on the phone
        "convert/ConvertWorker.kt", // JPG to HEIC
        "convert/SingleWorker.kt", // convert or compress chosen photos
    )

    private fun typesIn(rel: String): List<String> {
        val code = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
        return SourceScan.calls(code, "ForegroundInfo").filter { it.second.size == 3 }.map { it.second[2] }
    }

    /** Smart search and Live Text show their notice through People's builder ([com.markfoundry.gallery.ml.ScanNotifications.progress]). */
    private val throughPeoples = listOf("ml/smart/SmartScanWorker.kt", "ml/ocr/LiveTextWorker.kt")

    @Test
    fun aTransferKeepsDataSyncAndAScanOrAConversionDoesNotSpendItsHours() {
        for (rel in transfers) assertEquals(rel, listOf("ForegroundTypes.TRANSFER"), typesIn(rel))
        for (rel in media - throughPeoples.toSet()) assertEquals(rel, listOf("ForegroundTypes.media()"), typesIn(rel))
        for (rel in throughPeoples) {
            val code = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
            assertTrue(rel, code.contains("= ScanNotifications.progress(applicationContext, id, CHANNEL,") && typesIn(rel).isEmpty())
        }
    }

    @Test
    fun noWorkerNamesAServiceTypeOfItsOwn() {
        val own = SourceScan.files().filter { (rel, f) -> rel != "ForegroundTypes.kt" && "FOREGROUND_SERVICE_TYPE_" in SourceScan.code(f) }.map { it.first }
        assertEquals("the type comes from ForegroundTypes, so the lists above are the whole list", emptyList<String>(), own)
        val builders = SourceScan.files().filter { (_, f) -> SourceScan.calls(SourceScan.code(f), "ForegroundInfo").any { it.second.size == 3 } }.map { it.first }.toSet()
        assertEquals("every file that builds a foreground notice is classified above", (transfers + media - throughPeoples.toSet()).toSet(), builders)
    }

    @Test
    fun theManifestDeclaresBothTypesAndBothPermissions() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:foregroundServiceType=\"dataSync|mediaProcessing\""))
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC"))
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING"))
    }
}
