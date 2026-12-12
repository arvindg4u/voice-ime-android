package com.voiceime

import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    /**
     * `Sheet.content` is what a caller hands to `setView`. It has to be **the**
     * container, and that container has to be unattached: a view passed to
     * `setView` is added to AlertController's custom panel, so one that already
     * has a parent throws `The specified child already has a parent`. Getting this
     * wrong — by offering the moved *field*, which always has a parent right after
     * being moved — is what crashed the device build.
     */
    @Test
    fun `the sheet's content is an unattached container, not the moved field`() {
        val f = field()

        val sheet = SheetFields.open(context(), listOf(f.wrapper), scroll = false)

        assertNull("content must have no parent, or setView throws", sheet.content.parent)
        assertTrue("content must be a container", sheet.content is ViewGroup)
        assertTrue("the moved wrapper is inside content", f.wrapper.parent === sheet.content)
    }

    @Test
    fun `moving takes the wrapper out of home and into the sheet`() {
        val f = field()

        val sheet = SheetFields.open(context(), listOf(f.wrapper), scroll = false)

        assertEquals(0, f.home.childCount)
        assertEquals(1, sheet.content.childCount)
        assertSame(f.wrapper, sheet.content.getChildAt(0))
        // The field travelled inside its wrapper, so hint and outline came with it.
        // Tested by descending the container's own tree rather than by asking the
        // field for its parent: TextInputLayout documents that its internal
        // hierarchy need not match the XML, so the field's direct parent is an
        // intermediate view, not the wrapper.
        assertTrue("the field left the wrapper", sheet.content.contains(f.field))
    }

    private fun ViewGroup.contains(view: View): Boolean {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child === view) return true
            if (child is ViewGroup && child.contains(view)) return true
        }
        return false
    }

    @Test
    fun `restoring puts the wrapper back where it came from, hidden`() {
        val f = field()

        SheetFields.open(context(), listOf(f.wrapper), scroll = false).restore()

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
            SheetFields.open(context(), listOf(f.wrapper), scroll = false).restore()
        }
        assertSame(f.wrapper, f.home.getChildAt(0))
        assertNotNull(f.field.parent)
    }

    /** The scroll wrapper is a container too, so `setView` accepts it. */
    @Test
    fun `a scrolling sheet is still unattached at its top`() {
        val a = field()
        val b = field()

        val sheet = SheetFields.open(context(), listOf(a.wrapper, b.wrapper), scroll = true)

        assertNull(sheet.content.parent)
        assertTrue(sheet.content.childCount == 1)
    }

    @Test
    fun `two wrappers move into one column and both come back`() {
        val a = field()
        val b = field()

        val sheet = SheetFields.open(context(), listOf(a.wrapper, b.wrapper), scroll = false)
        assertEquals(0, a.home.childCount)
        assertEquals(0, b.home.childCount)

        sheet.restore()

        assertSame(a.wrapper, a.home.getChildAt(0))
        assertSame(b.wrapper, b.home.getChildAt(0))
    }
}
