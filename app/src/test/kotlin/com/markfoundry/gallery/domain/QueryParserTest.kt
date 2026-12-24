package com.markfoundry.gallery.domain

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class QueryParserTest {
    private fun parse(text: String) = QueryParser.parse(text, Locale.ENGLISH)

    @Test
    fun freeWordsAreLowerCasedWords() {
        assertEquals(listOf(Term.Word("beach"), Term.Word("img_20")), parse("Beach  IMG_20"))
    }

    @Test
    fun yearIsADateOnlyAsAWholePlausibleToken() {
        assertEquals(listOf(Term.Year(2024)), parse("2024"))
        assertEquals(listOf(Term.Word("20245")), parse("20245"))
        assertEquals(listOf(Term.Word("1234")), parse("1234"))
    }

    @Test
    fun monthNamesAndAbbreviationsButNotWordsThatStartLikeThem() {
        assertEquals(listOf(Term.InMonth(12)), parse("dec"))
        assertEquals(listOf(Term.InMonth(12)), parse("December"))
        assertEquals(listOf(Term.InMonth(9)), parse("sept"))
        assertEquals(listOf(Term.Word("decor")), parse("decor"))
    }

    @Test
    fun monthAndYearInEitherOrder() {
        assertEquals(listOf(Term.InMonth(12), Term.Year(2025)), parse("december 2025"))
        assertEquals(listOf(Term.Year(2025), Term.InMonth(12)), parse("2025 dec"))
    }

    @Test
    fun dayNextToAMonthIncludingOrdinals() {
        assertEquals(listOf(Term.InMonth(12), Term.Day(25)), parse("dec 25"))
        assertEquals(listOf(Term.Day(25), Term.InMonth(12), Term.Year(2025)), parse("25th dec 2025"))
        // A lone small number stays a word: it may be part of a file name.
        assertEquals(listOf(Term.Word("25")), parse("25"))
    }

    @Test
    fun relativeDates() {
        assertEquals(listOf(Term.Range(DatePreset.TODAY)), parse("today"))
        assertEquals(listOf(Term.Range(DatePreset.YESTERDAY)), parse("Yesterday"))
        assertEquals(listOf(Term.Range(DatePreset.LAST_MONTH)), parse("last month"))
        assertEquals(listOf(Term.Range(DatePreset.THIS_WEEK)), parse("this week"))
        assertEquals(listOf(Term.Range(DatePreset.LAST_YEAR)), parse("previous year"))
        // "last" with no unit after it is just a word.
        assertEquals(listOf(Term.Word("last")), parse("last"))
    }

    @Test
    fun keywordsWithPluralsAndBothSpellings() {
        assertEquals(listOf(Term.Kind(MediaKind.VIDEO)), parse("videos"))
        assertEquals(listOf(Term.Kind(MediaKind.PHOTO)), parse("photo"))
        assertEquals(listOf(Term.Kind(MediaKind.SCREENSHOT)), parse("screenshots"))
        assertEquals(listOf(Term.Kind(MediaKind.FAVORITE)), parse("favourites"))
        assertEquals(listOf(Term.Kind(MediaKind.LARGE)), parse("large"))
    }

    @Test
    fun sentenceWordsAreDroppedAndTermsCombine() {
        assertEquals(
            listOf(Term.Kind(MediaKind.VIDEO), Term.InMonth(12), Term.Year(2025), Term.Word("goa")),
            parse("videos from december 2025 in Goa"),
        )
    }

    @Test
    fun aStopWordAloneIsStillSearched() {
        assertEquals(listOf(Term.Word("the")), parse("the"))
    }

    @Test
    fun quotesMakeAPlainWordEvenForKeywords() {
        assertEquals(listOf(Term.Word("video"), Term.Word("new year")), parse("\"video\" \"new year\""))
        // An unclosed quote runs to the end.
        assertEquals(listOf(Term.Word("summer trip")), parse("\"summer trip"))
    }

    @Test
    fun duplicatesCollapseAndPunctuationIsIgnored() {
        assertEquals(listOf(Term.Kind(MediaKind.VIDEO), Term.Word("goa")), parse("video, videos goa!"))
        assertEquals(emptyList<Term>(), parse("   "))
    }

    @Test
    fun localMonthNamesWorkBesideEnglish() {
        assertEquals(listOf(Term.InMonth(12)), QueryParser.parse("dezember", Locale.GERMAN))
        assertEquals(listOf(Term.InMonth(12)), QueryParser.parse("december", Locale.GERMAN))
    }
}
