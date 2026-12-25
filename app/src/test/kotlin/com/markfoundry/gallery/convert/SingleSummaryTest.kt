package com.markfoundry.gallery.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleSummaryTest {
    private fun a(vararg f: Pair<SkipReason, SingleRules.Kind>) = SingleRules.Assessment(f.map { (r, k) -> SingleRules.Finding(r, k, "${r.name} text") })

    private val clean = a()
    private val hdr = a(SkipReason.ULTRA_HDR to SingleRules.Kind.ACCEPT)
    private val hdrAndPortrait = a(SkipReason.ULTRA_HDR to SingleRules.Kind.ACCEPT, SkipReason.PORTRAIT to SingleRules.Kind.ACCEPT)
    private val heicThere = a(SkipReason.HEIC_EXISTS to SingleRules.Kind.BLOCK)
    private val blockedAndHdr = a(SkipReason.HEIC_EXISTS to SingleRules.Kind.BLOCK, SkipReason.ULTRA_HDR to SingleRules.Kind.ACCEPT)
    private val dated = a(SkipReason.NO_OWN_DATE to SingleRules.Kind.INFO)

    @Test
    fun photosWithWarningsWaitForTheirTick() {
        val all = listOf(clean, hdr, hdrAndPortrait, heicThere)
        val none = SingleSummary.of(all, emptySet())
        assertEquals(1, none.ready)
        assertEquals(mapOf(SkipReason.ULTRA_HDR to 2, SkipReason.HEIC_EXISTS to 1), none.stays)
        val hdrOnly = SingleSummary.of(all, setOf(SkipReason.ULTRA_HDR))
        // The photo with two warnings still waits for the second.
        assertEquals(2, hdrOnly.ready)
        assertEquals(1, hdrOnly.stays[SkipReason.PORTRAIT])
        val both = SingleSummary.of(all, setOf(SkipReason.ULTRA_HDR, SkipReason.PORTRAIT))
        assertEquals(3, both.ready)
        assertEquals(mapOf(SkipReason.HEIC_EXISTS to 1), both.stays)
    }

    @Test
    fun theTicksAreOfferedOnlyForPhotosThatCouldGoAhead() {
        val s = SingleSummary.of(listOf(hdr, hdr, hdrAndPortrait, blockedAndHdr), emptySet())
        // The photo that is blocked anyway does not ask for a tick.
        assertEquals(listOf(SkipReason.ULTRA_HDR to 3, SkipReason.PORTRAIT to 1), s.toAccept.map { it.reason to it.count })
        assertEquals("ULTRA_HDR text", s.toAccept.first().text)
    }

    @Test
    fun aBlockedPhotoCountsUnderItsBlock() {
        val s = SingleSummary.of(listOf(blockedAndHdr), setOf(SkipReason.ULTRA_HDR))
        assertEquals(0, s.ready)
        assertEquals(mapOf(SkipReason.HEIC_EXISTS to 1), s.stays)
    }

    @Test
    fun notesCountButNeverBlock() {
        val s = SingleSummary.of(listOf(dated, dated, clean), emptySet())
        assertEquals(3, s.ready)
        assertEquals(listOf(SkipReason.NO_OWN_DATE to 2), s.notes.map { it.reason to it.count })
        assertTrue(s.stays.isEmpty())
    }

    @Test
    fun nothingSelectedIsNothingReady() {
        val s = SingleSummary.of(emptyList(), emptySet())
        assertEquals(0, s.ready)
        assertTrue(s.toAccept.isEmpty())
    }
}
