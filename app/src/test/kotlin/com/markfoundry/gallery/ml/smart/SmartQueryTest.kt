package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.domain.MediaKind
import com.markfoundry.gallery.domain.Term
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartQueryTest {
    @Test
    fun theOwnersWordsAreContent() {
        for (q in listOf("juice", "christmas", "bike", "car", "red car", "dog on the beach", "Christmas tree", "photos of cake")) {
            assertTrue(q, SmartQuery.looksLikeContent(q))
        }
    }

    @Test
    fun fileNamesDatesKindsAndShortTextAreNot() {
        for (q in listOf("", " ", "a", "IMG_2041", "img_2041.jpg", "beach.jpg", "PXL_20241225", "20241225", "Screenshot_2024", "december", "dec 2023", "2023", "last week", "videos", "favorites", "!!", "12")) {
            assertFalse(q, SmartQuery.looksLikeContent(q))
        }
    }

    @Test
    fun promptsAreThePhotoTemplateAndTheQueryAsTyped() {
        assertEquals(listOf("a photo of bike", "bike"), SmartQuery.prompts("  bike  "))
        assertEquals(listOf("a photo of red car", "red car"), SmartQuery.prompts("red   car"))
        // Already a prompt: used as it is, once.
        assertEquals(listOf("a photo of a dog"), SmartQuery.prompts("a photo of a dog"))
        assertEquals(listOf("picture of snow"), SmartQuery.prompts("picture of snow"))
        // Nothing to say: nothing is run.
        assertTrue(SmartQuery.prompts("   ").isEmpty())
        assertTrue(SmartQuery.prompts("?!").isEmpty())
    }

    @Test
    fun nonLatinLettersAreNoticed() {
        assertTrue(SmartQuery.nonLatin("साइकिल"))
        assertTrue(SmartQuery.nonLatin("自行车"))
        assertFalse(SmartQuery.nonLatin("café crème 2024"))
        assertFalse(SmartQuery.nonLatin("bike!"))
    }

    @Test
    fun kindsAndDatesInTheQueryStillFilter() {
        assertEquals(listOf<Term>(Term.Kind(MediaKind.VIDEO)), SmartQuery.filterTerms("bike videos"))
        assertTrue(SmartQuery.filterTerms("dog").isEmpty())
        assertTrue(SmartQuery.filterTerms("snow 2023").any { it is Term.Year && it.year == 2023 })
        // A big wave is not a file over 5 MB.
        assertTrue(SmartQuery.filterTerms("huge wave").isEmpty())
    }

    @Test
    fun theModelGetsTheWordsWithoutTheFilters() {
        assertEquals("bike", SmartQuery.modelText("bike videos"))
        assertEquals("snow", SmartQuery.modelText("snow 2023"))
        assertEquals("cat", SmartQuery.modelText("a photo of a cat"))
        assertEquals("big wave", SmartQuery.modelText("huge wave"))
        assertEquals("christmas tree", SmartQuery.modelText("Christmas tree"))
        assertEquals("", SmartQuery.modelText("videos from december"))
    }
}
