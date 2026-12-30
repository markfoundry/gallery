package com.markfoundry.gallery.ml

import com.markfoundry.gallery.net.DownloadFailure
import com.markfoundry.sealedbucket.net.NetError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelUiStateTest {
    private val missing = ModelDisk.Missing(0, 5)

    @Test
    fun filesInPlaceMeanReadyWhateverTheWorkSays() {
        assertEquals(ModelUi.Ready, ModelUiStates.of(ModelDisk.Ready, null))
        assertEquals(ModelUi.Ready, ModelUiStates.of(ModelDisk.Ready, DownloadWork(WorkPhase.RUNNING, 10, 100)))
        assertEquals(ModelUi.Ready, ModelUiStates.of(ModelDisk.Ready, DownloadWork(WorkPhase.FAILED)))
    }

    @Test
    fun aRunningDownloadShowsItsBytes() {
        assertEquals(ModelUi.Downloading(40, 100), ModelUiStates.of(missing, DownloadWork(WorkPhase.RUNNING, 40, 100)))
    }

    @Test
    fun aQueuedDownloadWaitsForWifiUnlessMobileDataIsAllowed() {
        assertEquals(ModelUi.Waiting(onMobile = false), ModelUiStates.of(missing, DownloadWork(WorkPhase.QUEUED)))
        assertEquals(ModelUi.Waiting(onMobile = true), ModelUiStates.of(missing, DownloadWork(WorkPhase.QUEUED, onMobile = true)))
    }

    @Test
    fun aQueuedDownloadThatFailedBeforeIsRetrying() {
        assertEquals(ModelUi.Retrying(2), ModelUiStates.of(missing, DownloadWork(WorkPhase.QUEUED, attempts = 2)))
    }

    @Test
    fun aFailedDownloadCarriesWhyAndKeepsWhatIsOnDisk() {
        val f = WorkFailure(FailureKind.HASH, name = "vocab.json")
        assertEquals(ModelUi.Failed(f), ModelUiStates.of(missing, DownloadWork(WorkPhase.FAILED, failure = f)))
        assertEquals(ModelUi.Failed(f), ModelUiStates.of(ModelDisk.Missing(3, 5), DownloadWork(WorkPhase.FAILED, failure = f)))
    }

    @Test
    fun withoutWorkItIsMissingOrCorrupt() {
        assertEquals(ModelUi.Missing(0, 5), ModelUiStates.of(missing, null))
        assertEquals(ModelUi.Missing(0, 5), ModelUiStates.of(missing, DownloadWork(WorkPhase.CANCELLED)))
        assertEquals(ModelUi.Missing(0, 5), ModelUiStates.of(missing, DownloadWork(WorkPhase.SUCCEEDED)))
        assertEquals(ModelUi.Corrupt(listOf("a")), ModelUiStates.of(ModelDisk.Corrupt(listOf("a")), null))
    }

    @Test
    fun failuresAreSortedIntoTheKindsTheScreensKnow() {
        assertEquals(WorkFailure(FailureKind.NO_SPACE, needed = 200, free = 100), WorkFailure.of(DownloadFailure.NoSpace(200, 100)))
        assertEquals(WorkFailure(FailureKind.HASH, name = "a"), WorkFailure.of(DownloadFailure.HashMismatch("a")))
        assertEquals(WorkFailure(FailureKind.SIZE, name = "a"), WorkFailure.of(DownloadFailure.SizeMismatch("a", 1, 2)))
        assertEquals(WorkFailure(FailureKind.HTTP, code = 404), WorkFailure.of(DownloadFailure.Net(NetError.HttpStatus(404))))
        assertEquals(FailureKind.NETWORK, WorkFailure.of(DownloadFailure.Net(NetError.Unreachable(java.io.IOException("x")))).kind)
        assertEquals(FailureKind.HOST, WorkFailure.of(DownloadFailure.Net(NetError.HostNotAllowed("evil.example"))).kind)
        assertEquals(FailureKind.HOST, WorkFailure.of(DownloadFailure.Net(NetError.InsecureUrl("http"))).kind)
        assertEquals(FailureKind.NO_CONSENT, WorkFailure.of(DownloadFailure.Net(NetError.ConsentRequired("x"))).kind)
        assertEquals(FailureKind.BAD_ANSWER, WorkFailure.of(DownloadFailure.Net(NetError.BadAnswer("Content-Range"))).kind)
        assertEquals(FailureKind.BAD_ANSWER, WorkFailure.of(DownloadFailure.Net(NetError.BadRequestHeader("If-Range"))).kind)
        assertEquals(FailureKind.STORAGE, WorkFailure.of(DownloadFailure.Storage("disk")).kind)
    }

    @Test
    fun aFailureSurvivesTheTripThroughWorkManagersData() {
        for (f in listOf(WorkFailure(FailureKind.NO_SPACE, needed = 5, free = 3), WorkFailure(FailureKind.HASH, name = "x.onnx"), WorkFailure(FailureKind.HTTP, code = 503))) {
            assertEquals(f, WorkFailure.fromMap(f.toMap()))
        }
        assertEquals(null, WorkFailure.fromMap(emptyMap()))
        assertEquals(null, WorkFailure.fromMap(mapOf("failure" to "NOT_A_KIND")))
    }

    @Test
    fun onlyTransientFailuresAreWorthRetryingAndNotForever() {
        val net = DownloadFailure.Net(NetError.Unreachable(java.io.IOException("offline")))
        assertEquals(ModelRetry.Decision.RETRY, ModelRetry.decide(net, runAttempt = 0))
        assertEquals(ModelRetry.Decision.RETRY, ModelRetry.decide(net, runAttempt = ModelRetry.MAX_ATTEMPTS - 2))
        assertEquals(ModelRetry.Decision.GIVE_UP, ModelRetry.decide(net, runAttempt = ModelRetry.MAX_ATTEMPTS - 1))
        assertEquals(ModelRetry.Decision.RETRY, ModelRetry.decide(DownloadFailure.Net(NetError.HttpStatus(503)), 0))
        assertEquals(ModelRetry.Decision.RETRY, ModelRetry.decide(DownloadFailure.Net(NetError.HttpStatus(429)), 0))
        for (f in listOf(
            DownloadFailure.Net(NetError.HttpStatus(404)), DownloadFailure.Net(NetError.HostNotAllowed("x")), DownloadFailure.Net(NetError.ConsentRequired("x")),
            DownloadFailure.HashMismatch("a"), DownloadFailure.SizeMismatch("a", 1, 2), DownloadFailure.NoSpace(2, 1), DownloadFailure.Storage("x"),
        )) assertEquals(f.toString(), ModelRetry.Decision.GIVE_UP, ModelRetry.decide(f, 0))
        assertTrue(ModelRetry.backoffSeconds(1) < ModelRetry.backoffSeconds(3))
        assertTrue(ModelRetry.backoffSeconds(1) >= 10)
    }

    @Test
    fun wifiOnlyIsTheDefaultNetworkAndMobileDataNeedsTheSwitchOrTheOneTimeTap() {
        assertEquals(NeededNetwork.WIFI, ModelNetwork.needed(mobileDataSwitch = false, mobileOnce = false))
        assertEquals(NeededNetwork.ANY, ModelNetwork.needed(mobileDataSwitch = true, mobileOnce = false))
        assertEquals(NeededNetwork.ANY, ModelNetwork.needed(mobileDataSwitch = false, mobileOnce = true))
        assertFalse(ModelNetwork.needed(false, false) == NeededNetwork.ANY)
    }

    @Test
    fun aSecondTapDoesNotRestartARunningDownload() {
        assertEquals(ExistingWork.KEEP, ModelEnqueue.existing(running = true, replaceRunning = false))
        assertEquals(ExistingWork.REPLACE, ModelEnqueue.existing(running = false, replaceRunning = false))
    }

    /** A failed download (a 404 from an address an app update has since fixed) leaves a FAILED record under the same work name: a new request replaces it. */
    @Test
    fun aFailedRecordIsReplacedByTheNextRequest() {
        val failed = DownloadWork(WorkPhase.FAILED, failure = WorkFailure(FailureKind.HTTP, code = 404))
        assertEquals(ModelUi.Failed(WorkFailure(FailureKind.HTTP, code = 404)), ModelUiStates.of(ModelDisk.Missing(0, 1), failed))
        // Only RUNNING work is "running" for the scheduler, so a failed one is never kept.
        assertEquals(ExistingWork.REPLACE, ModelEnqueue.existing(running = false, replaceRunning = false))
    }

    @Test
    fun aChangedNetworkChoiceReplacesWhatRunsSoMobileDataOffStopsIt() {
        // Review 25 Dec, P2 1: "Download on mobile data" turned off must not leave a running mobile-data download running.
        assertEquals(ExistingWork.REPLACE, ModelEnqueue.existing(running = true, replaceRunning = true))
        assertEquals(ExistingWork.REPLACE, ModelEnqueue.existing(running = false, replaceRunning = true))
    }

    @Test
    fun aDownloadOfTheSmartSearchModelWaitsForAFolderCopyThatIsRunning() {
        // Review 25 Dec, P3: Settings > Privacy offered Download while files were being copied in from a folder.
        assertFalse(ModelDownloadGuard.mayStart(ModelCatalog.CLIP, sideloadRunning = true))
        assertTrue(ModelDownloadGuard.mayStart(ModelCatalog.CLIP, sideloadRunning = false))
        for (other in listOf(ModelCatalog.OCR, ModelCatalog.CUTOUT)) assertTrue(ModelDownloadGuard.mayStart(other, sideloadRunning = true))
        val runtime = java.io.File("src/main/kotlin/com/markfoundry/gallery/ml/ModelRuntime.kt").readText()
        assertTrue(runtime.substringAfter("fun download(").substringBefore("\n    }\n").contains("ModelDownloadGuard.mayStart("))
        val rows = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/models/ModelSettingsRows.kt").readText()
        assertTrue(rows.contains("ModelDownloadGuard.mayStart("))
    }

    @Test
    fun theRuntimeAsksForThatReplacementWhenTheMobileDataSwitchChanges() {
        val source = java.io.File("src/main/kotlin/com/markfoundry/gallery/ml/ModelRuntime.kt").readText()
        val body = source.substringAfter("fun setMobileData(").substringBefore("\n    }\n")
        assertTrue(body, body.contains("replaceRunning = true"))
    }
}
