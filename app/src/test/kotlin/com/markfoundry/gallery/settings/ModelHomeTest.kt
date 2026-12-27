package com.markfoundry.gallery.settings

import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.WorkFailure
import com.markfoundry.gallery.ml.FailureKind
import com.markfoundry.gallery.ml.smart.ModelPhase
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelHomeTest {
    @Test
    fun aDownloadThatIsNotReadYetIsUnknownSoTheRowKeepsItsOn() {
        assertEquals(ModelHome.UNKNOWN, ModelHomeStates.of(null))
    }

    @Test
    fun aModelOnDiskIsReadyAndAnyDownloadUnderWayIsDownloading() {
        assertEquals(ModelHome.READY, ModelHomeStates.of(ModelUi.Ready))
        assertEquals(ModelHome.DOWNLOADING, ModelHomeStates.of(ModelUi.Downloading(10, 100)))
        assertEquals(ModelHome.DOWNLOADING, ModelHomeStates.of(ModelUi.Waiting(onMobile = false)))
        assertEquals(ModelHome.DOWNLOADING, ModelHomeStates.of(ModelUi.Retrying(2)))
    }

    @Test
    fun filesMissingDamagedOrFailedAreMissing() {
        assertEquals(ModelHome.MISSING, ModelHomeStates.of(ModelUi.Missing(0, 2)))
        assertEquals(ModelHome.MISSING, ModelHomeStates.of(ModelUi.Corrupt(listOf("a"))))
        assertEquals(ModelHome.MISSING, ModelHomeStates.of(ModelUi.Failed(WorkFailure(FailureKind.NETWORK))))
    }

    @Test
    fun smartSearchFollowsItsFilesThenItsDownload() {
        assertEquals(ModelHome.READY, ModelHomeStates.smart(ModelPhase.READY, null))
        // Files in place win over whatever the download says.
        assertEquals(ModelHome.READY, ModelHomeStates.smart(ModelPhase.READY, ModelUi.Missing(0, 5)))
        assertEquals(ModelHome.COPYING, ModelHomeStates.smart(ModelPhase.INSTALLING, null))
        assertEquals(ModelHome.COPYING, ModelHomeStates.smart(ModelPhase.INSTALLING, ModelUi.Missing(0, 5)))
        for (phase in listOf(ModelPhase.NOT_INSTALLED, ModelPhase.WRONG_FILE)) {
            assertEquals(ModelHome.UNKNOWN, ModelHomeStates.smart(phase, null))
            assertEquals(ModelHome.DOWNLOADING, ModelHomeStates.smart(phase, ModelUi.Downloading(1, 5)))
            assertEquals(ModelHome.DOWNLOADING, ModelHomeStates.smart(phase, ModelUi.Retrying(1)))
            assertEquals(ModelHome.MISSING, ModelHomeStates.smart(phase, ModelUi.Missing(0, 5)))
            // The files are not here as far as the phone's own check says, so the row does not claim they are.
            assertEquals(ModelHome.MISSING, ModelHomeStates.smart(phase, ModelUi.Ready))
        }
    }
}
