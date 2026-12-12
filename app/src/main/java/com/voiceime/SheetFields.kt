package com.voiceime

import android.view.View
import android.view.ViewGroup

/**
 * Moving a settings field's `TextInputLayout` into a dialog and putting it back.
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
 * Callers pass the wrapper itself, resolved by **id**. They must not reach it by
 * walking up from the `EditText`: TextInputLayout's own documentation says the
 * hierarchy under it "is NOT guaranteed to match the view hierarchy as written in
 * XML", so `getParent()` on the field "may not return the TextInputLayout itself,
 * but rather an intermediate View" — and a wrapper found that way silently
 * resolves to the bare field, which is the crash this object exists to prevent.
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
 *    has a parent`. This object only ever adds to whatever caller supplies, so the
 *    caller supplies a fresh, unattached container.
 */
internal object SheetFields {

    /** A wrapper that has been moved, and the place it came from. */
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
     * Moves [wrapper]'s `TextInputLayout` into [destination], which must not be
     * attached to a window. Returns the handle that puts it back.
     */
    fun move(wrapper: View, destination: ViewGroup): Moved {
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