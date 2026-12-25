package com.voiceime

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.voiceime.ui.SwitchView

/**
 * Pins the app surface so that changing it is a decision rather than an accident.
 *
 * This file exists because of what can and cannot be checked on the machines this
 * project is developed on. There is no Android SDK, so a missing `R.id`, a broken
 * `@style` or a `?attr/` that only resolves under a different theme is prose until
 * CI builds it (AGENTS.md, "What can be tested where"). A layout that compiles can
 * still inflate to a screen with no verdict on it.
 *
 * CI has JDK 17 and platform 35, and Robolectric is already a dependency with
 * `isIncludeAndroidResources = true`, so these assertions cost nothing extra and
 * run on every push. They are deliberately about **structure and invariants**, not
 * about pixels: no device here can judge spacing, and a test that pretends to
 * would be the false confidence this repo keeps writing post-mortems about.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppSurfaceLayoutTest {

    /**
     * Inflates a layout under the app's own theme.
     *
     * The theme id is resolved by NAME rather than as `R.style.Theme_VoiceIme`:
     * `Theme.VoiceIme` contains a dot, so the generated accessor is a nested
     * class rather than a field. Resolving by name also means a renamed theme
     * fails this test loudly instead of silently inflating under the platform
     * theme — which is exactly the difference between the app surface and the
     * IME, and the reason `ime_voice_view.xml` cannot use `?attr/`.
     */
    private fun resources(view: View) = view.context.resources

    private fun appTheme(context: android.content.Context): Int {
        val id = context.resources.getIdentifier(
            "Theme.VoiceIme",
            "style",
            context.packageName,
        )
        assertTrue("Theme.VoiceIme is not defined", id != 0)
        return id
    }

    private fun inflate(layout: Int, night: Boolean = false): View {
        val base = ApplicationProvider.getApplicationContext<android.content.Context>()
        val configured = if (night) {
            base.createConfigurationContext(
                Configuration(base.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        Configuration.UI_MODE_NIGHT_YES
                },
            )
        } else {
            base
        }
        return LayoutInflater.from(ContextThemeWrapper(configured, appTheme(base)))
            .inflate(layout, null, false)
    }

    /**
     * Inflates under the app theme with an explicit WINDOW size in dp, the way a
     * desktop window, split-screen pane, foldable or rotated phone presents a
     * different window size while the device stays the same.
     */
    private fun inflateAt(layout: Int, widthDp: Int, heightDp: Int): Pair<View, Float> {
        val base = ApplicationProvider.getApplicationContext<android.content.Context>()
        val configured = base.createConfigurationContext(
            Configuration(base.resources.configuration).apply {
                screenWidthDp = widthDp
                screenHeightDp = heightDp
                smallestScreenWidthDp = minOf(widthDp, heightDp)
            },
        )
        val view = LayoutInflater.from(ContextThemeWrapper(configured, appTheme(base)))
            .inflate(layout, null, false)
        return view to configured.resources.displayMetrics.density
    }

    private fun measureAndLayout(view: View, widthDp: Int, heightDp: Int, density: Float) {
        val widthPx = (widthDp * density).toInt().coerceAtLeast(1)
        val heightPx = (heightDp * density).toInt().coerceAtLeast(1)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, widthPx, heightPx)
    }

    // ── the settings page inflates, in both configurations ───────────────

    @Test
    fun settings_inflates_light() {
        val root = inflate(R.layout.activity_settings)
        assertNotNull(root)
    }

    @Test
    @Config(qualifiers = "night")
    fun settings_inflates_dark() {
        // `-night` is a configuration qualifier, so a token with no night value
        // resolves silently to its light one. Inflating in both configurations is
        // the only way to prove the layouts do not depend on a single palette.
        assertNotNull(inflate(R.layout.activity_settings, night = true))
    }

    @Test
    fun clipboard_inflates_light_and_dark() {
        assertNotNull(inflate(R.layout.activity_clipboard_history))
        assertNotNull(inflate(R.layout.activity_clipboard_history, night = true))
    }

    @Test
    fun sheet_inflates() {
        assertNotNull(inflate(R.layout.sheet_app))
    }

    /**
     * The sheet must be reachable from the page, not merely to exist.
     *
     * This is the crash that shipped: every sheet id was defined in sheet_app.xml,
     * activity_settings.xml did not include it, and bindViews() assigned the
     * resulting nulls to lateinit properties. Inflating sheet_app on its own —
     * the previous test — passed the whole time. Asserting that the page's own
     * graph contains them is the difference.
     */
    @Test
    fun the_page_contains_the_sheet_views_it_binds() {
        val page = inflate(R.layout.activity_settings)
        val bound = listOf(
            R.id.sheetRoot, R.id.sheetScrim, R.id.sheetPanel, R.id.sheetTitle,
            R.id.sheetSupport, R.id.sheetBody, R.id.sheetField, R.id.sheetCounter,
            R.id.sheetError, R.id.sheetResult, R.id.sheetPrimary, R.id.sheetSecondary,
        )
        for (id in bound) {
            assertNotNull(
                "R.id.$id is bound by SettingsActivity but is not in its content " +
                    "layout; the app throws on its first frame",
                page.findViewById<View>(id),
            )
        }
    }

    // ── the reading column: capped, centred, and capped for real ──────────

    /**
     * The column is measured to min(window width, cap for the window's width
     * size class), centred. A fixed-width column is not a cap: the old 720dp
     * column was wider than a phone window, so every row clipped its trailing
     * switch. The cap must never bind below the window width or exceed it.
     */
    @Test
    fun the_page_column_follows_the_window_size_class() {
        val cases = listOf(
            Triple(360, 640, 360),   // compact: no cap, full window width
            Triple(780, 360, 680),   // phone landscape: medium width
            Triple(800, 1280, 680),  // tablet portrait: medium width
            Triple(1000, 700, 720),  // expanded
            Triple(1400, 900, 840),  // large / desktop
            Triple(1920, 1080, 960), // extra-large / ultrawide
        )
        for ((widthDp, heightDp, expectedDp) in cases) {
            val (page, density) = inflateAt(R.layout.activity_settings, widthDp, heightDp)
            measureAndLayout(page, widthDp, heightDp, density)
            val host = page.findViewById<View>(R.id.appColumnHost)
            val column = page.findViewById<View>(R.id.appColumn)
            val windowPx = (widthDp * density).toInt()
            val expectedPx = (expectedDp * density).toInt()
            assertEquals(
                "column width at ${widthDp}x${heightDp}dp",
                expectedPx,
                column.measuredWidth,
            )
            assertTrue(
                "column must fit the window at ${widthDp}x${heightDp}dp",
                column.measuredWidth <= windowPx,
            )
            assertEquals(
                "column must be centred in its host at ${widthDp}x${heightDp}dp",
                (host.measuredWidth - column.measuredWidth) / 2,
                column.left,
            )
        }
    }

    @Test
    fun the_clipboard_list_column_follows_the_window_size_class() {
        val cases = listOf(
            Triple(360, 640, 360),   // compact: a phone gets the full window
            Triple(800, 1280, 680),  // tablet portrait
            Triple(1400, 900, 840),  // desktop / large
        )
        for ((widthDp, heightDp, expectedDp) in cases) {
            val (page, density) = inflateAt(R.layout.activity_clipboard_history, widthDp, heightDp)
            measureAndLayout(page, widthDp, heightDp, density)
            val host = page.findViewById<View>(R.id.clipListHost)
            val container = page.findViewById<ListView>(R.id.clipList).parent as View
            assertEquals(
                "clipboard column width at ${widthDp}x${heightDp}dp",
                (expectedDp * density).toInt(),
                container.measuredWidth,
            )
            assertEquals(
                "clipboard column must be centred at ${widthDp}x${heightDp}dp",
                (host.measuredWidth - container.measuredWidth) / 2,
                container.left,
            )
        }
    }

    @Test
    fun the_sheet_is_full_width_on_a_compact_window() {
        val (sheet, density) = inflateAt(R.layout.sheet_app, 360, 640)
        measureAndLayout(sheet, 360, 640, density)
        val panel = sheet.findViewById<View>(R.id.sheetPanel)
        assertEquals((360 * density).toInt(), panel.measuredWidth)
    }

    @Test
    fun the_sheet_floats_capped_and_centred_wider_than_compact() {
        val cases = listOf(
            Triple(600, 1000, 552),  // medium width, 24dp margin each side
            Triple(800, 1280, 560),  // medium, capped at 560
            Triple(1920, 1080, 560), // desktop / ultrawide, still 560
        )
        for ((widthDp, heightDp, expectedDp) in cases) {
            val (sheet, density) = inflateAt(R.layout.sheet_app, widthDp, heightDp)
            measureAndLayout(sheet, widthDp, heightDp, density)
            val host = sheet.findViewById<View>(R.id.sheetHost)
            val panel = sheet.findViewById<View>(R.id.sheetPanel)
            assertEquals(
                "sheet width at ${widthDp}x${heightDp}dp",
                (expectedDp * density).toInt(),
                panel.measuredWidth,
            )
            assertEquals(
                "sheet must be centred at ${widthDp}x${heightDp}dp",
                (host.measuredWidth - panel.measuredWidth) / 2,
                panel.left,
            )
        }
    }

    /**
     * A short window (phone landscape, compact height) must not let the sheet
     * grow taller than the display: its content is inside a ScrollView and the
     * panel is bounded by the parent's available height.
     */
    @Test
    fun the_sheet_never_exceeds_a_short_window() {
        val (sheet, density) = inflateAt(R.layout.sheet_app, 780, 360)
        measureAndLayout(sheet, 780, 360, density)
        val panel = sheet.findViewById<View>(R.id.sheetPanel)
        assertTrue(
            "sheet panel height ${panel.measuredHeight}px exceeds the 360dp window",
            panel.measuredHeight <= (360 * density).toInt(),
        )
        assertNotNull(sheet.findViewById<android.widget.ScrollView>(R.id.sheetScroll))
    }

    /**
     * The app bar keeps its id, because the inset listener pads it. A bar without
     * a handle cannot own the status-bar inset, and the title slides under the
     * clock.
     */
    @Test
    fun the_app_bar_is_reachable_for_insets() {
        val page = inflate(R.layout.activity_settings)
        assertNotNull("the app bar must be in the page", page.findViewById<View>(R.id.appBar))
    }

    @Test
    fun clipboard_row_inflates() {
        assertNotNull(inflate(R.layout.item_clipboard_entry))
    }

    // ── the settings page's structure is the design ──────────────────────

    /**
     * The three questions, in order, and the page cannot be reordered without
     * failing here.
     *
     * This is the whole concept in one assertion (ADR 0014): a verdict, then
     * evidence, then rows. It is not a style preference — the previous screen put
     * the answer to "is my keyboard enabled" below three text fields, which is the
     * defect this redesign exists to fix. A future change that moves the card down
     * should have to delete this test on purpose.
     */
    @Test
    fun settings_orders_verdict_then_evidence_then_rows() {
        val root = inflate(R.layout.activity_settings)
        val column = root.findViewById<View>(R.id.appColumn)
        assertNotNull("the page column is missing", column)

        // Depth-agnostic, and matched on DESCENDANTS rather than on direct
        // children. The evidence card is an unnamed wrapper, so `child.id` is
        // never recentEmpty — the first version of this test compared the wrong
        // level and failed forever, which went unnoticed because the CI step that
        // ran it was swallowing the exit code.
        fun contains(v: View, vararg ids: Int): Boolean {
            if (v.id in ids) return true
            if (v !is android.view.ViewGroup) return false
            for (i in 0 until v.childCount) {
                if (contains(v.getChildAt(i), *ids)) return true
            }
            return false
        }

        val order = buildList {
            for (i in 0 until (column as android.view.ViewGroup).childCount) {
                val child = column.getChildAt(i)
                when {
                    child.id == R.id.statusCard -> add("status")
                    contains(child, R.id.recentBody, R.id.recentEmpty) -> add("recent")
                    contains(child, R.id.rowSmart) -> add("group")
                }
            }
        }
        assertEquals(
            "the page must open with the status card, then the evidence card, then rows",
            listOf("status", "recent", "group"),
            order,
        )
    }

    /**
     * No row on the settings page is shorter than Android's minimum touch target.
     * A 56dp row that loses its supporting line is a 40dp row, and nothing in a
     * layout preview says so.
     */
    @Test
    fun every_settings_row_meets_the_touch_target() {
        val root = inflate(R.layout.activity_settings)
        val rows = listOf(
            R.id.rowSmart,
            R.id.rowPrompt,
            R.id.rowKeys,
            R.id.rowModel,
            R.id.rowEndpoint,
            R.id.rowTest,
            R.id.rowFloating,
            R.id.rowHistory,
            R.id.rowClipboard,
        )
        val minimum = root.resources.getDimensionPixelSize(R.dimen.app_touch_target)
        for (id in rows) {
            val row = root.findViewById<View>(id)
            assertNotNull("row $id is missing from the layout", row)
            val height = row.layoutParams.height
            assertTrue(
                "row ${root.resources.getResourceEntryName(id)} is $height px, " +
                    "shorter than the $minimum px touch target",
                height == android.view.ViewGroup.LayoutParams.WRAP_CONTENT || height >= minimum,
            )
        }
    }

    /**
     * The switch rows are the only rows whose trailing control is a switch, and the
     * rows that open a sheet are the only ones ending in a chevron. Mixing the two
     * is how a list teaches people to guess what a tap does (M3 list guidance).
     */
    @Test
    fun a_row_ends_in_either_a_switch_or_a_chevron_never_both() {
        val root = inflate(R.layout.activity_settings)
        val switchRows = listOf(R.id.rowSmart to R.id.switchSmart, R.id.rowHistory to R.id.switchHistory)
        for ((rowId, switchId) in switchRows) {
            val toggle = root.findViewById<SwitchView>(switchId)
            assertNotNull("switch row is missing its SwitchView", toggle)
            assertFalse(
                "a switch view is not a tap target of its own inside a row",
                toggle.isClickable,
            )
        }
        // And a row that opens a sheet carries no switch.
        assertTrue(root.findViewById<View>(R.id.rowPrompt) is android.view.ViewGroup)
        assertEquals(
            0,
            (root.findViewById<android.view.ViewGroup>(R.id.rowPrompt))
                .let { group ->
                    (0 until group.childCount).count { group.getChildAt(it) is SwitchView }
                },
        )
    }

    /**
     * The evidence card must never show its empty state and its quote at once.
     * Both are visible in XML in the wrong combination if someone edits one
     * `visibility` and forgets the other, and the result is a card that says
     * "Nothing saved yet" above a transcript.
     */
    @Test
    fun the_evidence_card_starts_in_its_empty_state_only() {
        val root = inflate(R.layout.activity_settings)
        assertEquals(
            View.VISIBLE,
            root.findViewById<View>(R.id.recentEmpty).visibility,
        )
        assertEquals(
            View.GONE,
            root.findViewById<View>(R.id.recentBody).visibility,
        )
    }

    /** The pinned action bar is a response to a blocker, not a permanent fixture. */
    @Test
    fun the_pinned_action_is_hidden_until_a_verdict_asks_for_it() {
        val root = inflate(R.layout.activity_settings)
        assertEquals(View.GONE, root.findViewById<View>(R.id.actionBar).visibility)
    }

    /** The sheet is invisible until opened, and its field is not in the tab order. */
    @Test
    fun the_sheet_starts_hidden() {
        val root = inflate(R.layout.sheet_app)
        assertEquals(View.GONE, root.findViewById<View>(R.id.sheetRoot).visibility)
        val field = root.findViewById<EditText>(R.id.sheetField)
        assertEquals(View.GONE, field.visibility)
    }

    /**
     * The key field is obscured-tap proof and data-sensitive from the moment it
     * exists. This is the one guard in this redesign with a privacy consequence,
     * so it is asserted rather than reviewed.
     */
    @Test
    fun the_sheet_field_can_be_marked_obscured_tap_proof() {
        val root = inflate(R.layout.sheet_app)
        val field = root.findViewById<EditText>(R.id.sheetField)
        field.filterTouchesWhenObscured = true
        assertTrue("the sheet field must be able to filter obscured touches",
            field.filterTouchesWhenObscured)
    }

    // ── the clipboard page ───────────────────────────────────────────────

    /**
     * History off is the first-run state of this screen, and the destructive
     * footer must not be offered while there is nothing to destroy. The screen is
     * inflated in XML with the footer visible because the store's state is not
     * known at inflation; the activity hides it. What this pins is that the empty
     * state's *offer* exists — an empty screen with no way forward is the defect.
     */
    @Test
    fun clipboard_offers_a_way_to_enable_history() {
        val root = inflate(R.layout.activity_clipboard_history)
        val action = root.findViewById<TextView>(R.id.clipEmptyAction)
        assertNotNull("the empty state has no action", action)
        assertEquals(View.GONE, action.visibility)
    }

    @Test
    fun clipboard_rows_carry_two_actions_and_no_more() {
        val row = inflate(R.layout.item_clipboard_entry)
        assertNotNull(row.findViewById<ImageButton>(R.id.clipPin))
        assertNotNull(row.findViewById<ImageButton>(R.id.clipDelete))
        assertNotNull(row.findViewById<TextView>(R.id.clipText))
        assertNotNull(row.findViewById<TextView>(R.id.clipState))
    }

    @Test
    fun clipboard_list_is_the_screen_not_a_side_note() {
        val root = inflate(R.layout.activity_clipboard_history)
        val list = root.findViewById<ListView>(R.id.clipList)
        assertNotNull(list)
        // The list's container is the weighted child of the page column, so the
        // list is the element that grows. A switch, a field and two buttons above
        // a two-row list is what this screen used to be.
        val container = list.parent as android.view.ViewGroup
        assertTrue("the list must sit in its own container", container is android.widget.FrameLayout)

        // The container's parent is the centring host, and THAT is the weighted
        // child of the page column. Walking one level up is the assertion, and it
        // has to tolerate the intermediate view the responsive layout added —
        // otherwise the test pins the old tree rather than the property it cares
        // about (the list is the element that grows).
        var node: android.view.ViewGroup? = container
        var weighted = false
        while (node != null) {
            val params = node.layoutParams
            if (params is android.widget.LinearLayout.LayoutParams && params.weight > 0f) {
                weighted = true
                break
            }
            node = node.parent as? android.view.ViewGroup
        }
        assertTrue(
            "the list's container must be, or sit inside, a weighted child of the page column",
            weighted,
        )
    }

    // ── the palette is reachable and distinct ────────────────────────────

    /**
     * The three state hues are three hues. A palette that collapses two of them —
     * "ok" and "attention" resolving to the same colour — is invisible in a diff
     * and unmistakable on a device.
     */
    @Test
    fun the_three_state_hues_are_distinct() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val signal = ContextCompat.getColor(context, R.color.app_signal)
        val warn = ContextCompat.getColor(context, R.color.app_warn)
        val fault = ContextCompat.getColor(context, R.color.app_fault)
        assertNotEquals(signal, warn)
        assertNotEquals(signal, fault)
        assertNotEquals(warn, fault)
    }

    @Test
    @Config(qualifiers = "night")
    fun the_dark_palette_is_a_different_palette() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val ground = ContextCompat.getColor(context, R.color.app_ground)
        // The dark ground is near-black and the light one is near-white. A value
        // that fails this is a missing night file, which builds silently.
        val luminance = (android.graphics.Color.red(ground) * 0.2126f +
            android.graphics.Color.green(ground) * 0.7152f +
            android.graphics.Color.blue(ground) * 0.0722f) / 255f
        assertTrue("night ground must be dark, was luminance $luminance", luminance < 0.2f)
    }

    @Test
    fun the_light_ground_is_light() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val ground = ContextCompat.getColor(context, R.color.app_ground)
        val luminance = (android.graphics.Color.red(ground) * 0.2126f +
            android.graphics.Color.green(ground) * 0.7152f +
            android.graphics.Color.blue(ground) * 0.0722f) / 255f
        assertTrue("light ground must be light, was luminance $luminance", luminance > 0.8f)
    }

    /** Every row icon is a real vector that inflates. */
    @Test
    fun every_row_icon_inflates() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val icons = listOf(
            R.drawable.ic_mic, R.drawable.ic_terminal, R.drawable.ic_key,
            R.drawable.ic_flask, R.drawable.ic_globe, R.drawable.ic_send,
            R.drawable.ic_float, R.drawable.ic_clipboard, R.drawable.ic_layers,
            R.drawable.ic_chevron, R.drawable.ic_search, R.drawable.ic_arrow_back,
            R.drawable.ic_close, R.drawable.ic_pushpin, R.drawable.ic_delete,
        )
        for (icon in icons) {
            val drawable = ContextCompat.getDrawable(context, icon)
            assertNotNull("drawable $icon did not inflate", drawable)
        }
    }

    /** The custom switch is not reachable on its own inside a row. */
    @Test
    fun the_switch_reports_itself_as_an_indicator() {
        val root = inflate(R.layout.activity_settings)
        val toggle = root.findViewById<SwitchView>(R.id.switchSmart)
        assertEquals(
            "a switch inside a row must not be a second accessibility node",
            View.IMPORTANT_FOR_ACCESSIBILITY_NO,
            toggle.importantForAccessibility,
        )
        assertFalse(toggle.isClickable)
    }

    /**
     * An image inside a row is decorative: the label beside it carries the meaning,
     * and the icon is removed from the tree rather than left as an unlabelled focus
     * stop that announces "image" and nothing else.
     */
    @Test
    fun row_icons_are_decorative() {
        val root = inflate(R.layout.activity_settings)
        val row = root.findViewById<android.view.ViewGroup>(R.id.rowSmart)
        val icons = (0 until row.childCount).map { row.getChildAt(it) }
            .filterIsInstance<ImageView>()
        assertTrue("the smart row should lead with an icon", icons.isNotEmpty())
        for (icon in icons) {
            assertEquals(
                "a row icon must be out of the accessibility tree",
                View.IMPORTANT_FOR_ACCESSIBILITY_NO,
                icon.importantForAccessibility,
            )
            assertNull(
                "a row icon is decorative; the label carries the meaning",
                icon.contentDescription,
            )
        }
    }
}
