package com.voiceime

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Edits base URL, API keys (one per line), model, and custom prompt. Keys never leave this screen except real transcribe. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var settings: SettingsStore
    private lateinit var baseUrlField: TextInputEditText
    private lateinit var apiKeyField: TextInputEditText
    private lateinit var modelField: TextInputEditText
    private lateinit var customPromptField: TextInputEditText
    private lateinit var keyboardStatus: TextView
    private val llm by lazy { LlmClient() }

    /** Set once the initial values are loaded, so loading them is not an "edit". */
    private var dirtyTracking = false

    companion object {
        private val MODEL_PATTERN = Regex("^[A-Za-z0-9._-]+$")

        /** Pill corner and the alpha its tint sits at: a chip, not a filled badge. */
        private const val PILL_CORNER_DP = 6f
        private const val PILL_ALPHA = 0x26

        /** Readable mid grey, used only when a theme attribute cannot resolve. */
        private const val FALLBACK_TINT = 0xFF82858F.toInt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_settings)

        settings = SettingsStore(this)
        baseUrlField = findViewById(R.id.settingsBaseUrl)
        apiKeyField = findViewById(R.id.settingsApiKey)
        modelField = findViewById(R.id.settingsModel)
        customPromptField = findViewById(R.id.settingsCustomPrompt)
        keyboardStatus = findViewById(R.id.settingsKeyboardStatus)
        protectApiKeyField()

        // Snapshot of the stored values, so "unsaved" means "differs from disk"
        // rather than "someone typed and deleted a character".
        savedBaseUrl = settings.baseUrl
        savedApiKeys = settings.apiKeys.joinToString("\n")
        savedModel = settings.model
        savedPrompt = settings.customPrompt

        baseUrlField.setText(savedBaseUrl)
        apiKeyField.setText(savedApiKeys)
        modelField.setText(savedModel)
        customPromptField.setText(savedPrompt)

        findViewById<MaterialButton>(R.id.settingsSave).setOnClickListener { save() }
        findViewById<MaterialButton>(R.id.settingsTest).setOnClickListener { test() }
        findViewById<MaterialButton>(R.id.settingsEnableKeyboard).setOnClickListener {
            openSystemSettings(
                Settings.ACTION_INPUT_METHOD_SETTINGS,
                R.string.settings_keyboard_settings_unavailable,
            )
        }
        findViewById<MaterialButton>(R.id.settingsEnableFloating).setOnClickListener {
            showFloatingServiceDisclosure()
        }
        val clipToggle = findViewById<MaterialSwitch>(R.id.settingsClipboardToggle)
        clipToggle.isChecked = ClipboardHistoryActivity.isEnabled(this)
        clipToggle.setOnCheckedChangeListener { _, checked ->
            setClipHistoryEnabled(checked)
        }
        findViewById<MaterialButton>(R.id.settingsOpenClipboard).setOnClickListener {
            startActivity(Intent(this, ClipboardHistoryActivity::class.java))
        }
        val smartSwitch = findViewById<MaterialSwitch>(R.id.settingsSmartToggle)
        smartSwitch.isChecked = settings.smartMode
        smartSwitch.setOnCheckedChangeListener { _, checked ->
            settings.smartMode = checked
        }

        wireRows()
        wireDirtyTracking()
        refreshValueColumns()
        refreshLastHeard()
        dirtyTracking = true
        refreshDirtyState()
    }

    /** Stored values, kept so [refreshDirtyState] can compare against them. */
    private var savedBaseUrl = ""
    private var savedApiKeys = ""
    private var savedModel = ""
    private var savedPrompt = ""

    /**
     * Rows open a sheet that hosts the field; the `i` next to a row opens a short
     * explanation instead.
     *
     * The sheet re-parents the whole `TextInputLayout`, never the bare
     * `EditText`. Two reasons, and both were crashes. A `TextInputLayout` caches
     * its `EditText` and throws `We already have an EditText, can only have one`
     * the moment a second one is added; and the layout is what carries the hint,
     * the outline and the password toggle, so moving the `EditText` alone shows an
     * unlabelled box. Whole-wrapper also means nothing has to be re-wired: one
     * view moves, and `findViewById` still reaches the field by its own id when the
     * sheet is open.
     */
    private fun wireRows() {
        findViewById<View>(R.id.settingsRowApiKey).setOnClickListener {
            showFieldSheet(R.id.settingsApiKey, R.string.settings_row_api_key)
        }
        findViewById<View>(R.id.settingsRowModel).setOnClickListener {
            showFieldSheet(R.id.settingsModel, R.string.settings_row_model)
        }
        findViewById<View>(R.id.settingsRowAdvanced).setOnClickListener { showAdvancedSheet() }

        findViewById<View>(R.id.settingsApiKeyInfo).setOnClickListener {
            showInfo(R.string.settings_row_api_key, R.string.settings_api_key_hint)
        }
        findViewById<View>(R.id.settingsModelInfo).setOnClickListener {
            showInfo(R.string.settings_row_model, R.string.settings_model_hint)
        }
        findViewById<View>(R.id.settingsAdvancedInfo).setOnClickListener {
            showInfo(R.string.settings_row_advanced, R.string.settings_info_advanced_body)
        }
        findViewById<View>(R.id.settingsFloatingInfo).setOnClickListener {
            showInfo(R.string.settings_row_floating, R.string.settings_floating_setup_note)
        }
        findViewById<View>(R.id.settingsClipboardInfo).setOnClickListener {
            showInfo(R.string.settings_row_clipboard, R.string.settings_clipboard_history_hint)
        }
    }

    /**
     * The row's explanation, one tap deep. These used to sit under their rows as a
     * permanent second line, which pushed the real controls off a phone screen to
     * say something a person reads once.
     */
    private fun showInfo(titleRes: Int, bodyRes: Int) {
        MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setMessage(bodyRes)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /**
     * Re-parent one field into a sheet, then hand it back on dismiss.
     *
     * The dialog's own content panel is the host. The screen deliberately has no
     * host container: a view passed to `setView` is added to a panel that already
     * has a parent, so a container that itself sat in this ScrollView threw
     * `The specified child already has a parent` the instant a row was tapped.
     */
    private fun showFieldSheet(anchorId: Int, titleRes: Int) {
        val field = wrapOf(findViewById(anchorId))
        val originalParent = field.parent as ViewGroup
        val originalIndex = originalParent.indexOfChild(field)
        originalParent.removeView(field)
        MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setView(field)
            .setPositiveButton(android.R.string.ok) { _, _ -> }
            .setOnDismissListener {
                field.visibility = View.GONE
                originalParent.addView(field, originalIndex)
                refreshValueColumns()
            }
            .show()
    }

    /**
     * The `TextInputLayout` wrapping a field. Each field is declared directly
     * inside its wrapper, so the parent *is* the wrapper — no tag or id to keep in
     * sync, and no way for the pairing to drift out of step. A view that is
     * already a wrapper is returned as-is.
     */
    private fun wrapOf(field: View): View =
        if (field is TextInputLayout) field else (field.parent as? TextInputLayout) ?: field

    private fun showAdvancedSheet() {
        val holders = listOf(R.id.settingsBaseUrl, R.id.settingsCustomPrompt)
            .map { id -> wrapOf(findViewById(id)) }
        val parents = holders.map { it.parent as ViewGroup }
        val indices = holders.mapIndexed { i, v -> parents[i].indexOfChild(v) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        holders.forEachIndexed { i, v ->
            parents[i].removeView(v)
            column.addView(v, matchWidthParams())
        }
        // Wrapped in a scroller because AlertController does not scroll custom
        // content that carries no message: two fields on a landscape phone would
        // otherwise be clipped with no way to reach the second.
        val scroller = NestedScrollView(this).apply {
            addView(column, matchWidthParams())
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_row_advanced)
            .setView(scroller)
            .setPositiveButton(android.R.string.ok) { _, _ -> }
            .setOnDismissListener {
                holders.forEachIndexed { i, v ->
                    column.removeView(v)
                    parents[i].addView(v, indices[i])
                    v.visibility = View.GONE
                }
                refreshValueColumns()
            }
            .show()
    }

    private fun matchWidthParams() =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )

    /**
     * State is encoded in **form** as well as text: the strip colour and the
     * pill carry it, so the surface reads at a glance before the sentence does.
     *
     * Three tones, taken from the theme rather than from literals, so dynamic
     * colour keeps working.
     */
    private fun refreshPills(floatingEnabled: Boolean, floatingStatusRes: Int) {
        val disabled = keyboardStatus.text == getString(R.string.settings_keyboard_status_disabled)
        val stripColor = if (disabled) attrColor("colorPrimary") else attrColor("colorTertiary")
        findViewById<View>(R.id.settingsKeyboardStrip)?.setBackgroundColor(stripColor)
        setPill(
            R.id.settingsKeyboardPill,
            if (disabled) R.string.settings_pill_off else R.string.settings_pill_ok,
            stripColor,
        )

        val stalled = floatingStatusRes == R.string.settings_floating_status_stalled
        val floatingColor = when {
            stalled -> attrColor("colorError")
            floatingEnabled -> attrColor("colorTertiary")
            else -> attrColor("colorOnSurfaceVariant")
        }
        setPill(
            R.id.settingsFloatingPill,
            if (floatingEnabled) R.string.settings_pill_live else R.string.settings_pill_off,
            floatingColor,
        )
    }

    /** A pill: the tint in the text, the same tint at low alpha behind it. */
    private fun setPill(id: Int, textRes: Int, color: Int) {
        val pill = findViewById<TextView>(id) ?: return
        pill.setText(textRes)
        pill.setTextColor(color)
        pill.background = GradientDrawable().apply {
            cornerRadius = resources.displayMetrics.density * PILL_CORNER_DP
            setColor(ColorUtils.setAlphaComponent(color, PILL_ALPHA))
        }
    }

    /**
     * Resolve a theme attribute to an ARGB colour, **by name**.
     *
     * By name rather than as `androidx.appcompat.R.attr.colorPrimary`, because
     * this module sets `android.nonTransitiveRClass=true`: a library's R class is
     * not on this module's compile classpath, so a direct reference does not
     * compile. Attribute names are global in the merged resource table at runtime,
     * so the lookup is exact — and it does not care which library declares the
     * attribute, which matters because several of these are AppCompat's, not
     * Material's.
     *
     * The fallback is a mid grey, so a missing attribute degrades to a readable
     * pill rather than a transparent one.
     */
    private fun attrColor(name: String): Int {
        val id = resources.getIdentifier(name, "attr", packageName)
        if (id == 0) return FALLBACK_TINT
        val typed = TypedValue()
        if (!theme.resolveAttribute(id, typed, true)) return FALLBACK_TINT
        return if (typed.resourceId != 0) getColor(typed.resourceId) else typed.data
    }

    /** The value column answers "is my key set?" without opening anything. */
    private fun refreshValueColumns() {
        findViewById<TextView>(R.id.settingsApiKeyValue)?.setText(
            if (apiKeyField.text.isNullOrBlank()) {
                R.string.settings_value_unset
            } else {
                R.string.settings_value_set
            },
        )
        val model = modelField.text?.toString().orEmpty()
        findViewById<TextView>(R.id.settingsModelValue)?.text =
            model.ifEmpty { getString(R.string.settings_value_default) }
    }

    /**
     * The last transcript, if the keyboard produced one since this process
     * started. Memory only — nothing is written to disk, and the line is what the
     * service already had for the take.
     */
    private fun refreshLastHeard() {
        val line = LastTranscript.get(this)
        val view = findViewById<TextView>(R.id.settingsLastHeard) ?: return
        view.text = line.ifEmpty { getString(R.string.settings_last_heard_empty) }
    }

    /** Every field edit re-evaluates the bar. One listener, not a framework. */
    private fun wireDirtyTracking() {
        baseUrlField.onTextChanged { refreshDirtyState() }
        apiKeyField.onTextChanged { refreshDirtyState() }
        modelField.onTextChanged { refreshDirtyState() }
        customPromptField.onTextChanged { refreshDirtyState() }
    }

    private fun TextInputEditText.onTextChanged(block: () -> Unit) {
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
                block()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
    }

    /**
     * The bar carries the state, so Save is disabled while clean. Comparing
     * against the loaded values rather than counting edits means undoing a change
     * returns to clean, which is what a person expects.
     */
    private fun refreshDirtyState() {
        if (!dirtyTracking) return
        val dirty = baseUrlField.text?.toString().orEmpty() != savedBaseUrl ||
            apiKeyField.text?.toString().orEmpty() != savedApiKeys ||
            modelField.text?.toString().orEmpty() != savedModel ||
            customPromptField.text?.toString().orEmpty() != savedPrompt
        findViewById<MaterialButton>(R.id.settingsSave)?.isEnabled = dirty
        findViewById<TextView>(R.id.settingsDirtyLabel)?.setText(
            if (dirty) R.string.settings_unsaved else R.string.settings_all_saved,
        )
    }

    override fun onResume() {
        super.onResume()
        findViewById<MaterialSwitch>(R.id.settingsClipboardToggle)?.isChecked =
            ClipboardHistoryActivity.isEnabled(this)
        findViewById<MaterialSwitch>(R.id.settingsSmartToggle)?.isChecked = settings.smartMode
        val floatingEnabled = isFloatingServiceEnabled()
        val floatingStatusRes = when {
            !floatingEnabled -> R.string.settings_floating_status_off
            !FloatingMicAccessibilityService.isServiceConnected() -> R.string.settings_floating_status_stalled
            !isIgnoringBatteryOptimizations() -> R.string.settings_floating_status_on_battery_warn
            else -> R.string.settings_floating_status_on
        }
        findViewById<TextView>(R.id.settingsFloatingStatus)?.setText(floatingStatusRes)
        refreshLastHeard()
        refreshPills(floatingEnabled, floatingStatusRes)
        findViewById<MaterialButton>(R.id.settingsEnableFloating)?.setText(
            if (floatingEnabled) {
                R.string.settings_manage_floating
            } else {
                R.string.settings_enable_floating
            },
        )
        if (::keyboardStatus.isInitialized) refreshKeyboardStatus()
    }

    /** Opens an OS settings page with a generic Settings fallback for OEM variants. */
    private fun openSystemSettings(action: String, unavailableMessage: Int) {
        try {
            startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, unavailableMessage, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showFloatingServiceDisclosure() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_floating_disclosure_title)
            .setMessage(R.string.settings_floating_disclosure_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.settings_floating_disclosure_app_info) { _, _ ->
                openAppInfoSettings()
            }
            .setPositiveButton(R.string.settings_floating_disclosure_continue) { _, _ ->
                openSystemSettings(
                    Settings.ACTION_ACCESSIBILITY_SETTINGS,
                    R.string.settings_accessibility_settings_unavailable,
                )
            }
            .show()
    }

    /** Opens this app's details so sideloaded installs can allow restricted settings. */
    private fun openAppInfoSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                R.string.settings_app_info_unavailable,
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /**
     * Reports whether the optional focused-editor AccessibilityService is on.
     * Android settings remain the only place that can enable or disable it.
     */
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
     * Read-only battery exemption check (no manifest permission needed).
     * Samsung One UI Device Care ("Optimized" / "Sleeping apps") frequently
     * stops AccessibilityService processes unless set to Unrestricted.
     */
    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(PowerManager::class.java) ?: return true
        return try {
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (_: Throwable) {
            true
        }
    }

    /** Reports enabled/current keyboard state without reading private settings. */
    private fun refreshKeyboardStatus() {
        val component = ComponentName(this, VoiceImeService::class.java)
        val inputMethodManager = getSystemService(InputMethodManager::class.java)
        val enabled = inputMethodManager?.enabledInputMethodList?.any { info ->
            ComponentName.unflattenFromString(info.id) == component
        } == true
        val currentId = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        )
        val selected = currentId?.let { ComponentName.unflattenFromString(it) == component } == true

        val message = when {
            selected -> R.string.settings_keyboard_status_selected
            enabled -> R.string.settings_keyboard_status_enabled
            else -> R.string.settings_keyboard_status_disabled
        }
        keyboardStatus.setText(message)
    }

    /**
     * Protects the saved API-key input from obscured taps and, on Android 14+
     * (including Android 16), from accessibility services not designated as
     * assistive accessibility tools. Screen-reader tools remain supported.
     */
    private fun protectApiKeyField() {
        val keyLayout = findViewById<View>(R.id.settingsApiKeyLayout)
        keyLayout.filterTouchesWhenObscured = true
        apiKeyField.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            keyLayout.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
            apiKeyField.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
    }

    private fun setClipHistoryEnabled(checked: Boolean) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                ClipboardHistoryActivity.setClipboardEnabled(this@SettingsActivity, checked)
            }
        }
    }

    private fun save() {
        val typed = baseUrlField.text?.toString().orEmpty()
        settings.baseUrl = typed
        val httpsReset = typed.isNotBlank() &&
            typed.trim().substringBefore("://", "").lowercase() != "https" &&
            settings.baseUrl == SettingsStore.DEFAULT_BASE_URL
        settings.apiKeys = apiKeyField.text?.toString().orEmpty()
            .split("\n").map { line -> line.trim() }.filter { line -> line.isNotEmpty() }
        val typedModel = modelField.text?.toString().orEmpty()
        val invalidModel = typedModel.isNotEmpty() && !MODEL_PATTERN.matches(typedModel)
        if (!invalidModel) {
            settings.model = typedModel
        }
        settings.customPrompt = customPromptField.text?.toString().orEmpty()
        baseUrlField.setText(settings.baseUrl)
        apiKeyField.setText(settings.apiKeys.joinToString("\n"))
        modelField.setText(settings.model)
        // The customPrompt write-back IS the truncation feedback: SettingsStore
        // caps at MAX_CUSTOM_PROMPT, so a shortened field shows what was kept.
        customPromptField.setText(settings.customPrompt)
        if (invalidModel) {
            Toast.makeText(this, R.string.settings_invalid_model, Toast.LENGTH_LONG).show()
        } else if (httpsReset) {
            Toast.makeText(this, R.string.settings_https_required, Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Sends a 1 s 440 Hz test tone to the configured model, trying keys in
     * order, and shows the transcript (first 100 chars, with "key i/n") or
     * the exact error text.
     * Runs off the main thread; the button is re-enabled in all paths.
     */
    private fun test() {
        val testButton = findViewById<MaterialButton>(R.id.settingsTest)
        val keys = apiKeyField.text?.toString().orEmpty()
            .split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        val url = baseUrlField.text?.toString().orEmpty()
        if (keys.isEmpty() || url.isEmpty()) {
            Toast.makeText(this, R.string.settings_missing_key, Toast.LENGTH_SHORT).show()
            return
        }
        val model = modelField.text?.toString().orEmpty().ifEmpty { settings.model }
        val customPrompt = customPromptField.text?.toString().orEmpty()
        testButton.isEnabled = false
        lifecycleScope.launch {
            val message = try {
                val (transcript, usedIndex) = llm.transcribe(
                    AudioRecorder.testToneWav(), keys, url, model,
                    customPrompt = customPrompt,
                    smartMode = settings.smartMode,
                )
                "${transcript.take(100)} (key ${usedIndex + 1}/${keys.size})"
            } catch (e: TranscribeException) {
                e.message.orEmpty()
            } catch (e: Exception) {
                e.message.orEmpty().ifEmpty { "Transcription failed" }
            } finally {
                testButton.isEnabled = true
            }
            Toast.makeText(this@SettingsActivity, message, Toast.LENGTH_LONG).show()
        }
    }
}
