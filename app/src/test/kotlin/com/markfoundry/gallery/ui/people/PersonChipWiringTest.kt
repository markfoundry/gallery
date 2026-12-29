package com.markfoundry.gallery.ui.people

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The person chip in the details sheet (U07): a 48 dp button read as the person's name, then "Open photos". */
class PersonChipWiringTest {
    private val code = SourceScan.code(File(SourceScan.main, "ui/people/PeopleOutside.kt"))
    private val chip = code.substring(code.indexOf("private fun PersonChip("))

    @Test
    fun theChipIsAFullTargetNamedByThePerson() {
        assertTrue(chip.contains(".heightIn(min = Spacing.touchTarget)"))
        // An unnamed person's pill is only a face: the width needs its own minimum.
        assertTrue(chip.contains(".widthIn(min = Spacing.touchTarget)"))
        val click = SourceScan.calls(chip, "clickable").first().second
        assertEquals(listOf("role = Role.Button", "onClickLabel = PeopleText.OPEN_PHOTOS", "onClick = onOpen"), click)
        assertTrue(chip.contains("contentDescription = PeopleText.displayName(p.name)"))
    }

    @Test
    fun thePersonPageClosesThroughTheHelperEvenOnItsFirstAnswer() {
        val screen = SourceScan.code(File(SourceScan.main, "ui/people/PersonScreen.kt"))
        assertTrue(screen.contains("PeopleText.pageLeaves(answered, loaded != null, left[0])"))
        // Once per page: the flag is the page's own (People's stack can show another person who is gone later).
        assertTrue(screen.contains("val left = remember(personId) { BooleanArray(1) }"))
        assertTrue(Regex("""left\[0] = true\s*onGone\(PeopleText\.GONE\)""").containsMatchIn(screen))
        assertTrue(screen.contains("answered = true"))
        // The old rule waited for a first successful load, so a stale id stayed on an empty page.
        assertFalse(screen.contains("everLoaded"))
    }

    @Test
    fun aPersonPageThatClosesPeopleSaysWhyOnTheShellsHost() {
        // On person/{id} the page is People's only one: People's own host closes with it, so the message went unseen.
        val screen = SourceScan.code(File(SourceScan.main, "ui/people/PersonScreen.kt"))
        assertTrue(screen.contains("onGone(PeopleText.GONE)"))
        assertFalse("no message of its own", screen.contains("notify("))
        val entry = SourceScan.code(File(SourceScan.main, "ui/people/PeopleEntry.kt"))
        val gone = entry.substringAfter("fun gone(message: String) {").substringBefore("\n    }")
        assertTrue(gone, gone.contains("if (PeopleStack.pop(stack) != null) controller.notify(message) else sayOutside(message)"))
        assertTrue(gone, gone.contains("pop()"))
        assertTrue(entry.contains("onGone = ::gone"))
        val root = SourceScan.code(File(SourceScan.main, "ui/AppRoot.kt"))
        assertTrue(root.contains("val sayHere: (String) -> Unit = { message -> scope.launch { messages.showSnackbar(message) } }"))
        for (route in listOf("screen(Route.PERSON,", "screen(Route.PERSON_REVIEW,")) {
            val open = root.indexOf('{', SourceScan.close(root, root.indexOf(route) + "screen".length))
            assertTrue(route, root.substring(open, SourceScan.close(root, open)).contains("sayOutside = sayHere"))
        }
    }

    @Test
    fun theWordsFitAPersonMergedAwayAsWellAsOneWithNoPhotosLeft() {
        assertEquals("This person is no longer in People", PeopleText.GONE)
        assertFalse("a merged person still has photos", PeopleText.GONE.contains("photo", ignoreCase = true))
    }

    @Test
    fun theShellOpensAPersonsPageOnceEvenOnADoubleTap() {
        val root = SourceScan.code(File(SourceScan.main, "ui/AppRoot.kt"))
        assertTrue(root.contains("onOpenPerson = { id -> nav.navigate(personRoute(id)) { launchSingleTop = true } }"))
    }
}
