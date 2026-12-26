package com.markfoundry.gallery.settings

import com.markfoundry.gallery.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "App icon" row (26 Dec, docs/ICON.md "Light and dark"): where it is, what it says, and that no look touches it. */
class AppIconSettingTest {
    private val r = SettingsRegistry
    private val defaults = AppSettings()
    private val phone = Env(sdk = 36, systemDark = false, canOpenRoutes = true)

    @Test
    fun itSitsOnThemeAndColourWithTheThreeChoices() {
        assertEquals(Page.THEME, r.appIcon.page)
        assertEquals("Theme and colour", SettingsIndex.breadcrumb("appIcon"))
        assertEquals(listOf("Dark", "Light", "Match phone theme"), r.appIcon.options.map { it.label })
        assertEquals(AppIconChoice.DARK, r.appIcon.get(defaults))
        assertFalse(r.appIcon.isChanged(defaults))
        val shown = SettingsIndex.shown(Page.THEME, defaults, phone, advanced = false).flatMap { it.entries }.map { it.key }
        assertTrue("appIcon" in shown)
        // Last on the page, below Text and motion.
        assertEquals("appIcon", shown.last())
    }

    @Test
    fun itIsAlwaysAvailableEvenInTheDotStyleOrOnOldAndroid() {
        for (s in listOf(defaults, defaults.copy(uiStyle = UiStyle.DOT), defaults.copy(appIcon = AppIconChoice.SYSTEM))) {
            for (env in listOf(phone, Env(30), Env(36, systemDark = true))) assertEquals(Availability.Enabled, r.appIcon.availability(s, env))
        }
    }

    @Test
    fun noLookOrStyleEverChangesTheIcon() {
        assertFalse("appIcon" in SettingsIndex.lookKeys)
        for (choice in AppIconChoice.entries) {
            val s = defaults.copy(appIcon = choice)
            for (look in Look.entries.filter { it != Look.CUSTOM }) assertEquals("$look keeps $choice", choice, LookPresets.apply(s, look).appIcon)
            assertEquals(choice, LookPresets.normalize(s.copy(uiStyle = UiStyle.DOT)).appIcon)
        }
        // Choosing an icon is not editing a look: the look stays what it was, and it is not "Custom".
        val changed = SettingsIndex.change(r.appIcon, AppIconChoice.LIGHT)(defaults)
        assertEquals(AppIconChoice.LIGHT, changed.appIcon)
        assertEquals(defaults.look, changed.look)
    }

    @Test
    fun resetPutsBackTheDarkIconOnly() {
        val s = defaults.copy(appIcon = AppIconChoice.SYSTEM, accent = 2)
        assertEquals(defaults.copy(accent = 2), r.appIcon.reset(s))
    }

    @Test
    fun searchFindsItByIconLauncherAndTheChoices() {
        fun keys(q: String) = r.search(q, defaults, phone).map { it.key }
        for (q in listOf("icon", "app icon", "launcher", "logo", "home screen", "match phone", "themed")) assertTrue(q, "appIcon" in keys(q))
        assertEquals("appIcon", keys("app icon").first())
    }

    @Test
    fun theHelperTextIsShortPlainAndNamesTheCosts() {
        val text = r.appIcon.summary
        assertTrue(text, text.contains("when you leave the app"))
        assertTrue(text, text.contains("launcher may take a moment"))
        assertTrue(text, text.contains("remove the icon from the home screen") && text.contains("app list"))
        assertTrue(text, text.contains("themed icon") && text.contains("Android 13") && text.contains("wallpaper"))
        // No spelled-out working name (AppInfoTest scans the sources for it too).
        assertFalse(text, text.contains(AppInfo.NAME))
        assertTrue(text.length < 300)
    }
}
