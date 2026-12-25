package com.markfoundry.gallery.ui.dates

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.actions.DateSaveMode
import com.markfoundry.gallery.actions.DateUndoOutcome
import com.markfoundry.gallery.actions.DateWriteOutcome
import com.markfoundry.gallery.actions.NewCopy
import com.markfoundry.gallery.domain.DateEdits
import com.markfoundry.gallery.settings.SaveEditMode
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Where a new date goes (owner request 12-25): the three choices, their honest lines, and what the snackbars say. */
class DateSaveChoicesTest {
    private val jpeg = testItem(1)
    private val video = testItem(2, isVideo = true)
    private val heic = testItem(3, name = "IMG_3.heic").copy(mime = "image/heic")

    @Test
    fun theFirstChoiceFollowsSettingsAndPhotosOnlyIsTheDefault() {
        assertEquals(DateSaveMode.PHOTOS_ONLY, DateSaveChoices.start(SaveEditMode.ASK, listOf(jpeg), canReadLocation = true))
        assertEquals(DateSaveMode.COPY, DateSaveChoices.start(SaveEditMode.COPY, listOf(jpeg), canReadLocation = true))
        assertEquals(DateSaveMode.WRITE_FILE, DateSaveChoices.start(SaveEditMode.REPLACE, listOf(jpeg), canReadLocation = true))
        // Always replace, but the file cannot be written without losing its location: Photos only first.
        assertEquals(DateSaveMode.PHOTOS_ONLY, DateSaveChoices.start(SaveEditMode.REPLACE, listOf(jpeg), canReadLocation = false))
    }

    @Test
    fun writeToTheFileSaysWhyItIsOffAndWhatItDoesForTypesWithoutExif() {
        val options = DateSaveChoices.options(listOf(jpeg, video, heic), canReadLocation = true)
        assertEquals(listOf(DateSaveMode.PHOTOS_ONLY, DateSaveMode.WRITE_FILE, DateSaveMode.COPY), options.map { it.value })
        assertEquals(listOf("In ${AppInfo.NAME} only", "Write to the file", "Save a copy with this date"), options.map { it.title })
        val write = options[1]
        assertNull(write.reason)
        assertEquals("2 of them are HEIC, AVIF, GIF or videos: only Android's library gets their date.", write.note)
        assertNull("a JPEG keeps its date in its EXIF", DateSaveChoices.options(listOf(jpeg), true)[1].note)
        assertNotNull(DateSaveChoices.options(listOf(video), true)[1].note)

        // No location access: a JPEG would lose its location, a video's library row needs nothing.
        assertEquals(DateEditText.WRITE_NEEDS_LOCATION, DateSaveChoices.options(listOf(jpeg, video), false)[1].reason)
        assertNull(DateSaveChoices.options(listOf(video, heic), false)[1].reason)
        // Photos only and a copy are always there.
        assertNull(DateSaveChoices.options(listOf(jpeg), false)[0].reason)
        assertNull(DateSaveChoices.options(listOf(jpeg), false)[2].reason)
    }

    @Test
    fun aDateShiftedFromAGuessStaysInPhotosOnly() {
        val plan = DateEdits.Plan(listOf(jpeg to 10L, video to 20L, heic to 30L), skipped = 0, estimated = setOf(video.id))
        val (write, photos) = DateSaveChoices.split(plan)
        assertEquals(listOf(jpeg to 10L, heic to 30L), write)
        assertEquals(listOf(video to 20L), photos)
    }

    @Test
    fun oneItemSaysWhatHappenedToIt() {
        fun one(mode: DateSaveMode = DateSaveMode.WRITE_FILE, o: DateWriteOutcome.() -> DateWriteOutcome) =
            DateEditText.written(DateWriteOutcome(mode, total = 1).o())
        assertEquals("Date written to the file", one { copy(written = listOf(jpeg)) })
        assertEquals("Date saved in Android's library. This type of file keeps its own", one { copy(written = listOf(video), libraryOnly = 1) })
        assertEquals("Android would not take this date, so it is saved in ${AppInfo.NAME} only", one { copy(kept = listOf(video to 5L)) })
        assertEquals("Not allowed. Nothing changed", one { copy(declined = 1) })
        assertEquals("Could not ask for access. Nothing changed", one { copy(couldNotAsk = 1) })
        assertEquals("Could not write the date. The file is as it was", one { copy(failed = 1) })
        assertEquals("Saved a copy with this date", one(DateSaveMode.COPY) { copy(copies = listOf(NewCopy(9, false, "IMG_1_copy.jpg", "DCIM/Camera/", 10))) })
        assertEquals("Could not save a copy. Nothing changed", one(DateSaveMode.COPY) { copy(failed = 1) })
    }

    @Test
    fun aSelectionCountsEveryOutcome() {
        val many = DateWriteOutcome(
            DateSaveMode.WRITE_FILE, total = 10, written = List(5) { jpeg }, libraryOnly = 2, kept = listOf(video to 1L),
            failed = 1, declined = 1, stopped = true,
        )
        assertEquals(
            "Wrote the date of 5 items. 2 only in Android's library. 3 kept in ${AppInfo.NAME} only. 1 could not be written. 1 not allowed. Stopped, 2 items left as they were",
            DateEditText.written(many, guesses = 2),
        )
        val copies = DateWriteOutcome(DateSaveMode.COPY, total = 3, copies = List(3) { NewCopy(it.toLong(), false, "c", "DCIM/", 1) })
        assertEquals("Saved 3 copies with this date", DateEditText.written(copies))
        assertEquals("Nothing written. 4 kept in ${AppInfo.NAME} only", DateEditText.written(DateWriteOutcome(DateSaveMode.WRITE_FILE, total = 0), guesses = 4))
        // A copy leaves the original's date alone: a guess is not copied, and not moved in Photos either.
        assertEquals("Saved 3 copies with this date. 2 not copied, their date is only an estimate", DateEditText.written(copies, guesses = 2))
        assertEquals("No copies saved. 4 not copied, their date is only an estimate", DateEditText.written(DateWriteOutcome(DateSaveMode.COPY, total = 0), guesses = 4))
    }

    @Test
    fun undoSaysWhatWasPutBack() {
        val copy = NewCopy(9, false, "c", "DCIM/", 1)
        assertEquals("Date put back", DateEditText.undone(DateUndoOutcome(1, 0, emptyList())))
        assertEquals("Put back the date of 4 items. 1 item could not be put back", DateEditText.undone(DateUndoOutcome(4, 1, emptyList())))
        assertEquals("2 copies moved to Trash", DateEditText.undone(DateUndoOutcome(0, 0, listOf(copy, copy))))
        assertEquals("Dates put back", DateEditText.undone(DateUndoOutcome(0, 0, emptyList())))
    }

    @Test
    fun theTextNoLongerSaysEveryDateStaysOutOfTheFile() {
        assertEquals("The file is not changed. Copies you make in ${AppInfo.NAME} take this date.", DateEditText.PHOTOS_ONLY_LINE)
        assertEquals("120 of 900", DateEditText.writing(120, 900))
        assertEquals("Writing dates", DateEditText.writingTitle(DateSaveMode.WRITE_FILE))
        assertEquals("Saving copies", DateEditText.writingTitle(DateSaveMode.COPY))
    }
}
