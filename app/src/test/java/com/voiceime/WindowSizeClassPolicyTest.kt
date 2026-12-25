package com.voiceime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowSizeClassPolicyTest {

    @Test
    fun `width classes use the official breakpoints`() {
        assertEquals(WindowSizeClassPolicy.WidthClass.COMPACT, WindowSizeClassPolicy.widthClass(0f))
        assertEquals(WindowSizeClassPolicy.WidthClass.COMPACT, WindowSizeClassPolicy.widthClass(599.9f))
        assertEquals(WindowSizeClassPolicy.WidthClass.MEDIUM, WindowSizeClassPolicy.widthClass(600f))
        assertEquals(WindowSizeClassPolicy.WidthClass.MEDIUM, WindowSizeClassPolicy.widthClass(839f))
        assertEquals(WindowSizeClassPolicy.WidthClass.EXPANDED, WindowSizeClassPolicy.widthClass(840f))
        assertEquals(WindowSizeClassPolicy.WidthClass.EXPANDED, WindowSizeClassPolicy.widthClass(1199f))
        assertEquals(WindowSizeClassPolicy.WidthClass.LARGE, WindowSizeClassPolicy.widthClass(1200f))
        assertEquals(WindowSizeClassPolicy.WidthClass.LARGE, WindowSizeClassPolicy.widthClass(1599f))
        assertEquals(WindowSizeClassPolicy.WidthClass.EXTRA_LARGE, WindowSizeClassPolicy.widthClass(1600f))
        assertEquals(WindowSizeClassPolicy.WidthClass.EXTRA_LARGE, WindowSizeClassPolicy.widthClass(3000f))
    }

    @Test
    fun `height classes use the official breakpoints`() {
        assertEquals(WindowSizeClassPolicy.HeightClass.COMPACT, WindowSizeClassPolicy.heightClass(0f))
        assertEquals(WindowSizeClassPolicy.HeightClass.COMPACT, WindowSizeClassPolicy.heightClass(479f))
        assertEquals(WindowSizeClassPolicy.HeightClass.MEDIUM, WindowSizeClassPolicy.heightClass(480f))
        assertEquals(WindowSizeClassPolicy.HeightClass.MEDIUM, WindowSizeClassPolicy.heightClass(899f))
        assertEquals(WindowSizeClassPolicy.HeightClass.EXPANDED, WindowSizeClassPolicy.heightClass(900f))
    }

    @Test
    fun `size class combines width and height classes`() {
        val landscapePhone = WindowSizeClassPolicy.of(780, 360)
        assertEquals(WindowSizeClassPolicy.WidthClass.MEDIUM, landscapePhone.width)
        assertEquals(WindowSizeClassPolicy.HeightClass.COMPACT, landscapePhone.height)

        val desktop = WindowSizeClassPolicy.of(1920, 1080)
        assertEquals(WindowSizeClassPolicy.WidthClass.EXTRA_LARGE, desktop.width)
        assertEquals(WindowSizeClassPolicy.HeightClass.EXPANDED, desktop.height)
    }

    @Test
    fun `compact windows get no content cap so phones fill the window`() {
        assertEquals(
            0,
            WindowSizeClassPolicy.contentMaxWidthDp(WindowSizeClassPolicy.WidthClass.COMPACT),
        )
        assertEquals(360, WindowSizeClassPolicy.contentWidthPx(360, 0, 2f))
    }

    @Test
    fun `content cap grows with the width class and stops at a readable column`() {
        val medium = WindowSizeClassPolicy.contentMaxWidthDp(WindowSizeClassPolicy.WidthClass.MEDIUM)
        val expanded = WindowSizeClassPolicy.contentMaxWidthDp(WindowSizeClassPolicy.WidthClass.EXPANDED)
        val large = WindowSizeClassPolicy.contentMaxWidthDp(WindowSizeClassPolicy.WidthClass.LARGE)
        val extra = WindowSizeClassPolicy.contentMaxWidthDp(WindowSizeClassPolicy.WidthClass.EXTRA_LARGE)
        assertTrue(medium < expanded)
        assertTrue(expanded < large)
        assertTrue(large < extra)
        assertEquals(960, extra)
    }

    @Test
    fun `content width is the lesser of the window and the cap`() {
        // A 720dp cap on a 360dp window must yield 360, not 720.
        assertEquals(360, WindowSizeClassPolicy.contentWidthPx(360, 720, 1f))
        // Wide desktop: a 2560dp window yields the 840dp cap.
        assertEquals(840, WindowSizeClassPolicy.contentWidthPx(2560, 840, 1f))
        // Density scales the cap; the result is always px-bounded.
        assertEquals(1080, WindowSizeClassPolicy.contentWidthPx(1080, 720, 3f))
        assertEquals(2160, WindowSizeClassPolicy.contentWidthPx(3000, 720, 3f))
    }

    @Test
    fun `sheet floats from medium width up`() {
        assertFalse(WindowSizeClassPolicy.sheetFloating(WindowSizeClassPolicy.WidthClass.COMPACT))
        assertTrue(WindowSizeClassPolicy.sheetFloating(WindowSizeClassPolicy.WidthClass.MEDIUM))
        assertTrue(WindowSizeClassPolicy.sheetFloating(WindowSizeClassPolicy.WidthClass.EXPANDED))
        assertTrue(WindowSizeClassPolicy.sheetFloating(WindowSizeClassPolicy.WidthClass.LARGE))
        assertTrue(WindowSizeClassPolicy.sheetFloating(WindowSizeClassPolicy.WidthClass.EXTRA_LARGE))
    }

    @Test
    fun `compact height tightens the floating sheet margin`() {
        assertEquals(
            16,
            WindowSizeClassPolicy.sheetMarginDp(WindowSizeClassPolicy.HeightClass.COMPACT),
        )
        assertEquals(
            24,
            WindowSizeClassPolicy.sheetMarginDp(WindowSizeClassPolicy.HeightClass.MEDIUM),
        )
        assertEquals(
            24,
            WindowSizeClassPolicy.sheetMarginDp(WindowSizeClassPolicy.HeightClass.EXPANDED),
        )
    }

    @Test
    fun `sheet is full width on compact and capped on wider windows`() {
        assertEquals(
            360,
            WindowSizeClassPolicy.sheetWidthPx(
                360,
                WindowSizeClassPolicy.WidthClass.COMPACT,
                WindowSizeClassPolicy.HeightClass.MEDIUM,
                1f,
            ),
        )
        assertEquals(
            560,
            WindowSizeClassPolicy.sheetWidthPx(
                800,
                WindowSizeClassPolicy.WidthClass.MEDIUM,
                WindowSizeClassPolicy.HeightClass.EXPANDED,
                1f,
            ),
        )
        assertEquals(
            552,
            WindowSizeClassPolicy.sheetWidthPx(
                600,
                WindowSizeClassPolicy.WidthClass.MEDIUM,
                WindowSizeClassPolicy.HeightClass.MEDIUM,
                1f,
            ),
        )
        assertEquals(
            560,
            WindowSizeClassPolicy.sheetWidthPx(
                2560,
                WindowSizeClassPolicy.WidthClass.EXTRA_LARGE,
                WindowSizeClassPolicy.HeightClass.EXPANDED,
                1f,
            ),
        )
        // Phone landscape: medium width, compact height, 16dp margin.
        assertEquals(
            560,
            WindowSizeClassPolicy.sheetWidthPx(
                600,
                WindowSizeClassPolicy.WidthClass.MEDIUM,
                WindowSizeClassPolicy.HeightClass.COMPACT,
                1f,
            ),
        )
    }
}
