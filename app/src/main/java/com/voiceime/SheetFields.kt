package com.voiceime

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.widget.NestedScrollView

/**
 * A settings sheet's content, and the fields it moved.
 *
 * ## Why this exists
 *
 * The settings screen shows a field by moving it into a dialog and moving it back
 * on dismiss. Three separate crashes came out of doing that by hand, and each was
 * a rule about *which view may be handed to a dialog*:
 *
 *  1. The container passed to `setView` must not itself be attached. A view given
 *     to `setView` is added to AlertController's custom panel, which already has a
 *     parent, so `SettingsActivity`'s old `settingsFieldHost` — which sat in the
 *     screen's `ScrollView` — threw `The specified child already has a parent` on
 *     every row.
 *  2. The view passed to `setView` must be the **container**, never a moved field.
 *     A moved field has just been added to a container, so it has a parent, and
 *     `setView` on it throws the same error. This is why this class exposes
 *     [Sheet.content] and nothing else: the caller cannot pass the wrong view
 *     because it is never offered one.
 *  3. What moves is the field's `TextInputLayout`, never the bare `EditText`. A
 *     `TextInputLayout` caches its `EditText` and throws `We already have an
 *     EditText, can only have one` when a second is added; the wrapper is also
 *     what carries the hint, the outline and the password toggle.
 *
 * The wrapper is passed in by the caller, resolved **by id**. It must not be found
 * by walking up from the `EditText`: TextInputLayout's own documentation says the
 * hierarchy under it "is NOT guaranteed to match the view hierarchy as written in
 * XML", so `getParent()` "may not return the TextInputLayout itself, but rather an
 * intermediate View" — and a wrapper resolved that way silently degrades to the
 * bare field, which is crash 3 again.
 */
internal object SheetFields {

    /** What a caller needs to show a sheet and take it down again. */
    internal class Sheet(
        /** Pass this to `setView`. It `is` an unattached container, by construction. */
        val content: ViewGroup,
        private val moved: List<Moved>,
    ) {
        /** Puts every moved wrapper back where it came from, innermost last. */
        fun restore() {
            moved.asReversed().forEach { it.restore() }
        }
    }

    /**
     * A wrapper that has been moved, and the place it came from. `internal` rather
     * than `private` because [Sheet]'s constructor names it and [Sheet] is
     * `internal` — a wider declaration may not expose a narrower type. It stays
     * inside this module either way.
     */
    internal class Moved(private val view: View, private val home: ViewGroup, private val index: Int) {
        fun restore() {
            (view.parent as? ViewGroup)?.removeView(view)
            view.visibility = View.GONE
            home.addView(view, index)
        }
    }

    /**
     * Moves each wrapper in [wrappers] into a fresh, unattached container.
     *
     * [scroll] wraps the fields in a `NestedScrollView`, because AlertController
     * does not scroll custom content that carries no message — two fields in
     * landscape would otherwise be clipped with no way to reach the second.
     */
    fun open(context: Context, wrappers: List<View>, scroll: Boolean): Sheet {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val moved = wrappers.map { wrapper ->
            val home = wrapper.parent as ViewGroup
            val index = home.indexOfChild(wrapper)
            home.removeView(wrapper)
            column.addView(wrapper, matchWidthParams())
            Moved(wrapper, home, index)
        }
        val content = if (scroll) {
            NestedScrollView(context).apply { addView(column, matchWidthParams()) }
        } else {
            column
        }
        return Sheet(content, moved)
    }

    fun matchWidthParams() =
        ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
}
