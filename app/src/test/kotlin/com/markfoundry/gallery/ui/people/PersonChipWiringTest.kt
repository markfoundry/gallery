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
        assertTrue(screen.contains("PeopleText.pageLeaves(answered, loaded != null)"))
        assertTrue(screen.contains("answered = true"))
        // The old rule waited for a first successful load, so a stale id stayed on an empty page.
        assertFalse(screen.contains("everLoaded"))
    }

    @Test
    fun theShellOpensAPersonsPageOnceEvenOnADoubleTap() {
        val root = SourceScan.code(File(SourceScan.main, "ui/AppRoot.kt"))
        assertTrue(root.contains("onOpenPerson = { id -> nav.navigate(personRoute(id)) { launchSingleTop = true } }"))
    }
}
