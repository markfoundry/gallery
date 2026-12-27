package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.R
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.icon.AppIconPolicy
import com.markfoundry.gallery.icon.Launcher
import com.markfoundry.gallery.settings.AppIconChoice
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings > About draws the icon the home screen gets, light or dark, and decodes it once at a sample that does not alias on a low density. */
class AppMarkTest {
    /** The colour layers an adaptive icon in mipmap-anydpi names, background first, as resource ids. */
    private fun layersOf(mipmap: String): List<Int> {
        val xml = File("src/main/res/mipmap-anydpi/$mipmap.xml").readText()
        return listOf("background", "foreground").map { layer ->
            val name = Regex("""<$layer android:drawable="@drawable/([a-z_]+)"""").find(xml)?.groupValues?.get(1) ?: error("$mipmap has no $layer")
            R.drawable::class.java.getField(name).getInt(null)
        }
    }

    @Test
    fun eachLauncherEntryHasTheLayersOfItsOwnIcon() {
        // The manifest's aliases: LauncherDark shows @mipmap/ic_launcher, LauncherLight @mipmap/ic_launcher_light (LauncherManifestTest pins those).
        assertEquals(layersOf("ic_launcher"), MarkLayers.of(Launcher.DARK))
        assertEquals(layersOf("ic_launcher_light"), MarkLayers.of(Launcher.LIGHT))
        assertTrue("the two are not the same picture", MarkLayers.of(Launcher.DARK).intersect(MarkLayers.of(Launcher.LIGHT).toSet()).isEmpty())
    }

    @Test
    fun aLightIconChoiceOrALightPhoneThatMatchesItShowsTheLightLayers() {
        val light = MarkLayers.of(Launcher.LIGHT)
        val dark = MarkLayers.of(Launcher.DARK)
        assertEquals(light, MarkLayers.of(AppIconPolicy.target(AppIconChoice.LIGHT, systemIsDark = true)))
        assertEquals(light, MarkLayers.of(AppIconPolicy.target(AppIconChoice.SYSTEM, systemIsDark = false)))
        assertEquals(dark, MarkLayers.of(AppIconPolicy.target(AppIconChoice.SYSTEM, systemIsDark = true)))
        assertEquals(dark, MarkLayers.of(AppIconPolicy.target(AppIconChoice.DARK, systemIsDark = false)))
    }

    @Test
    fun theSampleLeavesLessThanTwoTimesToScale() {
        // The layer is 108 dp: 108 px at mdpi, 162 at hdpi, 216 at xhdpi, 324 at xxhdpi, 432 at xxxhdpi.
        assertEquals(4, MarkLayers.sampleSize(432, 108))
        assertEquals(2, MarkLayers.sampleSize(432, 162))
        assertEquals(2, MarkLayers.sampleSize(432, 216))
        assertEquals(1, MarkLayers.sampleSize(432, 324))
        assertEquals(1, MarkLayers.sampleSize(432, 432))
        assertEquals("a size that is not known yet takes the whole image", 1, MarkLayers.sampleSize(432, 0))
        for (target in 1..600) {
            val s = MarkLayers.sampleSize(432, target)
            assertTrue("$target: a power of two", s > 0 && s and (s - 1) == 0)
            assertTrue("$target: never below the size it is drawn at", 432 / s >= minOf(target, 432))
            assertTrue("$target: less than two times left to scale", target >= 432 || 432 / s < 2 * target)
        }
    }

    @Test
    fun aboutDrawsTheEntryTheLauncherSwitchWantsAndDecodesOffTheMainThread() {
        val pages = SourceScan.code(File(SourceScan.main, "ui/settings/SettingsPages.kt"))
        assertTrue("the same reading as MainActivity's", pages.contains("c.about -> AboutCard(ctx.facts, shape, flash, AppIconPolicy.target(ctx.settings.appIcon, isSystemInDarkTheme()))"))
        val main = SourceScan.code(File(SourceScan.main, "MainActivity.kt"))
        assertTrue(main.contains("AppIconPolicy.target(settings.appIcon, isSystemInDarkTheme())"))
        assertTrue(SourceScan.code(File(SourceScan.main, "ui/settings/AboutPage.kt")).contains("AppMark(WellSizes.mediumBox, launcher)"))
        val mark = SourceScan.code(File(SourceScan.main, "ui/components/AppMark.kt"))
        val composable = mark.substring(mark.indexOf("fun AppMark("), mark.indexOf("internal object MarkLayers"))
        assertFalse("no layer is named in the composable: they come from the entry", composable.contains("R.drawable"))
        assertFalse("no decode on the main thread", composable.contains("imageResource"))
        assertTrue(composable.contains("withContext(Dispatchers.Default) { MarkLayers.load(resources, launcher, px) }"))
        assertTrue("decorative", composable.contains("clearAndSetSemantics { }"))
        assertTrue(mark.contains("inSampleSize = sampleSize(bounds.outWidth, px)"))
        // What is left to scale (up to two times, 216 to 108 px at mdpi) is filtered, so the small icon has no jagged edges.
        assertTrue("the last scale is filtered", mark.contains("Bitmap.createScaledBitmap(sampled, px, px, true)"))
        assertTrue("and drawn filtered", composable.contains("filterQuality = FilterQuality.High"))
    }
}
