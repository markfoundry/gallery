package com.markfoundry.gallery.domain

import com.markfoundry.gallery.bestTimeMs
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.OrganizeFixtures.ms
import com.markfoundry.gallery.domain.OrganizeFixtures.now
import com.markfoundry.gallery.domain.OrganizeFixtures.zone
import com.markfoundry.gallery.syntheticLibrary
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tags in Search: `#beach`, tag chips, "Rated 4+" and "Has tag", combined with every other filter. */
class TagSearchTest {
    private val library = listOf(
        item(1, ms(2026, 12, 24), name = "a.jpg", size = 101),
        item(2, ms(2026, 12, 23), name = "b.jpg", size = 102, video = true),
        item(3, ms(2026, 11, 15), name = "c.jpg", size = 103),
        item(4, ms(2025, 12, 25), name = "d.jpg", size = 104),
        item(5, ms(2024, 6, 1), name = "e.jpg", size = 105),
    )
    private val tags: TagLibrary
    private val beach: Tag
    private val family: Tag

    init {
        var lib = TagLibrary.EMPTY
        val b = lib.create("Beach")!!.also { lib = it.library }
        val f = lib.create("road trip")!!.also { lib = it.library }
        beach = b.tag!!
        family = f.tag!!
        lib = lib.addTags(listOf(library[0], library[1], library[2]), listOf(beach.id)).library
        lib = lib.addTags(listOf(library[0], library[3]), listOf(family.id)).library
        lib = lib.setStars(listOf(library[0], library[3]), 5).library
        lib = lib.setStars(listOf(library[2]), 3).library
        tags = lib
    }

    private val index = SearchIndex.build(library, zone, tags = tags)

    private fun ids(terms: List<Term>) = Search.run(index, terms, SearchOrder.NEWEST, now, zone, Locale.UK).map { it.id }

    private fun ids(text: String) = ids(QueryParser.parse(text, Locale.UK))

    // --- Typing ---

    @Test
    fun aHashAndAWordIsATagTheCaseDoesNotMatter() {
        assertEquals(listOf<Term>(Term.Tag("beach")), QueryParser.parse("#beach"))
        assertEquals(listOf<Term>(Term.Tag("beach")), QueryParser.parse("#BEACH"))
        assertEquals(listOf<Term>(Term.Tag("beach")), QueryParser.parse("#beach."))
        assertEquals(listOf<Term>(Term.Tag("road trip")), QueryParser.parse("#\"road trip\""))
        assertEquals(listOf<Term>(Term.Tag("beach"), Term.Word("holiday")), QueryParser.parse("#beach holiday"))
        assertEquals(listOf<Term>(Term.Tag("beach"), Term.Tag("road trip")), QueryParser.parse("#beach #\"road trip\""))
    }

    @Test
    fun aHashAloneOrInsideAWordIsStillText() {
        assertEquals(listOf<Term>(Term.Word("#")), QueryParser.parse("#"))
        assertEquals(listOf<Term>(Term.Word("a#b")), QueryParser.parse("a#b"))
        assertEquals(listOf<Term>(Term.Word("##")), QueryParser.parse("##"))
    }

    // --- Finding ---

    @Test
    fun aTagFindsItsPhotosNewestFirst() {
        assertEquals(listOf(1L, 2L, 3L), ids("#beach"))
        assertEquals(listOf(1L, 2L, 3L), ids("#BeAcH"))
        assertEquals(listOf(1L, 4L), ids("#\"road trip\""))
    }

    @Test
    fun aTagThatDoesNotExistFindsNothing() {
        assertTrue(ids("#nothing").isEmpty())
        assertEquals(0, Search.count(index, listOf(Term.Tag("nothing")), now, zone, Locale.UK))
    }

    @Test
    fun twoTagsMustBothHold() {
        assertEquals(listOf(1L), ids("#beach #\"road trip\""))
        assertTrue(ids("#beach #nothing").isEmpty())
    }

    @Test
    fun tagsCombineWithEveryOtherFilter() {
        assertEquals(listOf(2L), ids("#beach videos"))
        assertEquals(listOf(1L, 2L), ids("#beach december"))
        assertEquals(listOf(1L, 3L), ids(listOf(Term.Tag("beach"), Term.Kind(MediaKind.PHOTO))))
        assertEquals(listOf(3L), ids(listOf(Term.Tag("beach"), Term.MinRating(3), Term.Year(2026), Term.InMonth(11))))
        assertEquals(listOf(1L), ids("#beach a.jpg"))
    }

    @Test
    fun ratedAtLeastAndHasTag() {
        assertEquals(listOf(1L, 4L), ids(listOf(Term.MinRating(4))))
        assertEquals(listOf(1L, 3L, 4L), ids(listOf(Term.MinRating(3))))
        assertEquals(listOf(1L, 4L), ids(listOf(Term.MinRating(5))))
        assertEquals(listOf(1L, 2L, 3L, 4L), ids(listOf(Term.AnyTag)))
        // 4 of 5 carry a tag or more; item 5 has nothing.
        assertEquals(listOf(1L), ids(listOf(Term.AnyTag, Term.MinRating(4), Term.Tag("beach"))))
        assertEquals(3, Search.count(index, listOf(Term.MinRating(3)), now, zone, Locale.UK))
    }

    @Test
    fun anIndexWithoutTagsFindsNoTaggedPhotos() {
        val plain = SearchIndex.build(library, zone)
        assertTrue(Search.run(plain, listOf(Term.Tag("beach")), nowMs = now, zone = zone).isEmpty())
        assertTrue(Search.run(plain, listOf(Term.AnyTag), nowMs = now, zone = zone).isEmpty())
        assertTrue(Search.run(plain, listOf(Term.MinRating(1)), nowMs = now, zone = zone).isEmpty())
    }

    @Test
    fun aRenumberedPhotoIsStillFoundByItsTags() {
        val renumbered = library.map { if (it.id == 1L) it.copy(id = 99) else it }
        val idx = SearchIndex.build(renumbered, zone, tags = tags)
        assertEquals(listOf(99L, 2L, 3L), Search.run(idx, listOf(Term.Tag("beach")), nowMs = now, zone = zone).map { it.id })
    }

    @Test
    fun theLabelsOfTheTermsAreWhatTheChipsSay() {
        assertEquals("#beach", Term.Tag("beach").label)
        assertEquals("Rated 4+", Term.MinRating(4).label)
        assertEquals("Has tag", Term.AnyTag.label)
    }

    // --- Filters ---

    @Test
    fun filtersCarryTagsRatingAndHasTag() {
        val f = SearchFilters(tags = listOf("Beach", "road trip"), minRating = 4, tagged = true)
        assertTrue(f.active)
        assertEquals(
            listOf<Term>(Term.Tag("Beach"), Term.Tag("road trip"), Term.MinRating(4), Term.AnyTag),
            f.terms(),
        )
        val chips = f.chips()
        assertEquals(listOf("#Beach", "#road trip", "Rated 4+", "Has tag"), chips.map { it.label })
        // A chip's close leaves everything else as it was.
        assertEquals(f.copy(tags = listOf("road trip")), chips[0].without)
        assertEquals(f.copy(minRating = 0), chips[2].without)
        assertEquals(f.copy(tagged = false), chips[3].without)
        assertFalse(SearchFilters().active)
        assertTrue(SearchFilters(minRating = 1).active)
    }

    @Test
    fun filtersSurviveTheirSavedForm() {
        val f = SearchFilters(kinds = setOf(MediaKind.PHOTO), tags = listOf("Beach", "road trip"), minRating = 3, tagged = true)
        assertEquals(f, SearchFilters.decode(f.encode()))
        // A line saved before tags existed still reads.
        val old = SearchFilters(kinds = setOf(MediaKind.VIDEO), folder = "DCIM/Camera/")
        assertEquals(old, SearchFilters.decode(old.encode().substringBeforeLast("\u001f").substringBeforeLast("\u001f").substringBeforeLast("\u001f")))
        assertEquals(old, SearchFilters.decode(old.encode()))
    }

    // --- Suggestions ---

    @Test
    fun typingOffersTagsThatContainTheText() {
        val refs = listOf(TagRef("Beach", 3), TagRef("road trip", 2), TagRef("Unused", 0))
        val s = Suggestions.build("bea", index, emptyList(), now, zone, Locale.UK, tags = refs)
        assertEquals(listOf<Suggestion>(Suggestion.Tag("Beach", 3)), s.filterIsInstance<Suggestion.Tag>())
        assertEquals("Tag", s.filterIsInstance<Suggestion.Tag>().single().kind)
        // A leading # is the tag syntax, not part of the name.
        assertEquals(listOf("road trip"), Suggestions.build("#road", index, emptyList(), now, zone, Locale.UK, tags = refs).filterIsInstance<Suggestion.Tag>().map { it.label })
        // A tag nothing has is not offered.
        assertTrue(Suggestions.build("unus", index, emptyList(), now, zone, Locale.UK, tags = refs).none { it is Suggestion.Tag })
        // The exact name first, then names starting with the text, then those containing it, the most used first in each.
        val many = listOf(TagRef("sea beach", 9), TagRef("Beach", 1), TagRef("beach day", 5), TagRef("beach 2", 7))
        fun labels(text: String) = Suggestions.build(text, index, emptyList(), now, zone, Locale.UK, tags = many).filterIsInstance<Suggestion.Tag>().map { it.label }
        // Among the other rows, two at most; asking with a # gives only tags, up to six.
        assertEquals(listOf("Beach", "beach 2"), labels("beach"))
        assertEquals(listOf("Beach", "beach 2", "beach day", "sea beach"), labels("#beach"))
    }

    @Test
    fun theTagRowsOfTheStartScreenAreTheMostUsed() {
        val lib = tags
        val items = library
        val refs = TagRefs.of(lib, items)
        assertEquals(listOf(TagRef("Beach", 3), TagRef("road trip", 2)), refs)
        assertEquals(listOf(TagRef("Beach", 3)), TagRefs.of(lib, items, limit = 1))
        assertTrue(TagRefs.of(TagLibrary.EMPTY, items).isEmpty())
    }

    // --- A hash term with no such tag is text, as on main ---

    private val hashed = listOf(
        item(11, ms(2026, 12, 24), name = "Pic#1.jpg", size = 111),
        item(12, ms(2026, 12, 23), name = "plain.jpg", size = 112),
        item(13, ms(2026, 12, 22), name = "other.jpg", size = 113),
    )

    private fun hashedIndex(lib: TagLibrary) = SearchIndex.build(hashed, zone, tags = lib)

    @Test
    fun aHashTermWithNoSuchTagStillSearchesFileNames() {
        val none = hashedIndex(TagLibrary.EMPTY)
        assertEquals(listOf(11L), Search.run(none, QueryParser.parse("#1", Locale.UK), SearchOrder.NEWEST, now, zone, Locale.UK).map { it.id })
        // The same with tags in the library, as long as none of them is called "1".
        var lib = TagLibrary.EMPTY
        val t = lib.create("beach")!!.also { lib = it.library }
        lib = lib.addTags(listOf(hashed[1]), listOf(t.tag!!.id)).library
        val some = hashedIndex(lib)
        assertEquals(listOf(11L), Search.run(some, QueryParser.parse("#1", Locale.UK), SearchOrder.NEWEST, now, zone, Locale.UK).map { it.id })
        assertEquals(1, Search.count(some, QueryParser.parse("#1", Locale.UK), now, zone, Locale.UK))
    }

    @Test
    fun aHashTermThatIsATagIsNeverAFileNameSearch() {
        var lib = TagLibrary.EMPTY
        val t = lib.create("1")!!.also { lib = it.library }
        lib = lib.addTags(listOf(hashed[2]), listOf(t.tag!!.id)).library
        val idx = hashedIndex(lib)
        assertEquals(listOf(13L), Search.run(idx, QueryParser.parse("#1", Locale.UK), SearchOrder.NEWEST, now, zone, Locale.UK).map { it.id })
    }

    @Test
    fun aMissingTagNextToARealOneNarrowsByBoth() {
        var lib = TagLibrary.EMPTY
        val t = lib.create("beach")!!.also { lib = it.library }
        lib = lib.addTags(listOf(hashed[0], hashed[1]), listOf(t.tag!!.id)).library
        val idx = hashedIndex(lib)
        assertEquals(listOf(11L), Search.run(idx, QueryParser.parse("#beach #1", Locale.UK), SearchOrder.NEWEST, now, zone, Locale.UK).map { it.id })
    }

    @Test
    fun typingAHashStillOffersTheFileNameRow() {
        val idx = hashedIndex(TagLibrary.EMPTY)
        val rows = Suggestions.build("#1", idx, emptyList(), now, zone, Locale.UK, tags = emptyList())
        assertEquals(listOf<Suggestion>(Suggestion.FileName("#1", 1)), rows)
        // Tag rows come first when a tag matches, the file name row after them.
        val withTag = Suggestions.build("#1", idx, emptyList(), now, zone, Locale.UK, tags = listOf(TagRef("10 days", 2)))
        assertEquals(listOf<Suggestion>(Suggestion.Tag("10 days", 2), Suggestion.FileName("#1", 1)), withTag)
    }

    // --- The Rating group of the filter sheet needs to know if any photo is rated ---

    @Test
    fun theIndexKnowsWhetherAnyPhotoIsRated() {
        assertTrue(index.anyRated)
        assertFalse(hashedIndex(TagLibrary.EMPTY).anyRated)
        // Tags without a rating do not count.
        var lib = TagLibrary.EMPTY
        val t = lib.create("beach")!!.also { lib = it.library }
        lib = lib.addTags(listOf(hashed[0]), listOf(t.tag!!.id)).library
        assertFalse(hashedIndex(lib).anyRated)
        assertTrue(hashedIndex(lib.setStars(listOf(hashed[0]), 2).library).anyRated)
    }

    // --- Big libraries ---

    @Test
    fun fiftyThousandPhotosSearchByTagQuickly() {
        val big = syntheticLibrary(50_000)
        var lib = TagLibrary.EMPTY
        val t = lib.create("beach")!!.also { lib = it.library }
        val tagged = big.filter { it.id % 25 == 0L }
        lib = lib.addTags(tagged, listOf(t.tag!!.id)).library.setStars(big.filter { it.id % 10 == 0L }, 4).library
        val built = bestTimeMs(runs = 2) { SearchIndex.build(big, zone, tags = lib) }
        val idx = SearchIndex.build(big, zone, tags = lib)
        val found = Search.run(idx, listOf(Term.Tag("beach")), nowMs = now, zone = zone).size
        val search = bestTimeMs(runs = 5) { Search.run(idx, listOf(Term.Tag("beach"), Term.MinRating(4)), nowMs = now, zone = zone) }
        println("TagSearchTest 50k: overlay build $built ms, tag + rating search $search ms")
        assertEquals(2_000, found)
        assertTrue("overlay build took $built ms", built < 800)
        assertTrue("tag search took $search ms", search < 150)
    }
}
