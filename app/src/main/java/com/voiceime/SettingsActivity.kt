package com.voiceime

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.voiceime.ui.AdaptiveColumnLayout
import com.voiceime.ui.SwitchView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * The app surface — all of this app that is not the keyboard.
 *
 * ## The shape of this screen (ADR 0014)
 *
 * An instrument panel, not a form. Three questions in the order a person asks
 * them, each answered by a **form** before a word is read:
 *
 *  1. *Does this work?* — [renderStatus]: one card, one rule, one chip, two facts.
 *     The verdict is a sentence; the detail is the one action to take.
 *  2. *What did it last hear?* — [renderRecent]: the newest saved clip, so "it
 *     works" is evidence rather than a green dot.
 *  3. *How do I change it?* — five rows carry their value and open one shared
 *     sheet ([openSheet]); two rows carry a switch and commit on tap.
 *
 * ## What is deliberately absent
 *
 * There is **no global Save**. Every control commits on the gesture that changes
 * it. The previous screen had one button at the bottom of a long form, which meant
 * a switch either committed silently or waited for it, unpredictably, and no row
 * could say which. That is a form's contract; this is not a form.
 *
 * ## Privacy (unchanged, and load-bearing)
 *
 * FLAG_SECURE — a screen that can show an API key and a transcript must not appear
 * in a screenshot or the recents thumbnail. The key field is also
 * `filterTouchesWhenObscured` and `ACCESSIBILITY_DATA_SENSITIVE` on API 34+, so a
 * tap overlay or a non-assistive accessibility service cannot read it. Keys still
 * go nowhere but [LlmClient.transcribe].
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var settings: SettingsStore
    private val llm by lazy { LlmClient() }

    // ── page ─────────────────────────────────────────────────────────────
    private lateinit var root: View
    private lateinit var appBar: View
    private lateinit var columnHost: View
    private lateinit var appColumn: View
    private lateinit var scroller: View
    private lateinit var actionBar: View
    private lateinit var actionBarButton: TextView
    private lateinit var statusCard: View
    private lateinit var statusRail: View
    private lateinit var statusChip: TextView
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var statusKeyboard: TextView
    private lateinit var statusFloating: TextView
    private lateinit var appBarDot: View

    // ── sheet ────────────────────────────────────────────────────────────
    private lateinit var sheetRoot: View
    private lateinit var sheetHost: AdaptiveColumnLayout
    private lateinit var sheetPanel: View
    private lateinit var sheetTitle: TextView
    private lateinit var sheetSupport: TextView
    private lateinit var sheetBody: TextView
    private lateinit var sheetField: EditText
    private lateinit var sheetCounter: TextView
    private lateinit var sheetError: TextView
    private lateinit var sheetResult: TextView
    private lateinit var sheetPrimary: TextView
    private lateinit var sheetSecondary: TextView

    /** What Done does for the sheet that is open; null when none is. */
    private var sheetCommit: ((String) -> Unit)? = null

    /** Guards the sheet's own programmatic `setText` from its watcher. */
    private var muted = false

    /** The watcher attached to the current sheet, so exactly one is ever live. */
    private var liveWatcher: TextWatcher? = null

    private enum class SheetKind { NONE, KEYS, MODEL, ENDPOINT, PROMPT, FLOATING, TEST }

    private var sheetKind = SheetKind.NONE

    companion object {
        private val MODEL_PATTERN = Regex("^[A-Za-z0-9._-]+$")
        private const val MAX_MODEL_CHARS = 96
    }

    private enum class Verdict { READY, SELECT, ENABLE }

    private data class State(
        val selected: Boolean,
        val enabled: Boolean,
        val floatingEnabled: Boolean,
        val floatingConnected: Boolean,
        val batteryLimited: Boolean,
    ) {
        val verdict: Verdict = when {
            selected -> Verdict.READY
            enabled -> Verdict.SELECT
            else -> Verdict.ENABLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Before super: window flags must be set before the decor exists, and this
        // normalises API 26-34 to the edge-to-edge behaviour targetSdk 35 gets for
        // free on Android 15+.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_settings)
        settings = SettingsStore(this)

        bindViews()
        applyInsets()
        bindPage()
        bindSheet()
        installBackHandler()
    }

    /**
     * `android:configChanges` includes `screenSize`, `smallestScreenSize` and
     * `orientation`, so this activity is NOT recreated when the window crosses a
     * size-class boundary — a phone rotated to landscape, a tablet entering split
     * screen, a foldable opened, a desktop window dragged. Android updates the
     * Resources configuration in place and calls this method instead.
     *
     * Re-applied here: the sheet's width class (floating vs bottom, and its
     * background), the page chrome through the inset listener (gutter and sheet
     * margins are re-read from the new configuration), and render()'s values.
     * The columns and the sheet panel themselves are measured live by
     * [AdaptiveColumnLayout], so they need no callback to follow the window.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySheetShape()
        ViewCompat.requestApplyInsets(root)
        root.requestLayout()
        render()
    }

    override fun onResume() {
        super.onResume()
        // Everything this page reports can change while it is in the background:
        // the keyboard can be enabled elsewhere, the OEM battery manager can stop
        // the floating service, a clip can be saved from another app.
        render()
    }

    // ═════════════════════════════════════════════════════════════════════
    // Wiring
    // ═════════════════════════════════════════════════════════════════════

    private fun bindViews() {
        root = findViewById(R.id.appRoot)
        appBar = findViewById(R.id.appBar)
        columnHost = findViewById(R.id.appColumnHost)
        appColumn = findViewById(R.id.appColumn)
        scroller = findViewById(R.id.appScroll)
        actionBar = findViewById(R.id.actionBar)
        actionBarButton = findViewById(R.id.actionBarButton)
        statusCard = findViewById(R.id.statusCard)
        statusRail = findViewById(R.id.statusRail)
        statusChip = findViewById(R.id.statusChip)
        statusTitle = findViewById(R.id.statusTitle)
        statusDetail = findViewById(R.id.statusDetail)
        statusKeyboard = findViewById(R.id.statusKeyboardValue)
        statusFloating = findViewById(R.id.statusFloatingValue)
        appBarDot = findViewById(R.id.appBarDot)

        sheetRoot = findViewById(R.id.sheetRoot)
        sheetHost = findViewById(R.id.sheetHost)
        sheetHost.mode = AdaptiveColumnLayout.Mode.SHEET
        sheetPanel = findViewById(R.id.sheetPanel)
        sheetTitle = findViewById(R.id.sheetTitle)
        sheetSupport = findViewById(R.id.sheetSupport)
        sheetBody = findViewById(R.id.sheetBody)
        sheetField = findViewById(R.id.sheetField)
        sheetCounter = findViewById(R.id.sheetCounter)
        sheetError = findViewById(R.id.sheetError)
        sheetResult = findViewById(R.id.sheetResult)
        sheetPrimary = findViewById(R.id.sheetPrimary)
        sheetSecondary = findViewById(R.id.sheetSecondary)

        // The key field is protected once, here, and never re-created: the sheet is
        // a single reusable view graph.
        sheetField.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            sheetField.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
    }

    /**
     * One owner of inset geometry for the whole window.
     *
     * Three regions, three answers, and each is deliberate:
     *  * the page takes the status bar **and the display cutout**, because on a
     *    cutout device in landscape the notch is on a *vertical* edge and padding
     *    the top alone slides content under it;
     *  * the pinned action bar and the sheet take the navigation bar, so a thumb
     *    does not land on the gesture handle;
     *  * both take `max(nav, ime)`, not the sum. Under edge-to-edge the window no
     *    longer resizes for the keyboard, so `adjustResize` is a no-op and the IME
     *    inset is the only thing that lifts a field above the keys. The IME inset
     *    already spans the navigation bar, so adding both leaves a nav-bar gap
     *    floating above the keyboard.
     */
    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val underBars = maxOf(bars.bottom, ime.bottom)

            val config = resources.configuration
            val density = resources.displayMetrics.density
            val size = WindowSizeClassPolicy.of(
                config.screenWidthDp.toFloat(),
                config.screenHeightDp.toFloat(),
            )
            val gutter = resources.getDimensionPixelSize(R.dimen.app_gutter)
            val floating = WindowSizeClassPolicy.sheetFloating(size.width)
            val sheetMargin = if (floating) {
                (WindowSizeClassPolicy.sheetMarginDp(size.height) * density).toInt()
            } else {
                0
            }

            // The app BAR owns the status-bar inset, not the page: the bar is
            // above the scroller, and giving the page the inset would leave the
            // title sitting under the clock. A fixed-height M3 app bar takes its
            // inset as padding rather than by growing.
            appBar.updatePadding(
                left = gutter + bars.left,
                right = gutter + bars.right,
                top = bars.top,
            )
            // CUTOUT AND BARS GO ON THE HOST, NOT THE COLUMN.
            //
            // The column carries its own gutter, and AdaptiveColumnLayout
            // measures it to min(available, cap) from the window's size class.
            // External padding on the host narrows the available width without
            // pushing the centred column off centre, so the notch in landscape
            // belongs to the host. The column keeps its own gutter and the
            // window-class width cap.
            columnHost.updatePadding(left = bars.left, right = bars.right)
            appColumn.updatePadding(
                left = gutter,
                right = gutter,
                top = resources.getDimensionPixelSize(R.dimen.app_group_gap_small),
                bottom = resources.getDimensionPixelSize(R.dimen.app_scroll_bottom_inset),
            )
            actionBar.updatePadding(
                left = gutter + bars.left,
                right = gutter + bars.right,
                bottom = dp(10) + underBars,
            )
            // The sheet host owns the bars and, when floating, the margin around
            // the panel; the panel then never touches the edge it no longer
            // shares with the window.
            sheetHost.updatePadding(
                left = bars.left,
                right = bars.right,
                top = sheetMargin,
                bottom = sheetMargin,
            )
            sheetPanel.updatePadding(
                left = dp(20),
                right = dp(20),
                bottom = dp(18) + underBars,
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun bindPage() {
        actionBarButton.setOnClickListener { onStatusAction() }
        findViewById<View>(R.id.recentOpen).setOnClickListener {
            startActivity(Intent(this, ClipboardHistoryActivity::class.java))
        }

        // Two switches. The whole row is the target (M3: "tapping anywhere on the
        // row toggles it") and the switch is its indicator, so the row — not the
        // control — carries the accessible state and TalkBack announces one node.
        bindSwitch(R.id.rowSmart, R.id.switchSmart, R.string.app_smart_title) { on ->
            settings.smartMode = on
        }
        bindSwitch(R.id.rowHistory, R.id.switchHistory, R.string.app_history_title) { on ->
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    ClipboardHistoryActivity.setClipboardEnabled(this@SettingsActivity, on)
                }
                render()
            }
        }

        bindRow(R.id.rowPrompt) { openPromptSheet() }
        bindRow(R.id.rowKeys) { openKeysSheet() }
        bindRow(R.id.rowModel) { openModelSheet() }
        bindRow(R.id.rowEndpoint) { openEndpointSheet() }
        bindRow(R.id.rowTest) { openTestSheet() }
        bindRow(R.id.rowFloating) { openFloatingSheet() }
        bindRow(R.id.rowClipboard) {
            startActivity(Intent(this, ClipboardHistoryActivity::class.java))
        }
    }

    private fun bindRow(id: Int, onClick: () -> Unit) {
        findViewById<View>(id).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onClick()
        }
    }

    private fun bindSwitch(rowId: Int, switchId: Int, labelRes: Int, onChange: (Boolean) -> Unit) {
        val row = findViewById<View>(rowId)
        val toggle = findViewById<SwitchView>(switchId)
        row.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val next = !toggle.isOn
            toggle.isOn = next
            row.contentDescription = describe(getString(labelRes), next)
            onChange(next)
        }
    }

    /** "Smart transcription, on" — the row's one accessible sentence. */
    private fun describe(label: String, checked: Boolean): String =
        if (checked) "$label, ${getString(R.string.app_switch_state)}" else label

    private fun installBackHandler() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (sheetKind != SheetKind.NONE) {
                        closeSheet(commit = false)
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )
    }

    // ═════════════════════════════════════════════════════════════════════
    // Rendering
    // ═════════════════════════════════════════════════════════════════════

    private fun render() {
        renderStatus()
        renderRecent()
        renderValues()
    }

    private fun readState(): State {
        val component = ComponentName(this, VoiceImeService::class.java)
        val imm = getSystemService(InputMethodManager::class.java)
        val enabled = imm?.enabledInputMethodList?.any { info ->
            ComponentName.unflattenFromString(info.id) == component
        } == true
        val currentId = try {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        } catch (_: Exception) {
            null
        }
        val selected = currentId?.let { ComponentName.unflattenFromString(it) == component } == true
        val floatingEnabled = isFloatingServiceEnabled()
        return State(
            selected = selected,
            enabled = enabled,
            floatingEnabled = floatingEnabled,
            floatingConnected = floatingEnabled && FloatingMicAccessibilityService.isServiceConnected(),
            batteryLimited = floatingEnabled && !isIgnoringBatteryOptimizations(),
        )
    }

    /**
     * The card. Three verdicts, each with its own hue, its own one word, and its own
     * next step. Hue is applied to the rule, the chip and the app-bar dot through
     * one value so the three can never disagree — the previous build maintained a
     * status dot, a status line and two paragraphs separately.
     */
    private fun renderStatus() {
        val state = readState()

        val hueRes: Int
        val chip: String
        val titleRes: Int
        val detailRes: Int
        when (state.verdict) {
            Verdict.READY -> {
                hueRes = R.color.app_signal
                chip = getString(R.string.app_chip_ready)
                titleRes = R.string.app_status_ready_title
                detailRes = R.string.app_status_ready_detail
            }
            Verdict.SELECT -> {
                hueRes = R.color.app_signal
                chip = getString(R.string.app_chip_attention)
                titleRes = R.string.app_status_select_title
                detailRes = R.string.app_status_select_detail
            }
            Verdict.ENABLE -> {
                hueRes = R.color.app_warn
                chip = getString(R.string.app_chip_setup)
                titleRes = R.string.app_status_enable_title
                detailRes = R.string.app_status_enable_detail
            }
        }

        val hue = ContextCompat.getColor(this, hueRes)
        statusRail.backgroundTintList = ColorStateList.valueOf(hue)
        appBarDot.backgroundTintList = ColorStateList.valueOf(hue)
        statusChip.setTextColor(hue)
        statusChip.backgroundTintList = ColorStateList.valueOf(withAlpha(hue, 0.12f))
        statusChip.text = chip
        statusTitle.setText(titleRes)
        statusDetail.setText(detailRes)

        statusKeyboard.setText(
            when {
                state.selected -> R.string.app_kb_selected
                state.enabled -> R.string.app_kb_enabled
                else -> R.string.app_kb_off
            },
        )
        statusKeyboard.setTextColor(
            if (state.selected) hue else ContextCompat.getColor(this, R.color.app_ink),
        )

        statusFloating.setText(
            when {
                !state.floatingEnabled -> R.string.app_float_off
                !state.floatingConnected -> R.string.app_float_stopped
                state.batteryLimited -> R.string.app_float_battery
                else -> R.string.app_float_on
            },
        )
        statusFloating.setTextColor(
            when {
                !state.floatingEnabled -> ContextCompat.getColor(this, R.color.app_ink_dim)
                !state.floatingConnected -> ContextCompat.getColor(this, R.color.app_warn)
                state.batteryLimited -> ContextCompat.getColor(this, R.color.app_warn)
                else -> ContextCompat.getColor(this, R.color.app_signal)
            },
        )

        // The pinned action exists for the one blocker it can actually resolve from
        // here. A permanently visible button that is almost always a no-op is the
        // mistake the old Save button made.
        val blocked = state.verdict == Verdict.ENABLE
        actionBar.visibility = if (blocked) View.VISIBLE else View.GONE
        // The card is a target only while it has a next step. A card that is
        // tappable when everything is fine raises a dialog nobody asked for.
        statusCard.isClickable = blocked
        if (blocked) {
            statusCard.setOnClickListener { onStatusAction() }
        } else {
            statusCard.setOnClickListener(null)
        }
        actionBarButton.setText(R.string.app_status_action_enable)
        // app_action_bar_height, not a literal: this keeps the last row clear of
        // the pinned bar, and on a tablet both the bar and this gutter grow.
        scroller.setPadding(
            0, 0, 0,
            if (blocked) resources.getDimensionPixelSize(R.dimen.app_action_bar_height) else 0,
        )

        // The floating row states the fault while there is one, and the feature
        // while there is not.
        findViewById<TextView>(R.id.valueFloating).setText(
            when {
                !state.floatingEnabled -> R.string.app_floating_support
                !state.floatingConnected -> R.string.app_float_stopped
                state.batteryLimited -> R.string.app_float_battery
                else -> R.string.app_float_support_on
            },
        )
    }

    /**
     * The evidence card: the newest saved clip, if history is on and there is one.
     *
     * Read from [ClipboardStore] rather than from a new "last transcript"
     * preference on purpose — one store, one retention rule, one erase. A second
     * copy kept just for this card would outlive a user's decision to turn history
     * off, which is exactly what turning it off asks not to happen.
     */
    private fun renderRecent() {
        val empty = findViewById<TextView>(R.id.recentEmpty)
        val hint = findViewById<TextView>(R.id.recentEmptyHint)
        val body = findViewById<View>(R.id.recentBody)
        val text = findViewById<TextView>(R.id.recentText)
        val meta = findViewById<TextView>(R.id.recentMeta)
        val open = findViewById<TextView>(R.id.recentOpen)

        val historyOn = ClipboardHistoryActivity.isEnabled(this)

        lifecycleScope.launch {
            // runCatching, because this runs on the launcher activity's onResume
            // path: the store is encrypted through the Android keystore, and a
            // keystore that will not open (first unlock after a backup restore, a
            // reset credential) would otherwise throw inside lifecycleScope and
            // take the app down on launch. The card is evidence, not protocol — if
            // it cannot be read, saying "nothing yet" is the honest answer and the
            // rows below are unaffected.
            val entries = if (historyOn) {
                runCatching {
                    withContext(Dispatchers.IO) {
                        ClipboardStore.forContext(this@SettingsActivity).load()
                    }
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val newest = entries.firstOrNull()
            if (newest == null) {
                body.visibility = View.GONE
                empty.visibility = View.VISIBLE
                hint.visibility = View.VISIBLE
                open.visibility = if (historyOn) View.VISIBLE else View.GONE
                empty.setText(if (historyOn) R.string.app_recent_empty else R.string.app_recent_off)
                hint.setText(
                    if (historyOn) R.string.app_recent_empty_hint else R.string.app_recent_off_hint,
                )
            } else {
                body.visibility = View.VISIBLE
                empty.visibility = View.GONE
                hint.visibility = View.GONE
                open.visibility = View.VISIBLE
                text.text = ClipboardPolicy.sanitizePreview(newest)
                meta.text = buildString {
                    append(relativeTime(newest.createdAtMs))
                    append(" · ")
                    append(getString(R.string.app_history_title))
                    if (newest.isPinned) {
                        append(" · ")
                        append(getString(R.string.clip_meta_pinned))
                    }
                }
            }
        }
    }

    /**
     * A relative age in three buckets. A clip from four minutes ago and one from
     * forty have the same meaning here — "this is current" — and a precise clock
     * would suggest a precision nobody needs.
     */
    private fun relativeTime(createdAtMs: Long): String {
        val minutes = abs(System.currentTimeMillis() - createdAtMs) / 60_000L
        return when {
            minutes < 1 -> getString(R.string.clip_meta_just_now)
            minutes < 60 -> getString(R.string.clip_meta_minutes, minutes.toInt())
            minutes < 60 * 24 -> getString(R.string.clip_meta_hours, (minutes / 60).toInt())
            else -> getString(R.string.clip_meta_days, (minutes / (60 * 24)).toInt())
        }
    }

    /** The trailing values on the rows that carry one. */
    private fun renderValues() {
        val keys = settings.apiKeys
        findViewById<TextView>(R.id.valueKeys).text = if (keys.isEmpty()) {
            getString(R.string.app_value_not_set)
        } else {
            resources.getQuantityString(R.plurals.app_keys_count, keys.size, keys.size)
        }

        findViewById<TextView>(R.id.valueModel).text = settings.model
        findViewById<TextView>(R.id.valueEndpoint).text =
            if (settings.baseUrl == SettingsStore.DEFAULT_BASE_URL) {
                getString(R.string.app_endpoint_default)
            } else {
                getString(R.string.app_endpoint_custom)
            }
        findViewById<TextView>(R.id.valuePrompt).text = if (settings.customPrompt.isEmpty()) {
            getString(R.string.app_prompt_value_none)
        } else {
            settings.customPrompt.lineSequence().first().take(48)
        }

        val historyOn = ClipboardHistoryActivity.isEnabled(this)
        findViewById<TextView>(R.id.valueClipboard).text =
            if (historyOn) getString(R.string.app_float_on) else getString(R.string.app_float_off)

        findViewById<SwitchView>(R.id.switchSmart).isOn = settings.smartMode
        findViewById<SwitchView>(R.id.switchHistory).isOn = historyOn

        findViewById<View>(R.id.rowSmart).contentDescription =
            describe(getString(R.string.app_smart_title), settings.smartMode)
        findViewById<View>(R.id.rowHistory).contentDescription =
            describe(getString(R.string.app_history_title), historyOn)
    }

    // ═════════════════════════════════════════════════════════════════════
    // The sheet
    // ═════════════════════════════════════════════════════════════════════

    private fun bindSheet() {
        applySheetShape()
        findViewById<View>(R.id.sheetScrim).setOnClickListener { closeSheet(commit = false) }
    }

    /**
     * Whether the sheet is pinned to the window edge or floats above it.
     *
     * Decided from the WINDOW's size class, in code, on purpose. Horizontal
     * geometry is a function of how wide the app window currently is — a phone
     * in landscape is a medium window and floats — while the resource
     * axis this app uses is *smallest width*. Two qualifier families were tried
     * and deleted: eight values were defined in both an sw-folder and a w-folder,
     * and which of two matching folders wins is a precedence rule that silently
     * produced the wrong tier (LEARNINGS 43).
     *
     * Width and margins themselves are measured by [AdaptiveColumnLayout] in
     * SHEET mode; this only selects the panel's shape (all-corners floating vs
     * top-rounded bottom sheet). The inset listener applies the matching margin
     * to the sheet host.
     */
    private fun applySheetShape() {
        val widthClass = WindowSizeClassPolicy.widthClass(
            resources.configuration.screenWidthDp.toFloat(),
        )
        val floating = WindowSizeClassPolicy.sheetFloating(widthClass)
        sheetPanel.setBackgroundResource(
            if (floating) R.drawable.bg_sheet_float else R.drawable.bg_sheet,
        )
    }

    /**
     * The single renderer every editor goes through. Five one-off screens would
     * have five sets of spacing, five failure modes for the keyboard inset, and
     * five chances to forget the obscured-tap guard on the key field. One chrome,
     * different data.
     */
    private fun openSheet(
        kind: SheetKind,
        title: String,
        support: String? = null,
        body: String? = null,
        fieldText: String? = null,
        hint: String? = null,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        monospace: Boolean = true,
        counterMax: Int? = null,
        primary: String = getString(R.string.app_sheet_done),
        secondary: String? = null,
        onChange: ((String) -> Unit)? = null,
        onCommit: (String) -> Unit,
    ) {
        sheetKind = kind

        sheetTitle.text = title
        sheetSupport.text = support.orEmpty()
        sheetSupport.visibility = if (support.isNullOrEmpty()) View.GONE else View.VISIBLE
        sheetBody.text = body.orEmpty()
        sheetBody.visibility = if (body.isNullOrEmpty()) View.GONE else View.VISIBLE

        liveWatcher?.let { sheetField.removeTextChangedListener(it) }
        liveWatcher = null

        if (fieldText == null) {
            sheetField.visibility = View.GONE
            sheetCounter.visibility = View.GONE
            sheetField.filters = emptyArray()
        } else {
            sheetField.visibility = View.VISIBLE
            muted = true
            sheetField.setText(fieldText)
            sheetField.setSelection(fieldText.length)
            muted = false
            sheetField.hint = hint
            sheetField.inputType = inputType
            sheetField.isSingleLine = (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0
            sheetField.typeface = if (monospace) Typeface.MONOSPACE else Typeface.DEFAULT
            // The element type is stated: `arrayOf(LengthFilter(n))` infers
            // Array<LengthFilter>, which is NOT Array<InputFilter> — Kotlin arrays
            // are invariant, so the inferred type does not compile here.
            sheetField.filters = if (counterMax != null) {
                sheetCounter.visibility = View.VISIBLE
                sheetCounter.text = getString(
                    R.string.app_prompt_counter,
                    fieldText.length,
                    counterMax,
                )
                arrayOf<InputFilter>(InputFilter.LengthFilter(counterMax))
            } else {
                sheetCounter.visibility = View.GONE
                emptyArray<InputFilter>()
            }
            // The prompt commits AS IT IS TYPED, because SettingsStore caps the
            // value at 2,000 characters: a Done-time write would silently drop
            // everything past the cap with no frame in which the field and the
            // store disagreed. Writing through means the field IS the store.
            if (kind == SheetKind.PROMPT) onChange?.invoke(fieldText)
            if (onChange != null || counterMax != null) {
                val watcher = watcher(counterMax, onChange)
                liveWatcher = watcher
                sheetField.addTextChangedListener(watcher)
            }
        }

        sheetError.visibility = View.GONE
        sheetResult.visibility = View.GONE
        sheetPrimary.setText(primary)
        sheetPrimary.isEnabled = true
        sheetSecondary.setText(secondary.orEmpty())
        sheetSecondary.visibility = if (secondary.isNullOrEmpty()) View.GONE else View.VISIBLE

        // Both buttons are re-bound on every open. A listener left over from the
        // previous sheet is a bug that only shows up on the second visit: the
        // floating sheet's "App info" would still be attached when the test
        // sheet shows its own "Close".
        sheetPrimary.setOnClickListener { closeSheet(commit = true) }
        sheetSecondary.setOnClickListener { closeSheet(commit = false) }

        sheetCommit = { value -> onCommit(value) }
        showSheet(hasField = fieldText != null)
    }

    /** One watcher per open, so a live counter cannot outlive its sheet. */
    private fun watcher(counterMax: Int?, onChange: ((String) -> Unit)?): TextWatcher =
        object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (muted) return
                if (counterMax != null) {
                    sheetCounter.text = getString(
                        R.string.app_prompt_counter,
                        s?.length ?: 0,
                        counterMax,
                    )
                }
                onChange?.invoke(s?.toString().orEmpty())
            }
        }

    private fun showSheet(hasField: Boolean) {
        sheetRoot.visibility = View.VISIBLE
        sheetRoot.alpha = 0f
        sheetPanel.translationY = dp(20).toFloat()
        sheetRoot.animate().alpha(1f).setDuration(140L).start()
        sheetPanel.animate().translationY(0f).setDuration(200L).start()
        if (hasField) {
            sheetField.requestFocus()
            sheetField.post {
                getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(sheetField, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            sheetRoot.requestFocus()
        }
    }

    private fun closeSheet(commit: Boolean) {
        if (sheetKind == SheetKind.NONE) return
        val previous = sheetKind
        sheetKind = SheetKind.NONE
        val action = sheetCommit
        sheetCommit = null

        if (commit) {
            sheetError.visibility = View.GONE
            action?.invoke(sheetField.text?.toString().orEmpty())
            // A commit can be REFUSED rather than applied — an invalid model id, a
            // non-https endpoint. A refusal that closes the sheet and re-renders is
            // indistinguishable from success, so a refusal must keep the sheet open
            // with its reason, and must not be followed by a re-render that paints
            // the store's old value over the text the user just typed.
            val refused = sheetError.visibility == View.VISIBLE
            if (refused) {
                sheetRoot.animate().cancel()
                sheetRoot.alpha = 1f
                sheetRoot.visibility = View.VISIBLE
                sheetKind = previous
                sheetCommit = action
                return
            }
        }

        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(sheetField.windowToken, 0)
        sheetRoot.animate().alpha(0f).setDuration(120L).withEndAction {
            if (sheetKind == SheetKind.NONE) sheetRoot.visibility = View.GONE
        }.start()

        if (commit) render()
    }

    private fun showSheetError(message: String) {
        sheetError.text = message
        sheetError.visibility = View.VISIBLE
        sheetPrimary.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    // ── the editors ──────────────────────────────────────────────────────

    /**
     * API keys. Monospaced and multi-line because a key list is a list; visible
     * rather than dotted because the user has to be able to see that a paste
     * landed. Empty is a legitimate value: it erases, and the row then reads
     * "Not set", which is the whole of the feedback needed.
     */
    private fun openKeysSheet() {
        openSheet(
            kind = SheetKind.KEYS,
            title = getString(R.string.app_keys_title),
            support = getString(R.string.app_keys_support),
            fieldText = settings.apiKeys.joinToString("\n"),
            hint = getString(R.string.app_keys_hint),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        ) { text ->
            settings.apiKeys = text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        }
    }

    private fun openModelSheet() {
        openSheet(
            kind = SheetKind.MODEL,
            title = getString(R.string.app_model_title),
            support = getString(R.string.app_model_support),
            fieldText = settings.model,
            hint = getString(R.string.app_model_hint),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        ) { text ->
            val typed = text.trim()
            when {
                typed.isEmpty() -> settings.model = SettingsStore.DEFAULT_MODEL
                !MODEL_PATTERN.matches(typed) -> {
                    showIdleKept(R.string.app_model_error)
                }
                else -> settings.model = typed.take(MAX_MODEL_CHARS)
            }
        }
    }

    private fun openEndpointSheet() {
        openSheet(
            kind = SheetKind.ENDPOINT,
            title = getString(R.string.app_endpoint_title),
            support = getString(R.string.app_endpoint_support),
            fieldText = settings.baseUrl,
            hint = getString(R.string.app_endpoint_hint),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        ) { text ->
            val typed = text.trim()
            settings.baseUrl = typed
            // [SettingsStore.normalize] fails closed: anything not https is
            // replaced by the default. Say that rather than let the page appear to
            // have accepted a value it discarded.
            val rejected = typed.isNotEmpty() &&
                typed.removeSuffix("/") != SettingsStore.DEFAULT_BASE_URL &&
                settings.baseUrl == SettingsStore.DEFAULT_BASE_URL
            if (rejected) showIdleKept(R.string.app_endpoint_error)
        }
    }

    private fun openPromptSheet() {
        openSheet(
            kind = SheetKind.PROMPT,
            title = getString(R.string.app_prompt_title),
            support = getString(R.string.app_prompt_support),
            fieldText = settings.customPrompt,
            hint = getString(R.string.app_prompt_hint),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            monospace = false,
            counterMax = SettingsStore.MAX_CUSTOM_PROMPT,
        ) { text ->
            settings.customPrompt = text
        }
    }

    /**
     * The floating button. A disclosure, not a form: Android owns that switch, so
     * this sheet says what the access is for and then hands the user to the one
     * place that can grant it. The paragraph is the same reasoning Play's
     * accessibility review asks to see, which is why it is not shortened further.
     */
    private fun openFloatingSheet() {
        val enabled = isFloatingServiceEnabled()
        openSheet(
            kind = SheetKind.FLOATING,
            title = getString(R.string.app_floating_title),
            support = if (enabled) getString(R.string.app_floating_sheet_battery) else null,
            body = getString(R.string.app_floating_sheet_support),
            primary = getString(R.string.app_floating_sheet_open),
            secondary = getString(R.string.app_floating_sheet_app_info),
            onCommit = {
                openSystemSettings(
                    Settings.ACTION_ACCESSIBILITY_SETTINGS,
                    R.string.app_system_unavailable,
                )
            },
        )
        // Secondary is a dismissal here, not a cancel: it goes somewhere. Bound
        // after openSheet so it overrides the generic "close" behaviour.
        sheetSecondary.setOnClickListener {
            closeSheet(commit = false)
            openAppInfoSettings()
        }
    }

    /**
     * The connection test. Same chrome, no field: the answer is the content. It
     * sends a 1 s tone, which proves key, endpoint and model together, and it never
     * touches whichever app the user came from — the old Test button wrote into
     * that app's focused field.
     */
    private fun openTestSheet() {
        val hasKeys = settings.apiKeys.isNotEmpty()
        openSheet(
            kind = SheetKind.TEST,
            title = getString(R.string.app_test_title),
            support = getString(R.string.app_test_support),
            primary = getString(R.string.app_test_run),
            secondary = getString(R.string.app_sheet_close),
        ) {
            if (hasKeys) runConnectionTest()
        }
        if (!hasKeys) showSheetError(getString(R.string.app_test_needs_key))
        sheetPrimary.isEnabled = hasKeys
        // The test sheet stays open while it runs and while its result is read, so
        // its primary action runs rather than commits-and-closes.
        sheetPrimary.setOnClickListener { runConnectionTest() }
    }

    private fun runConnectionTest() {
        val keys = settings.apiKeys
        if (keys.isEmpty()) {
            showSheetError(getString(R.string.app_test_needs_key))
            return
        }
        sheetError.visibility = View.GONE
        sheetResult.visibility = View.VISIBLE
        sheetResult.setTextColor(ContextCompat.getColor(this, R.color.app_ink_dim))
        sheetResult.setText(R.string.app_test_running)
        sheetPrimary.isEnabled = false

        lifecycleScope.launch {
            // `try` as an expression, not a `val` assigned in both the try and the
            // catch: Kotlin cannot prove exactly-once assignment there, because the
            // try block can throw after assigning. The pair is produced whole, so
            // there is no window where one half is set and the other is not.
            val (isOk, message) = try {
                val (transcript, usedIndex) = llm.transcribe(
                    AudioRecorder.testToneWav(),
                    keys,
                    settings.baseUrl,
                    settings.model,
                    customPrompt = settings.customPrompt,
                    smartMode = settings.smartMode,
                )
                val spoken = transcript.trim()
                val body = if (spoken.isEmpty()) {
                    getString(R.string.app_test_empty_result)
                } else {
                    getString(R.string.app_test_ok, spoken.take(80), usedIndex + 1, keys.size)
                }
                spoken.isNotEmpty() to body
            } catch (e: Exception) {
                false to e.message.orEmpty().ifEmpty { getString(R.string.ime_error_network) }
            } finally {
                sheetPrimary.isEnabled = true
            }
            sheetResult.setTextColor(
                ContextCompat.getColor(
                    this@SettingsActivity,
                    if (isOk) R.color.app_signal else R.color.app_fault,
                ),
            )
            sheetResult.text = message
            // The row keeps the verdict after the sheet closes, so dismissing it
            // does not throw away the answer.
            findViewById<TextView>(R.id.valueTest).text = message
        }
    }

    /**
     * A rejection that does not cancel the edit: the value was invalid, so nothing
     * was written, and the sheet stays open with the reason. The row will re-render
     * from the store on close, which means the field's text and the saved value
     * cannot disagree on screen.
     */
    private fun showIdleKept(reasonRes: Int) = showSheetError(getString(reasonRes))

    // ═════════════════════════════════════════════════════════════════════
    // System hand-offs
    // ═════════════════════════════════════════════════════════════════════

    /** Whatever the verdict says is next. One entry point, so no two controls disagree. */
    private fun onStatusAction() {
        when (readState().verdict) {
            Verdict.ENABLE -> openSystemSettings(
                Settings.ACTION_INPUT_METHOD_SETTINGS,
                R.string.app_system_unavailable,
            )
            Verdict.SELECT, Verdict.READY -> showSwitcherHint()
        }
    }

    /**
     * Android has no public intent for "show the keyboard switcher" — the system
     * draws it while an IME is selected. The honest thing is to say that rather
     * than to offer a dialog that pretends to do it.
     */
    private fun showSwitcherHint() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.app_switcher_title)
            .setMessage(R.string.app_switcher_body)
            .setPositiveButton(R.string.app_sheet_close, null)
            .show()
    }

    /** Opens an OS page with a generic Settings fallback for OEM variants. */
    private fun openSystemSettings(action: String, unavailableMessage: Int) {
        try {
            startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                showSheetError(getString(unavailableMessage))
            }
        }
    }

    /** Opens this app's details so sideloaded installs can allow restricted settings. */
    private fun openAppInfoSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            showSheetError(getString(R.string.app_system_unavailable))
        }
    }

    private fun isFloatingServiceEnabled(): Boolean {
        val expected = ComponentName(this, FloatingMicAccessibilityService::class.java)
        val enabled = try {
            Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
        } catch (_: SecurityException) {
            return false
        }
        return enabled.split(':').any { flattened ->
            ComponentName.unflattenFromString(flattened.trim()) == expected
        }
    }

    /**
     * Read-only battery exemption check (no manifest permission needed). Samsung
     * One UI Device Care stops AccessibilityService processes unless the app is set
     * to Unrestricted, so this is a real state rather than a nicety.
     */
    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(PowerManager::class.java) ?: return true
        return try {
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (_: Throwable) {
            true
        }
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255).toInt()
        return (a shl 24) or (color and 0x00FFFFFF)
    }
}
