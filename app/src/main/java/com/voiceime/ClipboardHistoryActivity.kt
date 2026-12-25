package com.voiceime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.Filter
import android.widget.Filterable
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.voiceime.ui.SwitchView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * The clipboard screen — the same material as settings, a different job.
 *
 * Settings is read once; this is scanned and acted on, so the geometry changes
 * (taller rows, larger text) and the palette does not. The screen has exactly
 * two controls per row — copy, and pin — because a clipboard's whole purpose is
 * to hand text back, and every other action is a way to lose it.
 *
 * Three states and no fourth:
 *  * history **off** — the empty state is the offer to turn it on, and the
 *    destructive footer is hidden, because there is nothing to destroy;
 *  * history on, **no entries** — a teaching state;
 *  * entries, **no filter hits** — "no matches", with the query quoted back.
 *
 * FLAG_SECURE: history never appears in a screenshot or the recents thumbnail.
 */
class ClipboardHistoryActivity : AppCompatActivity() {

    private lateinit var store: ClipboardStore
    private lateinit var adapter: EntryAdapter
    private lateinit var root: View
    private lateinit var bar: View
    private lateinit var list: ListView
    private lateinit var empty: View
    private lateinit var searchWrap: View
    private lateinit var search: EditText
    private lateinit var searchClear: View
    private lateinit var footer: View
    private lateinit var count: TextView
    private lateinit var toggle: SwitchView
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_clipboard_history)

        store = ClipboardStore.forContext(this)
        store.enabled = historyEnabled()
        bindViews()
        applyInsets()

        adapter = EntryAdapter(
            context = this,
            onTap = { entry -> commitEntry(entry) },
            onPin = { entry ->
                scope.launch {
                    adapter.setEntries(store.togglePinAsync(entry.id))
                    renderState()
                }
            },
            onDelete = { entry ->
                scope.launch {
                    adapter.setEntries(store.deleteAtAsync(entry.id))
                    renderState()
                }
            },
        )
        list.adapter = adapter

        toggle.isOn = store.enabled
        toggle.contentDescription = getString(R.string.app_history_title)
        bindToggle()
        bindSearch()
        bindFooter()
    }

    override fun onResume() {
        super.onResume()
        scope.launch {
            adapter.setEntries(store.loadAsync())
            renderState()
        }
    }

    /**
     * configChanges swallows recreation, so a window resize or rotation does not
     * re-inflate this screen. AdaptiveColumnLayout re-measures the list column
     * from the new window class on the next pass; re-requesting insets re-runs
     * the listener so the gutter paddings pick up the new configuration's
     * dimension values too.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ViewCompat.requestApplyInsets(root)
        root.requestLayout()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ═════════════════════════════════════════════════════════════════════
    // Wiring
    // ═════════════════════════════════════════════════════════════════════

    private fun bindViews() {
        root = findViewById(R.id.appRoot)
        bar = findViewById(R.id.clipBar)
        list = findViewById(R.id.clipList)
        empty = findViewById(R.id.clipEmpty)
        searchWrap = findViewById(R.id.clipSearchWrap)
        search = findViewById(R.id.clipSearch)
        searchClear = findViewById(R.id.clipSearchClear)
        footer = findViewById(R.id.clipFooter)
        count = findViewById(R.id.clipCount)
        toggle = findViewById(R.id.clipEnable)

        findViewById<View>(R.id.clipBack).setOnClickListener { finish() }
        // The empty state's button is the same action as the switch, offered where
        // a person who has just been told history is off is already looking.
        findViewById<View>(R.id.clipEmptyAction).setOnClickListener {
            toggle.isOn = true
            applyEnabled(true)
        }
    }

    /**
     * Insets, one owner. The list pads for the navigation bar so the last row can
     * scroll above it; the footer and the search pill take the sides. The IME inset
     * is unioned with the navigation bar rather than added, because under
     * edge-to-edge the window does not resize for the keyboard and the search field
     * is the only thing that can be under it.
     */
    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val underBars = maxOf(bars.bottom, ime.bottom)
            val gutter = resources.getDimensionPixelSize(R.dimen.app_gutter)

            root.updatePadding(left = bars.left, right = bars.right)
            // The app bar owns the status-bar inset: it is the top-most surface,
            // and its height is fixed, so the inset arrives as padding rather
            // than as a taller bar. The gutter is re-read on every inset pass so
            // a window resize across a tier updates it.
            bar.updatePadding(top = bars.top, right = gutter)
            // Search and footer are full-width rows; the list is the column that
            // AdaptiveColumnLayout caps to the window size class. All three carry
            // the same gutter.
            val searchLp = searchWrap.layoutParams as? ViewGroup.MarginLayoutParams
            if (searchLp != null &&
                (searchLp.marginStart != gutter || searchLp.marginEnd != gutter)
            ) {
                searchLp.marginStart = gutter
                searchLp.marginEnd = gutter
                searchWrap.layoutParams = searchLp
            }
            list.updatePadding(left = gutter, right = gutter, bottom = dp(16) + underBars)
            footer.updatePadding(left = gutter, right = gutter, bottom = dp(8) + underBars)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * The switch stands alone in the app bar, so it is its own target here — in
     * settings the row owns the tap, which is why [SwitchView] ships unclickable.
     * One of the two screens has to opt in, and this is the one.
     */
    private fun bindToggle() {
        toggle.contentDescription = getString(R.string.app_history_title)
        toggle.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        toggle.isClickable = true
        toggle.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            applyEnabled(!toggle.isOn)
        }
    }

    private fun applyEnabled(enabled: Boolean) {
        toggle.isOn = enabled
        scope.launch {
            withContext(Dispatchers.IO) {
                setClipboardEnabled(this@ClipboardHistoryActivity, enabled)
                // The helper builds its own store, so this screen's in-memory
                // snapshot has to be told as well.
                store.setEnabledAsync(enabled)
            }
            adapter.setEntries(store.snapshot())
            renderState()
        }
    }

    private fun bindSearch() {
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                searchClear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                adapter.setQuery(query)
            }
        })
        searchClear.setOnClickListener {
            search.setText("")
            search.clearFocus()
            getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(search.windowToken, 0)
        }
        search.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            ) {
                getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(search.windowToken, 0)
                true
            } else {
                false
            }
        }
    }

    private fun bindFooter() {
        findViewById<View>(R.id.clipClearUnpinned).setOnClickListener {
            scope.launch {
                adapter.setEntries(store.clearUnpinnedAsync())
                renderState()
            }
        }
        findViewById<View>(R.id.clipClearAll).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clip_clear_all)
                .setMessage(R.string.clip_clear_all_confirm)
                .setNegativeButton(R.string.app_sheet_cancel, null)
                .setPositiveButton(R.string.clip_delete) { _, _ ->
                    scope.launch {
                        store.clearAllAsync()
                        adapter.setEntries(store.snapshot())
                        renderState()
                    }
                }
                .show()
        }
    }

    // ═════════════════════════════════════════════════════════════════════
    // The three states
    // ═════════════════════════════════════════════════════════════════════

    /**
     * The whole screen's state in one place. Called on load, on every mutation and
     * from the adapter's filter publish, so the list, the empty state, the search
     * pill and the footer can never disagree about what is on screen.
     *
     * The rule that matters: **the destructive footer is hidden whenever there is
     * nothing to delete**, including while history is off. A permanently visible
     * "clear all" on an empty screen teaches people that buttons do nothing.
     */
    private fun renderState() {
        val enabled = store.enabled
        val storeEmpty = adapter.isStoreEmpty
        val visible = adapter.count
        val filtering = adapter.currentQuery.isNotEmpty()

        toggle.isOn = enabled
        searchWrap.visibility = if (enabled && !storeEmpty) View.VISIBLE else View.GONE

        val showEmpty = !enabled || visible == 0
        empty.visibility = if (showEmpty) View.VISIBLE else View.GONE
        list.visibility = if (showEmpty) View.GONE else View.VISIBLE
        footer.visibility = if (enabled && !storeEmpty) View.VISIBLE else View.GONE

        if (enabled && !storeEmpty) {
            count.text = resources.getQuantityString(
                R.plurals.clip_count,
                visible,
                visible,
            ) + " · " + getString(R.string.clip_saving)
        } else if (enabled) {
            count.text = getString(R.string.clip_saving)
        } else {
            count.text = getString(R.string.clip_not_saving)
        }

        if (!showEmpty) return

        val title = findViewById<TextView>(R.id.clipEmptyTitle)
        val hint = findViewById<TextView>(R.id.clipEmptyHint)
        val action = findViewById<TextView>(R.id.clipEmptyAction)

        when {
            !enabled -> {
                title.setText(R.string.clip_off_title)
                hint.setText(R.string.clip_off_hint)
                action.visibility = View.VISIBLE
            }
            filtering -> {
                title.text = getString(R.string.clip_no_matches, adapter.currentQuery)
                hint.text = ""
                hint.visibility = View.GONE
                action.visibility = View.GONE
            }
            else -> {
                title.setText(R.string.clip_empty_title)
                hint.setText(R.string.clip_empty_hint)
                hint.visibility = View.VISIBLE
                action.visibility = View.GONE
            }
        }
    }

    /** Re-copying an entry, then leaving — the row's only action. */
    private fun commitEntry(entry: ClipboardEntry) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("voice-ime", entry.text)
            // Re-copying must not lose the flag the IME set on capture.
            if (entry.isSensitive) markClipSensitive(clip.description)
            cm.setPrimaryClip(clip)
        } catch (_: Exception) {
            return
        }
        if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.S_V2) {
            android.widget.Toast.makeText(this, R.string.ime_copied_paste, android.widget.Toast.LENGTH_SHORT)
                .show()
        }
        finish()
    }

    private fun historyEnabled(): Boolean =
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    companion object {
        const val PREFS = "voice_ime_clipboard"
        const val KEY_ENABLED = "history_enabled"
        const val KEY_MAX_COUNT = "history_max_count"
        const val KEY_TTL_MS = "history_ttl_ms"

        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false)

        /**
         * Single toggle both screens route through: flips the pref and applies it
         * to the store (disabling deletes history files). Synchronous file IO —
         * callers must be off the main thread.
         */
        fun setClipboardEnabled(context: Context, checked: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, checked).apply()
            ClipboardStore.forContext(context).setEnabled(checked)
        }

        fun maxCount(context: Context): Int =
            ClipboardPolicy.clampMaxUnpinned(
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(KEY_MAX_COUNT, ClipboardPolicy.DEFAULT_MAX_UNPINNED),
            )

        fun ttlMs(context: Context): Long =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_TTL_MS, ClipboardPolicy.DEFAULT_TTL_MS)
    }

    private class ViewHolder(view: View) {
        val text: TextView = view.findViewById(R.id.clipText)
        val state: TextView = view.findViewById(R.id.clipState)
        val mark: View = view.findViewById(R.id.clipMark)
        val pin: ImageButton = view.findViewById(R.id.clipPin)
        val delete: ImageButton = view.findViewById(R.id.clipDelete)
    }

    private inner class EntryAdapter(
        private val context: Context,
        private val onTap: (ClipboardEntry) -> Unit,
        private val onPin: (ClipboardEntry) -> Unit,
        private val onDelete: (ClipboardEntry) -> Unit,
    ) : BaseAdapter(), Filterable {

        @Volatile
        private var all: List<ClipboardEntry> = emptyList()
        private var shown: List<ClipboardEntry> = emptyList()
        private val inflater = LayoutInflater.from(context)

        // Resolved once. Per-bind getColor/ColorStateList churn showed up in scroll
        // traces on low-end devices, and this list is the one screen that scrolls.
        private val pinnedTint = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.app_rule),
        )
        private val unpinnedTint = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.app_ink_ghost),
        )
        private val pinHint = context.getString(R.string.clip_pin)
        private val unpinHint = context.getString(R.string.clip_unpin)
        private val pinnedLabel = context.getString(R.string.clip_meta_pinned)

        /** Latest search text; UI thread only — never touched from the filter worker. */
        var currentQuery: String = ""
            private set

        /** True when the backing store holds nothing (vs. a filter hiding everything). */
        val isStoreEmpty: Boolean
            get() = all.isEmpty()

        fun setEntries(entries: List<ClipboardEntry>) {
            all = entries
            entryFilter.filter(currentQuery)
        }

        fun setQuery(query: String) {
            currentQuery = query
            entryFilter.filter(query)
        }

        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): ClipboardEntry = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView
                ?: inflater.inflate(R.layout.item_clipboard_entry, parent, false)
            val holder = (view.tag as? ViewHolder) ?: ViewHolder(view).also { view.tag = it }
            val entry = getItem(position)

            holder.text.text = ClipboardPolicy.sanitizePreview(entry)
            holder.state.text = buildString {
                append(age(entry.createdAtMs))
                if (entry.isPinned) {
                    append(" · ")
                    append(pinnedLabel)
                }
            }
            holder.mark.visibility = if (entry.isPinned) View.VISIBLE else View.INVISIBLE
            holder.pin.contentDescription = if (entry.isPinned) unpinHint else pinHint
            holder.pin.imageTintList = if (entry.isPinned) pinnedTint else unpinnedTint
            holder.pin.setOnClickListener { onPin(entry) }
            holder.delete.setOnClickListener { onDelete(entry) }
            view.contentDescription = context.getString(
                R.string.clip_row_description,
                ClipboardPolicy.sanitizePreview(entry),
            )
            view.setOnClickListener { onTap(entry) }
            return view
        }

        /** Same three buckets as the settings card, so age reads the same in both. */
        private fun age(createdAtMs: Long): String {
            val minutes = abs(System.currentTimeMillis() - createdAtMs) / 60_000L
            return when {
                minutes < 1 -> context.getString(R.string.clip_meta_just_now)
                minutes < 60 -> context.getString(R.string.clip_meta_minutes, minutes.toInt())
                minutes < 60 * 24 ->
                    context.getString(R.string.clip_meta_hours, (minutes / 60).toInt())
                else -> context.getString(R.string.clip_meta_days, (minutes / (60 * 24)).toInt())
            }
        }

        override fun getFilter(): Filter = entryFilter

        // A single instance so requests serialize: overlapping setEntries/setQuery
        // calls cannot interleave worker passes.
        private val entryFilter = object : Filter() {
            override fun performFiltering(constraint: CharSequence?): FilterResults {
                val snapshot = all
                val q = constraint?.toString().orEmpty().trim()
                val result = if (q.isEmpty()) {
                    snapshot
                } else {
                    snapshot.filter { it.text.contains(q, ignoreCase = true) }
                }
                return FilterResults().apply {
                    values = result
                    count = result.size
                }
            }

            @Suppress("UNCHECKED_CAST")
            override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                shown = (results?.values as? List<ClipboardEntry>) ?: all
                notifyDataSetChanged()
                renderState()
            }
        }
    }
}
