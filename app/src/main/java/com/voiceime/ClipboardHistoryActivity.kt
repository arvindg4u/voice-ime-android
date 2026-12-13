package com.voiceime

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.Filter
import android.widget.Filterable
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full clipboard-history manager (M3 chrome over a ListView adapter).
 * FLAG_SECURE: history never appears in screenshots or the recent-apps thumbnail.
 */
class ClipboardHistoryActivity : AppCompatActivity() {

    private lateinit var store: ClipboardStore
    private lateinit var adapter: EntryAdapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        AppAppearance.applyTo(this)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_clipboard_history)

        findViewById<MaterialButton>(R.id.navSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
        store = ClipboardStore.forContext(this)
        store.enabled = historyEnabled()
        adapter = EntryAdapter(
            context = this,
            onTap = { entry -> commitEntry(entry) },
            onPin = { entry ->
                scope.launch {
                    val updated = store.togglePinAsync(entry.id)
                    adapter.setEntries(updated)
                    updateEmptyState()
                }
            },
            onDelete = { entry ->
                scope.launch {
                    val updated = store.deleteAtAsync(entry.id)
                    adapter.setEntries(updated)
                    updateEmptyState()
                }
            },
        )

        findViewById<ListView>(R.id.clipList).adapter = adapter

        val enableSwitch = findViewById<MaterialSwitch>(R.id.clipEnable)
        enableSwitch.isChecked = store.enabled
        enableSwitch.setOnCheckedChangeListener { _, checked ->
            scope.launch {
                withContext(Dispatchers.IO) {
                    setClipboardEnabled(this@ClipboardHistoryActivity, checked)
                    // The helper constructs its own store instance, so sync this screen's in-memory snapshot.
                    store.setEnabledAsync(checked)
                }
                adapter.setEntries(store.snapshot())
                updateEmptyState()
            }
        }

        findViewById<EditText>(R.id.clipSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                adapter.setQuery(s?.toString().orEmpty())
            }
        })

        updateEmptyState()
        findViewById<MaterialButton>(R.id.clipClearUnpinned).setOnClickListener {
            scope.launch {
                val updated = store.clearUnpinnedAsync()
                adapter.setEntries(updated)
                updateEmptyState()
            }
        }
        findViewById<MaterialButton>(R.id.clipClearAll).setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage(R.string.clipboard_clear_all_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    scope.launch {
                        store.clearAllAsync()
                        adapter.setEntries(store.snapshot())
                        updateEmptyState()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        scope.launch {
            val entries = store.loadAsync()
            adapter.setEntries(entries)
            updateEmptyState()
        }
    }

    /**
     * Empty-state driver (also called from the adapter's publishResults,
     * which runs on the UI thread): teaching view when the store is empty,
     * "no matches" when a search filter hides everything.
     */
    private fun updateEmptyState() {
        val empty = adapter.isEmpty
        findViewById<View>(R.id.clipEmpty)?.visibility =
            if (empty) View.VISIBLE else View.GONE
        findViewById<ListView>(R.id.clipList)?.visibility =
            if (empty) View.GONE else View.VISIBLE
        if (!empty) return
        val title = findViewById<TextView>(R.id.clipEmptyTitle) ?: return
        val hint = findViewById<TextView>(R.id.clipEmptyHint) ?: return
        if (adapter.isStoreEmpty) {
            title.setText(R.string.clipboard_empty_title)
            hint.setText(R.string.clipboard_empty_hint)
        } else {
            title.text = getString(R.string.clipboard_no_matches, adapter.currentQuery)
            hint.text = ""
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun commitEntry(entry: ClipboardEntry) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("voice-ime", entry.text)
            // Re-copying must not lose the flag the IME set on capture.
            if (entry.isSensitive) markClipSensitive(clip.description)
            cm.setPrimaryClip(clip)
        } catch (e: Exception) {
            // Clipboard unavailable; nothing to commit.
            return
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            Toast.makeText(this, R.string.ime_copied_paste, Toast.LENGTH_SHORT).show()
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
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

        /**
         * Single toggle both screens route through: flips the pref and applies
         * it to the store (disabling deletes history files). Synchronous file
         * IO — callers must be off the main thread.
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
        val clipTime: TextView = view.findViewById(R.id.clipTime)
        val clipText: TextView = view.findViewById(R.id.clipText)
        val clipState: TextView = view.findViewById(R.id.clipState)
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

        // Resolved once — per-bind getColor/ColorStateList churn showed up in
        // scroll traces on low-end devices.
        private val pinnedTint = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.app_ink),
        )
        private val unpinnedTint = ColorStateList.valueOf(
            ContextCompat.getColor(context, android.R.color.darker_gray),
        )
        private val pinnedLabel = context.getString(R.string.clipboard_pinned)
        private val unpinnedLabel = context.getString(R.string.clipboard_unpinned)
        private val pinHint = context.getString(R.string.clipboard_pin)
        private val unpinHint = context.getString(R.string.clipboard_unpin)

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
            holder.clipTime.text = android.text.format.DateUtils.getRelativeTimeSpanString(
                entry.createdAtMs, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
            )
            holder.clipText.text = ClipboardPolicy.sanitizePreview(entry)
            holder.clipState.text = if (entry.isPinned) pinnedLabel else unpinnedLabel
            holder.pin.contentDescription = if (entry.isPinned) unpinHint else pinHint
            // Pinned rows glow with the dynamic accent; unpinned stay neutral.
            holder.pin.imageTintList = if (entry.isPinned) pinnedTint else unpinnedTint
            holder.pin.setOnClickListener { onPin(entry) }
            holder.delete.setOnClickListener { onDelete(entry) }
            view.setOnClickListener { onTap(entry) }
            return view
        }

        override fun getFilter(): Filter = entryFilter

        // Single instance so requests serialize: overlapping setEntries/setQuery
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
                updateEmptyState()
            }
        }
    }
}
