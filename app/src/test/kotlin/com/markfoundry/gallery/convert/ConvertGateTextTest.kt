package com.markfoundry.gallery.convert

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the screen says about the gate: the line under the title, the Smaller offer, the totals and the Details rows. */
class ConvertGateTextTest {
    private val en = Locale.UK
    private val mb = 1_000_000L

    private fun r(ssim: Double?, ratio: Double = 0.5, jpg: Long = 4 * mb, label: String = "") =
        SampleResult(jpg, ssim, ssim?.let { (jpg * ratio).toLong() }, label)

    private fun decision(preset: QualityPreset = QualityPreset.HIGH, quality: Int = 75, vararg results: SampleResult) =
        Decision.of(preset, listOf(Round(quality, results.toList())))

    private val fourOfSix get() = decision(results = arrayOf(r(0.99), r(0.99), r(0.99), r(0.99), r(0.9), r(null)))

    @Test
    fun theOwnersCaseFourOfSixSaysWhatToExpect() {
        // 4 of 6 pass at half size: a third of the bytes are saved: 6.6 GB of JPGs free about 2.2 GB.
        assertEquals(
            "4 of 6 sample photos made a good HEIC: about 2 of 3 photos are expected to convert, about 2.2 GB smaller (estimate), once the JPGs leave Trash",
            ConvertText.gate(fourOfSix, 6_600_000_000, en),
        )
        val all = decision(results = Array(6) { r(0.99) })
        assertEquals(
            "All 6 sample photos made a good HEIC: nearly all photos are expected to convert, about 3.3 GB smaller (estimate), once the JPGs leave Trash",
            ConvertText.gate(all, 6_600_000_000, en),
        )
    }

    @Test
    fun anEncoderThatCannotBeatTheJpgsSaysSoWithTheMeasuredNumbers() {
        val d = decision(quality = 75, results = Array(6) { r(0.985, ratio = 0.94) })
        assertEquals(GateVerdict.NOT_SMALLER, d.verdict)
        assertEquals(
            "At the quality that looks the same (75), this phone's HEIC is 94% of the JPG's size on average, measured on 6 sample photos. " +
                "Converting would save almost nothing, so your JPGs stay as they are.",
            ConvertText.gate(d, 6_600_000_000, en),
        )
    }

    @Test
    fun tooFewGoodAndNoHeicSayWhichOneItWas() {
        val few = Decision.of(QualityPreset.HIGH, listOf(Round(70, Array(6) { r(0.9) }.toList()), Round(90, listOf(r(0.99)) + Array(5) { r(0.9) })))
        assertEquals(GateVerdict.TOO_FEW_GOOD, few.verdict)
        assertEquals(
            "Only 1 of 6 sample photos made a HEIC that looks the same as its JPG (tried up to quality 90), so your JPGs stay as they are.",
            ConvertText.gate(few, 1, en),
        )
        val none = Decision.of(QualityPreset.HIGH, listOf(Round(70, Array(6) { r(0.9) }.toList()), Round(90, Array(6) { r(0.9) }.toList())))
        assertEquals(
            "None of the 6 sample photos made a HEIC that looks the same as its JPG (tried up to quality 90), so your JPGs stay as they are.",
            ConvertText.gate(none, 1, en),
        )
        val nothing = decision(results = Array(6) { r(null) })
        assertEquals("This phone's encoder made no HEIC from the 6 sample photos, so your JPGs stay as they are.", ConvertText.gate(nothing, 1, en))
    }

    @Test
    fun theLineUnderTheTitleAlwaysSaysWhyConvertIsOff() {
        val ok = ConvertText.gateLine(fourOfSix, estimating = false, eligibleCount = 2683, eligibleBytes = 6_600_000_000, freeBytes = 50_000_000_000, locale = en)
        assertTrue(ok.canConvert)
        assertTrue(ok.line.startsWith("4 of 6 sample photos"))

        val working = ConvertText.gateLine(null, estimating = true, eligibleCount = 5, eligibleBytes = 1, freeBytes = -1, locale = en)
        assertFalse(working.canConvert)
        assertEquals("Working out the saving on a few photos. Convert turns on when that is done.", working.line)
        assertFalse(ConvertText.gateLine(fourOfSix, estimating = true, eligibleCount = 5, eligibleBytes = 1, freeBytes = -1, locale = en).canConvert)

        val blocked = ConvertText.gateLine(decision(results = Array(6) { r(0.985, ratio = 0.94) }), estimating = false, eligibleCount = 5, eligibleBytes = 1, freeBytes = -1, locale = en)
        assertFalse(blocked.canConvert)
        assertTrue(blocked.line.contains("94%"))

        // Good samples but not enough room for the HEICs while the JPGs wait in Trash: that is the reason.
        val full = ConvertText.gateLine(fourOfSix, estimating = false, eligibleCount = 2683, eligibleBytes = 6_600_000_000, freeBytes = 1_100_000_000, locale = en)
        assertFalse(full.canConvert)
        assertEquals("Not enough free space: a run needs about 2.7 GB free while the JPGs wait in Trash, and this phone has 1.1 GB.", full.line)
        // Every photo staying under the choices made: that is the reason, not the encoder.
        val none = ConvertText.gateLine(fourOfSix, estimating = false, eligibleCount = 0, eligibleBytes = 0, freeBytes = 50_000_000_000, locale = en)
        assertFalse(none.canConvert)
        assertEquals("No photo can be converted with the choices below. Turn one on to include more.", none.line)
        // Free space unknown (-1) does not block.
        assertTrue(ConvertText.gateLine(fourOfSix, estimating = false, eligibleCount = 2683, eligibleBytes = 6_600_000_000, freeBytes = -1, locale = en).canConvert)
    }

    @Test
    fun smallerIsOfferedOnlyWhenHighFailsAndSmallerWouldWork() {
        val blocked = decision(QualityPreset.HIGH, 90, *Array(6) { r(0.97, ratio = 0.95) })
        val works = decision(QualityPreset.SMALLER, 65, r(0.97), r(0.97), r(0.97), r(0.97), r(0.97), r(0.9))
        assertFalse(blocked.canRun)
        assertTrue(works.canRun)
        assertTrue(ConvertText.offersSmaller(blocked, works))
        assertFalse(ConvertText.offersSmaller(fourOfSix, works))
        assertFalse(ConvertText.offersSmaller(blocked, blocked))
        assertFalse(ConvertText.offersSmaller(null, works))
        assertFalse(ConvertText.offersSmaller(blocked, null))
        assertEquals(
            "Smaller would work: 5 of 6 sample photos made a good HEIC at that setting, about 2.8 GB smaller (estimate).",
            ConvertText.smallerOffer(works, 6_600_000_000, en),
        )
    }

    @Test
    fun theTotalsSayHowManyWillBeTriedAndHowManyAreExpectedToConvert() {
        assertEquals("2,683 will be tried, about 1,800 expected to convert; 2,417 stay JPG", ConvertText.willConvert(2683, 2417, expected = 1800, locale = en))
        assertEquals("2,683 will be tried, nearly all expected to convert; 2,417 stay JPG", ConvertText.willConvert(2683, 2417, expected = 2683, locale = en))
        // No estimate to lean on: no share is claimed.
        assertEquals("1 will be tried; 1 stays JPG", ConvertText.willConvert(1, 1, locale = en))
        assertEquals("1,000 will be tried; 0 stay JPG", ConvertText.willConvert(1000, 0, locale = en))
        assertEquals("2,417 photos stay as JPG", ConvertText.staying(2417, reasonTotal = 2417, locale = en))
        assertEquals("1 photo stays as JPG", ConvertText.staying(1, reasonTotal = 1, locale = en))
        assertEquals(
            "2,417 photos stay as JPG. A photo can have more than one reason, so the counts below can add up to more.",
            ConvertText.staying(2417, reasonTotal = 2500, locale = en),
        )
    }

    @Test
    fun theExpectedCountIsTheSamplesShareOfThePhotosLikeThem() {
        assertEquals(2, fourOfSix.expectedCount(3)) // 4 of 6 pass: two thirds
        assertEquals(1800, fourOfSix.expectedCount(2700))
        assertEquals(0, decision(results = Array(6) { r(0.9) }).expectedCount(500))
        assertEquals(500, decision(results = Array(6) { r(0.99) }).expectedCount(500))
    }

    @Test
    fun theSavingIsClaimedOnlyForPhotosAsBigAsTheSamplesButTheSpaceNeededForAll() {
        val d = fourOfSix
        // 6.6 GB of photos like the samples save a third; the same words under the line, from the like-sample bytes.
        val line = ConvertText.gateLine(d, estimating = false, eligibleCount = 100, eligibleBytes = 6_600_000_000, freeBytes = 50_000_000_000, locale = en, likeSampleBytes = 3_300_000_000)
        assertTrue(line.line, line.line.contains("about 1.1 GB smaller"))
        // The free space a run needs is worked out over every eligible photo.
        val tight = ConvertText.gateLine(d, estimating = false, eligibleCount = 100, eligibleBytes = 6_600_000_000, freeBytes = 1_100_000_000, locale = en, likeSampleBytes = 3_300_000_000)
        assertFalse(tight.canConvert)
        assertTrue(tight.line, tight.line.startsWith("Not enough free space: a run needs about 2.7 GB"))
    }

    @Test
    fun aFailedEstimateSaysSoInsteadOfWorkingOutForever() {
        val failed = ConvertText.gateLine(null, estimating = false, eligibleCount = 5, eligibleBytes = 1, freeBytes = -1, locale = en, failed = true)
        assertFalse(failed.canConvert)
        assertTrue(failed.line, failed.line.startsWith("The saving could not be worked out"))
        // While a retry runs it is working again.
        assertEquals("Working out the saving on a few photos. Convert turns on when that is done.", ConvertText.gateLine(null, estimating = true, eligibleCount = 5, eligibleBytes = 1, freeBytes = -1, locale = en, failed = true).line)
    }

    @Test
    fun whenNoSampleCouldBeTriedTheLineSaysWhyInsteadOfBlamingTheEncoder() {
        val unreadable = decision(results = Array(6) { SampleResult(4 * mb, reason = SkipReason.UNREADABLE) })
        assertEquals(GateVerdict.NO_HEIC, unreadable.verdict)
        assertEquals("The 6 sample photos could not be tried (6 photos that can't be read), so your JPGs stay as they are.", ConvertText.gate(unreadable, 1, en))
        val mixed = decision(results = Array(6) { SampleResult(4 * mb, reason = if (it < 4) SkipReason.UNREADABLE else SkipReason.TOO_LARGE) })
        assertEquals("The 6 sample photos could not be tried (4 photos that can't be read, 2 photos too large), so your JPGs stay as they are.", ConvertText.gate(mixed, 1, en))
        // The encoder's own failure keeps the encoder wording.
        val encoder = decision(results = Array(6) { SampleResult(4 * mb, reason = SkipReason.FAILED_CHECK) })
        assertEquals("This phone's encoder made no HEIC from the 6 sample photos, so your JPGs stay as they are.", ConvertText.gate(encoder, 1, en))
        val one = decision(results = arrayOf(SampleResult(4 * mb, reason = SkipReason.TOO_LARGE)))
        assertEquals("The sample photo could not be tried (1 photo too large), so your JPGs stay as they are.", ConvertText.gate(one, 1, en))
    }

    @Test
    fun theDetailsHeadlineDoesNotSayChosenWhenTheGateSaidNo() {
        val no = decision(QualityPreset.HIGH, 90, *Array(6) { r(0.985, ratio = 0.95) })
        assertFalse(no.canRun)
        assertEquals("Best was quality 90: 0 of 6 samples pass (2 needed)", ConvertText.details(no, en)[0].headline)
        assertEquals("Quality 75 chosen: 4 of 6 samples pass", ConvertText.details(fourOfSix, en)[0].headline)
    }

    @Test
    fun theDetailsListEverySampleAtEveryQualityTried() {
        val rounds = listOf(
            Round(70, listOf(r(0.96, 0.5, label = "portrait"), r(0.99, 0.95), r(null))),
            Round(75, listOf(r(0.985, 0.5, label = "portrait"), r(0.99, 0.95), r(null))),
        )
        val d = Decision.of(QualityPreset.HIGH, rounds)
        // 1 of 3 reached the floor at 70 (needs 2), 2 of 3 at 75: 75 is the best; the 0.95 sample looks the same but is not smaller,
        // so only 1 passes and the gate says no: the headline does not say "chosen".
        assertEquals(75, d.quality)
        val rows = ConvertText.details(d, en)
        assertEquals("Best was quality 75: 1 of 3 samples pass (2 needed)", rows[0].headline)
        assertEquals(listOf("Tried 70, 75.", "A sample passes when its HEIC looks the same (SSIM at least 0.98) and is at least 10% smaller than its JPG."), rows[0].lines)
        assertEquals(4, rows.size)
        assertEquals("Sample 1, 4 MB, portrait: passes", rows[1].headline)
        assertEquals(
            listOf("q70: SSIM 0.960, 2 MB (50% of the JPG), looks different (needs 0.98)", "q75: SSIM 0.985, 2 MB (50% of the JPG), pass"),
            rows[1].lines,
        )
        assertEquals("Sample 2, 4 MB: stays JPG", rows[2].headline)
        assertEquals("q75: SSIM 0.990, 4 MB (95% of the JPG), not 10% smaller", rows[2].lines[1])
        assertEquals("Sample 3, 4 MB: stays JPG", rows[3].headline)
        assertEquals(listOf("q70: no HEIC", "q75: no HEIC"), rows[3].lines)
        assertNull(ConvertText.details(Decision.of(QualityPreset.HIGH, emptyList()), en).firstOrNull { it.headline.startsWith("Sample") })
    }

    @Test
    fun eachChoiceSaysHowManyPhotosItConcernsAndWhatIsLost() {
        assertEquals(
            "1,657 photos. They look like normal photos; the extra highlight brightness on HDR screens is lost",
            ConvertText.choiceText(1657, ConvertText.ULTRA_HDR_WARNING, en),
        )
        assertEquals("1 photo. Photos with an odd size lose one pixel row or column", ConvertText.choiceText(1, ConvertText.ODD_SIZE_NOTE, en))
        assertEquals("608 photos. The extra picture (a depth map or a second shot) is dropped", ConvertText.choiceText(608, ConvertText.EXTRA_IMAGES_WARNING, en))
    }

    @Test
    fun theConfirmDialogNamesOnlyWhatThisRunWouldLose() {
        val counts = ConvertPlan.ChoiceCounts(portraits = 3, ultraHdr = 5, extraImages = 0, oddSizes = 9)
        assertEquals(
            listOf(
                "Portraits lose the data Samsung Gallery uses to change their blur.",
                "Photos with an odd size lose one pixel row or column.",
                "Some apps and websites can't open HEIC.",
            ),
            ConvertText.caveats(Allow(), counts),
        )
        assertEquals(
            listOf(
                "Ultra HDR photos lose their extra highlight brightness on HDR screens.",
                "Some apps and websites can't open HEIC.",
            ),
            ConvertText.caveats(Allow(portraits = false, ultraHdr = true, trimOdd = false), counts),
        )
        assertEquals(
            listOf("Photos with extra images inside lose those pictures.", "Some apps and websites can't open HEIC."),
            ConvertText.caveats(Allow(portraits = false, trimOdd = false, extraImages = true), ConvertPlan.ChoiceCounts(0, 0, 4, 0)),
        )
        assertEquals(listOf("Some apps and websites can't open HEIC."), ConvertText.caveats(Allow.ALL, ConvertPlan.ChoiceCounts(0, 0, 0, 0)))
        assertTrue(ConvertPlan.ChoiceCounts(0, 0, 0, 0).none)
        assertFalse(counts.none)
    }

    @Test
    fun aLibraryWithOneSamplePhotoStillReadsRight() {
        assertEquals(
            "The sample photo made a good HEIC: nearly all photos are expected to convert, about 2.0 GB smaller (estimate), once the JPGs leave Trash",
            ConvertText.gate(decision(results = arrayOf(r(0.99))), 4_000_000_000, en),
        )
        assertEquals("This phone's encoder made no HEIC from the sample photo, so your JPGs stay as they are.", ConvertText.gate(decision(results = arrayOf(r(null))), 1, en))
        assertEquals(
            "The sample photo did not make a HEIC that looks the same as its JPG (tried up to quality 70), so your JPGs stay as they are.",
            ConvertText.gate(decision(quality = 70, results = arrayOf(r(0.9))), 1, en),
        )
    }
}
