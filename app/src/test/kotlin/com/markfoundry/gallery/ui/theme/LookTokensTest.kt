package com.markfoundry.gallery.ui.theme

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.LookPresets
import com.markfoundry.gallery.settings.MotionPref
import com.markfoundry.gallery.settings.UiDensity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTokensTest {
    private fun look(l: Look) = LookPresets.apply(AppSettings(), l)

    @Test
    fun widthClassesFollowTheDesignBreakpoints() {
        assertEquals(WidthClass.COMPACT, WidthClass.of(360f))
        assertEquals(WidthClass.COMPACT, WidthClass.of(599.9f))
        assertEquals(WidthClass.MEDIUM, WidthClass.of(600f))
        assertEquals(WidthClass.MEDIUM, WidthClass.of(839f))
        assertEquals(WidthClass.EXPANDED, WidthClass.of(840f))
    }

    @Test
    fun columnsResolveForOrientationAndWidth() {
        val s = AppSettings(columnsPortrait = 4, columnsLandscape = 7)
        assertEquals(4, s.toLookTokens(landscape = false, WidthClass.COMPACT).columns)
        assertEquals(7, s.toLookTokens(landscape = true, WidthClass.COMPACT).columns)
        assertEquals(7, s.toLookTokens(landscape = false, WidthClass.MEDIUM).columns)
        assertEquals(9, s.toLookTokens(landscape = true, WidthClass.EXPANDED).columns)
        assertEquals(12, s.copy(columnsLandscape = 11).toLookTokens(landscape = true, WidthClass.EXPANDED).columns)
    }

    @Test
    fun classicTokensAreTheDesignDefaults() {
        val t = AppSettings().toLookTokens(landscape = false, WidthClass.COMPACT)
        assertEquals(listOf(3.dp, 12.dp, 4.dp), listOf(t.gap, t.tileCorner, t.gridEdge))
        assertEquals(1f, t.tileAspect)
        assertFalse(t.tileFit)
        assertEquals(listOf(64.dp, 64.dp, 32.dp), listOf(t.listItemMinHeight, t.topBarHeight, t.chipHeight))
        assertEquals(2, t.albumColumns)
        assertEquals(20.dp, t.albumCorner)
    }

    @Test
    fun albumColumnsAndCornersMatchTheLookTable() {
        val compact = UiDensity.COMPACT
        assertEquals(listOf(2, 3, 2, 2), Look.entries.filter { it != Look.CUSTOM }.map { look(it).toLookTokens(false, WidthClass.COMPACT).albumColumns })
        // The table: Classic 20, Compact 0, Minimal 12; Dot's square tiles give square covers (DESIGN-DOT 2.5).
        assertEquals(listOf(20.dp, 0.dp, 12.dp, 0.dp), Look.entries.filter { it != Look.CUSTOM }.map { look(it).toLookTokens(false, WidthClass.COMPACT).albumCorner })
        assertEquals(4, AppSettings().toLookTokens(false, WidthClass.MEDIUM).albumColumns)
        assertEquals(5, AppSettings(density = compact).toLookTokens(false, WidthClass.EXPANDED).albumColumns)
        assertEquals(28, albumCorner(24))
    }

    @Test
    fun compactDensityAndShapesReachTheTokens() {
        val compact = look(Look.COMPACT).toLookTokens(false, WidthClass.COMPACT)
        assertEquals(listOf(56.dp, 56.dp, 28.dp), listOf(compact.listItemMinHeight, compact.topBarHeight, compact.chipHeight))
        val tallSerif = AppSettings(tileShape = com.markfoundry.gallery.settings.TileShape.TALL, headerSerif = true).toLookTokens(false, WidthClass.COMPACT)
        assertEquals(0.75f, tallSerif.tileAspect)
        assertTrue(tallSerif.headerSerif)
        assertTrue(AppSettings(tileShape = com.markfoundry.gallery.settings.TileShape.ORIGINAL).toLookTokens(false, WidthClass.COMPACT).tileFit)
    }

    @Test
    fun reducedMotionFollowsThePreference() {
        assertTrue(reducedMotion(MotionPref.SYSTEM, 0f))
        assertFalse(reducedMotion(MotionPref.SYSTEM, 1f))
        assertFalse(reducedMotion(MotionPref.SYSTEM, 0.5f))
        assertTrue(reducedMotion(MotionPref.REDUCED, 1f))
        assertFalse(reducedMotion(MotionPref.FULL, 0f))
    }

    @Test
    fun motionTokensAreSpringsOrSnapsWhenReduced() {
        val spatial = MotionTokens.Full.spatial<Float>() as SpringSpec<Float>
        assertEquals(0.80f, spatial.dampingRatio)
        assertEquals(380f, spatial.stiffness)
        val fast = MotionTokens.Full.spatialFast<Float>() as SpringSpec<Float>
        assertEquals(1400f, fast.stiffness)
        assertEquals(500f, (MotionTokens.Full.hero<Float>() as SpringSpec<Float>).stiffness)
        assertEquals(300, (MotionTokens.Full.effectsSlow<Float>() as TweenSpec<Float>).durationMillis)
        assertTrue(MotionTokens.Reduced.spatial<Float>() is SnapSpec<Float>)
        assertTrue(MotionTokens.Reduced.hero<Float>() is SnapSpec<Float>)
        assertEquals(100, (MotionTokens.Reduced.effectsSlow<Float>() as TweenSpec<Float>).durationMillis)
        assertEquals(100, (MotionTokens.Reduced.tweenOrFade<Float>(250) as TweenSpec<Float>).durationMillis)
        // Nothing in the full set runs longer than 400 ms.
        assertTrue((MotionTokens.Full.effectsSlow<Float>() as TweenSpec<Float>).durationMillis <= 400)
    }

    @Test
    fun typographyFollowsDensityAndSerif() {
        val normal = galleryTypography()
        assertEquals(22.sp, normal.titleLarge.fontSize)
        assertEquals(36.sp, normal.displaySmall.fontSize)
        assertEquals(FontFamily.Default, normal.headlineMedium.fontFamily)
        val compact = galleryTypography(UiDensity.COMPACT, serifHeaders = true)
        assertEquals(20.sp, compact.titleLarge.fontSize)
        assertEquals(15.sp, compact.bodyLarge.fontSize)
        assertEquals(FontFamily.Serif, compact.displaySmall.fontFamily)
        assertEquals(FontFamily.Serif, compact.headlineMedium.fontFamily)
        assertEquals(FontFamily.Default, compact.titleLarge.fontFamily)
        assertEquals("tnum", normal.bodySmall.tabular.fontFeatureSettings)
    }
}
