package com.voiceime

/**
 * Window size classes and the app surface's adaptive metrics.
 *
 * Pure, framework-free policy — JVM-testable. The breakpoints mirror the
 * official Android / Material 3 window size classes
 * (developer.android.com/develop/ui/views/layout/use-window-size-classes):
 *
 *  width:  compact <600dp · medium 600-839 · expanded 840-1199 ·
 *          large 1200-1599 · extra-large >=1600
 *  height: compact <480dp · medium 480-899 · expanded >=900
 *
 * The class is computed from the WINDOW's available dp, never from the
 * device's smallest width: split-screen, freeform desktop windows, foldables
 * and rotated devices change the window while the device stays the same.
 */
object WindowSizeClassPolicy {
    const val WIDTH_MEDIUM_MIN_DP = 600
    const val WIDTH_EXPANDED_MIN_DP = 840
    const val WIDTH_LARGE_MIN_DP = 1200
    const val WIDTH_EXTRA_LARGE_MIN_DP = 1600

    const val HEIGHT_MEDIUM_MIN_DP = 480
    const val HEIGHT_EXPANDED_MIN_DP = 900

    /** Widest a floating sheet panel gets, at any window size. */
    const val SHEET_MAX_WIDTH_DP = 560

    enum class WidthClass { COMPACT, MEDIUM, EXPANDED, LARGE, EXTRA_LARGE }
    enum class HeightClass { COMPACT, MEDIUM, EXPANDED }

    data class SizeClass(val width: WidthClass, val height: HeightClass)

    fun widthClass(widthDp: Float): WidthClass = when {
        widthDp >= WIDTH_EXTRA_LARGE_MIN_DP -> WidthClass.EXTRA_LARGE
        widthDp >= WIDTH_LARGE_MIN_DP -> WidthClass.LARGE
        widthDp >= WIDTH_EXPANDED_MIN_DP -> WidthClass.EXPANDED
        widthDp >= WIDTH_MEDIUM_MIN_DP -> WidthClass.MEDIUM
        else -> WidthClass.COMPACT
    }

    fun heightClass(heightDp: Float): HeightClass = when {
        heightDp >= HEIGHT_EXPANDED_MIN_DP -> HeightClass.EXPANDED
        heightDp >= HEIGHT_MEDIUM_MIN_DP -> HeightClass.MEDIUM
        else -> HeightClass.COMPACT
    }

    fun of(widthDp: Float, heightDp: Float): SizeClass =
        SizeClass(widthClass(widthDp), heightClass(heightDp))

    fun of(widthDp: Int, heightDp: Int): SizeClass = of(widthDp.toFloat(), heightDp.toFloat())

    /**
     * Reading-column cap in dp for the app surface (settings and clipboard).
     * 0 means NO CAP: the column is the window width, which is what compact
     * windows need — a fixed width wider than the window overflows. Medium keeps
     * the tablet-portrait cap, expanded the large-tablet cap; large and
     * extra-large stop at a readable column instead of stretching.
     */
    fun contentMaxWidthDp(width: WidthClass): Int = when (width) {
        WidthClass.COMPACT -> 0
        WidthClass.MEDIUM -> 680
        WidthClass.EXPANDED -> 720
        WidthClass.LARGE -> 840
        WidthClass.EXTRA_LARGE -> 960
    }

    /** Width of the reading column in px, never wider than [availablePx]. */
    fun contentWidthPx(availablePx: Int, maxWidthDp: Int, density: Float): Int {
        val available = availablePx.coerceAtLeast(0)
        if (maxWidthDp <= 0) return available
        val capPx = (maxWidthDp * density).toInt().coerceAtLeast(1)
        return minOf(available, capPx)
    }

    /**
     * The sheet is a full-width bottom sheet on compact windows (phones) and a
     * floating, inset panel from medium up — including phone landscape and
     * every desktop window wide enough to spare the margin.
     */
    fun sheetFloating(width: WidthClass): Boolean = width != WidthClass.COMPACT

    /**
     * Margin around a floating sheet (the whole inset, in dp). Compact height
     * (phone landscape) gets the smaller margin so the sheet keeps usable
     * vertical room; every other height uses the standard one.
     */
    fun sheetMarginDp(height: HeightClass): Int =
        if (height == HeightClass.COMPACT) 16 else 24

    /**
     * Width of the sheet panel in px for a host whose available width is
     * [availablePx]. Bottom sheet -> full width. Floating -> capped at
     * [SHEET_MAX_WIDTH_DP] and inset by [sheetMarginDp] on both sides.
     */
    fun sheetWidthPx(
        availablePx: Int,
        width: WidthClass,
        height: HeightClass,
        density: Float,
    ): Int {
        val available = availablePx.coerceAtLeast(0)
        if (!sheetFloating(width)) return available
        val marginPx = (sheetMarginDp(height) * density).toInt()
        val capPx = (SHEET_MAX_WIDTH_DP * density).toInt().coerceAtLeast(1)
        val inset = (available - marginPx * 2).coerceAtLeast(0)
        return minOf(inset, capPx)
    }
}
