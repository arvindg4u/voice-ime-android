package com.voiceime

import android.view.ContextThemeWrapper
import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The field round trip behind the settings sheets.
 *
 * Runs against the extracted `SheetFields` rather than a launched
 * `SettingsActivity`, because the activity cannot be launched here: its
 * `SettingsStore` builds an `EncryptedSharedPreferences`, and Robolectric has no
 * `AndroidKeyStore` (robolectric#1518). Extracting the mechanism is what makes the
 * reproduction possible at all; a fake KeyStore provider would be unverifiable
 * machinery in exchange.
 *
 * The screen is built by hand to the shape the real layout declares: a field
 * inside its own `TextInputLayout`, inside a home container.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SheetFieldsTest {

    /**
     * A context on the app's own theme. Material components enforce it and throw
     * `IllegalArgumentException` when built on a bare application context, which
     * carries no theme at all.
     */
    private fun context() =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_VoiceIme)

    /** One wrapper, its field, and the home container that holds the wrapper. */
    private class Field(val home: LinearLayout, val field: TextInputEditText, val wrapper: TextInputLayout)

    private fun field(): Field {
        val wrapper = TextInputLayout(context()).apply { hint = "field" }
        val edit = TextInputEditText(context())
        wrapper.addView(edit)
        val home = LinearLayout(context())
        home.addView(wrapper)
        return Field(home, edit, wrapper)
    }

    @Test
    fun `moving takes the wrapper out of home and into the sheet`() {
        val f = field()
        val sheet = LinearLayout(context())

        val moved = SheetFields.move(f.wrapper, sheet)

        assertSame("the wrapper is what moved", f.wrapper, moved.view)
        assertEquals(0, f.home.childCount)
        assertEquals(1, sheet.childCount)
        assertSame(f.wrapper, sheet.getChildAt(0))
        // The field travelled inside its wrapper, so hint and outline came with it.
        assertNotNull("the field left the wrapper", f.field.parent)
    }

    @Test
    fun `restoring puts the wrapper back where it came from, hidden`() {
        val f = field()
        val sheet = LinearLayout(context())

        SheetFields.move(f.wrapper, sheet).restore()

        assertEquals(0, sheet.childCount)
        assertEquals(1, f.home.childCount)
        assertSame(f.wrapper, f.home.getChildAt(0))
        assertEquals("hidden at rest, as the layout declares it", View.GONE, f.wrapper.visibility)
    }

    /**
     * The crash that shipped: a second open. A `TextInputLayout` refuses a second
     * `EditText`, so a design that moved the bare field threw
     * `We already have an EditText, can only have one` here.
     */
    @Test
    fun `the round trip survives being repeated`() {
        val f = field()
        repeat(3) {
            val sheet = LinearLayout(context())
            SheetFields.move(f.wrapper, sheet).restore()
        }
        assertSame(f.wrapper, f.home.getChildAt(0))
    }

    /**
     * The other crash that shipped: a destination that already has a parent. The
     * caller must pass a fresh container; this pins that Android refuses an
     * attached one, so the failure is diagnosable rather than silent.
     */
    @Test
    fun `an attached destination is refused the way the framework refuses it`() {
        val f = field()
        val attached = LinearLayout(context())
        LinearLayout(context()).addView(attached)

        val threw = try {
            attached.addView(f.wrapper)
            false
        } catch (_: IllegalStateException) {
            true
        }

        assertTrue("a view already in a hierarchy must not be re-added silently", threw)
    }

    @Test
    fun `two wrappers move into one column and both come back`() {
        val a = field()
        val b = field()
        val column = LinearLayout(context()).apply { orientation = LinearLayout.VERTICAL }

        val moved = listOf(a, b).map { SheetFields.move(it.wrapper, column) }
        assertEquals(2, column.childCount)
        assertEquals(0, a.home.childCount)
        assertEquals(0, b.home.childCount)

        moved.asReversed().forEach { it.restore() }

        assertEquals(0, column.childCount)
        assertSame(a.wrapper, a.home.getChildAt(0))
        assertSame(b.wrapper, b.home.getChildAt(0))
    }
}