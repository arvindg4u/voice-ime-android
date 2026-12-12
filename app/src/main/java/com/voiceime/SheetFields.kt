package com.voiceime

import android.view.View
import android.view.ViewGroup
import com.google.android.material.textfield.TextInputLayout

/**
 * Moving a settings field into a dialog and putting it back.
 *
 * Extracted from `SettingsActivity` so the round trip can be executed by a test
 * without launching the activity — and the activity cannot be launched under
 * Robolectric at all, because `SettingsStore` builds an
 * `EncryptedSharedPreferences` and Robolectric has no `AndroidKeyStore`
 * (robolectric#1518, `KeyStoreException: AndroidKeyStore not found`). A fake
 * KeyStore provider would be a hundred lines of `KeyStoreSpi`/`KeyGeneratorSpi`
 * that nothing on this machine can verify, so the mechanism moves out instead of
 * the environment moving in.
 *
 * Two rules live here, and both were crashes when they did not:
 *
 *  * **The wrapper moves, never the bare `EditText`.** A `TextInputLayout` caches
 *    its `EditText` and throws `We already have an EditText, can only have one`
 *    when a second is added, so handing it the field directly broke the second
 *    open. The wrapper is also what carries the hint, the outline and the
 *    password toggle, so moving the field alone shows an unlabelled box.
 *  * **The destination must be unattached.** A view passed to a dialog's `setView`
 *    is added to a panel that already has a parent; handing it a container that
 *    itself sits in the screen's `ScrollView` throws `The specified child already
 *    has a parent`. This object only ever adds to whatever caller supplies, so
 *    the caller supplies a fresh, unattached container.
 */
internal object SheetFields {

    /** A field that has been moved, and the place it came from. */
    internal class Moved(
        val view: View,
        private val home: ViewGroup,
        private val index: Int,
    ) {
        /** Detaches from wherever it now sits and puts it back where it started. */
        fun restore() {
            (view.parent as? ViewGroup)?.removeView(view)
            view.visibility = View.GONE
            home.addView(view, index)
        }
    }

    /**
     * The `TextInputLayout` wrapping a field. Each field is declared directly
     * inside its wrapper, so the parent *is* the wrapper — no tag or duplicated id
     * to keep in sync, and no way for the pairing to drift. A view that already is
     * a wrapper is returned as-is.
     */
    fun wrapperOf(field: View): View =
        if (field is TextInputLayout) field else (field.parent as? TextInputLayout) ?: field

    /**
     * Moves [field]'s wrapper into [destination], which must not be attached to a
     * window. Returns the handle that puts it back.
     */
    fun move(field: View, destination: ViewGroup): Moved {
        val wrapper = wrapperOf(field)
        val home = wrapper.parent as ViewGroup
        val index = home.indexOfChild(wrapper)
        home.removeView(wrapper)
        destination.addView(wrapper, matchWidthParams())
        return Moved(wrapper, home, index)
    }

    fun matchWidthParams() =
        ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
}