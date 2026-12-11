package com.voiceime

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Voice-only input method: mic tap → record → LLM transcribe → clipboard + commitText.
 * The input view is inflated once in onCreateInputView; per-field refresh in onStartInputView.
 */
class VoiceImeService : InputMethodService() {

    private enum class State { IDLE, RECORDING, UPLOADING, ERROR }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /**
     * Discard-only scope: deliberately independent of serviceScope. onDestroy
     * calls cancelWork() then serviceScope.cancel() — a discard launched in
     * serviceScope would die immediately; here it always runs to completion.
     */
    private val discardScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {

        /**
         * Minimum gap between mic-blocked evaluations in onLevelChanged.
         * The answer can only flip after ~2 s of capture silence, so there
         * is no reason to pay a wall-clock read on every per-chunk callback.
         */
        private const val BLOCKED_CHECK_INTERVAL_MS = 1000L

        /** Hard local recording cap for both one-shot and Live paths: 10 minutes. */
        private const val RECORD_CAP_MS = AudioRecorder.MAX_DURATION_MS

        /** Label for the Enter button from the editor's action id. */
        internal fun enterLabel(actionId: Int): String = when (actionId and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_DONE -> "Done"
            EditorInfo.IME_ACTION_PREVIOUS -> "Previous"
            else -> "Enter"
        }

        /**
         * Formats elapsed seconds as m:ss without String.format's regex/locale
         * cost on every UI tick.
         */
        internal fun formatElapsed(totalSeconds: Int): String {
            val seconds = totalSeconds.coerceAtLeast(0)
            val minutes = seconds / 60
            val remainder = seconds - minutes * 60
            return buildString(5) {
                append(minutes)
                append(':')
                if (remainder < 10) append('0')
                append(remainder)
            }
        }

        /** Live IME instance, so [MicPermissionActivity] can deliver its result. */
        @Volatile
        private var connectedInstance: VoiceImeService? = null

        /**
         * Called by [MicPermissionActivity] when the runtime permission request
         * settles. The IME cannot request permissions itself, so the result
         * arrives here and is forwarded to the live instance.
         */
        fun onMicPermissionResult(granted: Boolean) {
            connectedInstance?.onPermissionResult(granted)
        }
    }

    private var rootView: View? = null

    /**
     * The centred content column inside the root. Its **width** is set from
     * [ImeLayoutPolicy.contentWidthPx] whenever the root is measured: a tablet is
     * wide enough that an edge-to-edge strip loses the line-length discipline the
     * phone layout has, so the column is capped at `voice_content_max_width` and the
     * root's `gravity="center_horizontal"` centres it. Filling the remaining space
     * with a pair of `Space` views is the one way to centre inside a `LinearLayout`
     * without a theme, and it costs nothing when the cap does not bind.
     */
    private var contentColumn: LinearLayout? = null

    /** Transport pill (start/stop) in the normal view, plain Button in fallback. */
    private var micButton: View? = null
    private var transportIcon: android.widget.ImageView? = null
    private var transportLabel: TextView? = null
    private var backButton: View? = null
    private var statusText: TextView? = null
    /** The row holding [statusText]; GONE unless there is a notice to show. */
    private var statusRow: View? = null
    /** True when the input view is the programmatic minimal fallback (inflate failed). */
    private var fallbackMode = false
    private var timerText: TextView? = null
    private var waveView: NodalPlateView? = null
    private var captionView: NodalCaptionView? = null
    private var statusDot: View? = null
    private var dotIdle: ColorStateList? = null
    private var dotRecording: ColorStateList? = null
    private var dotUploading: ColorStateList? = null
    private var dotError: ColorStateList? = null
    private var cancelButton: View? = null
    private var retryButton: Button? = null
    private var settingsButton: Button? = null
    private var enterButton: Button? = null
    private var lastEditorInfo: EditorInfo? = null
    private var clipboardStore: ClipboardStore? = null
    /** History badge in the transport row: count, opens the popup. */
    private var clipBadge: Button? = null
    private var clipEntries: List<ClipboardEntry> = emptyList()
    private var clipListener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var lastClipFingerprint: String = ""
    private var clipPopup: PopupWindow? = null

    private var state: State = State.IDLE
    private var recorder: AudioRecorder? = null
    private var transcribeJob: Job? = null
    private var timerRunnable: Runnable? = null
    private var recordStartMs: Long = 0L
    private var lastTimerSecond: Int = -1
    private var lastEnterAction: Int = Int.MIN_VALUE
    private var actionsRow: View? = null
    private var capRunnable: Runnable? = null
    private var blockedHint: String? = null
    private var blockedHintShown: Boolean = false
    private var lastBlockedCheckMs: Long = 0L
    private var lastWav: ByteArray? = null
    private var passwordArmed = false
    private var passwordField = false
    private var keyCursor: Int = 0
    /** Set when a mic tap opened the permission request; cleared by its result. */
    private var pendingMicResume = false
    /** Manual-retry backoff: 0→immediate, then 2s, 4s, capped at 8s. Reset on success. */
    private var retryBackoffMs: Long = 0L

    private lateinit var settings: SettingsStore
    private val llm = LlmClient()

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        connectedInstance = this
    }

    // NOTE: no `attachBaseContext` override. One was added here and removed again —
    // it copied the configuration and called `createConfigurationContext`, which
    // *pins* the configuration at service-creation time. A later theme change then
    // never reaches the resources, which is the opposite of what it was for. The
    // night qualifier resolves from the configuration the framework gives the
    // service; nothing here needs to help it.

    override fun onCreateInputView(): View {
        // System may re-add the cached view on configuration change
        // (resetStateForNewConfiguration → setInputView); a view that
        // still has a parent crashes with "child already has a parent".
        rootView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            return it
        }
        return try {
            val view = inflateInputView()
            fallbackMode = false
            Log.e("VoiceIme", "input view ready state=$state")
            view
        } catch (t: Throwable) {
            Log.e("VoiceIme", "input view inflate failed, using fallback", t)
            fallbackMode = true
            buildFallbackView()
        }
    }

    private fun inflateInputView(): View {
        val view = layoutInflater.inflate(R.layout.ime_voice_view, null)
        contentColumn = view.findViewById(R.id.imeContent)
        micButton = view.findViewById(R.id.imeTransport)
        transportIcon = view.findViewById(R.id.imeTransportIcon)
        transportLabel = view.findViewById(R.id.imeTransportLabel)
        statusText = view.findViewById(R.id.imeStatus)
        statusRow = view.findViewById(R.id.imeStatusRow)
        timerText = view.findViewById(R.id.imeTimer)
        waveView = view.findViewById(R.id.imeWave)
        captionView = view.findViewById(R.id.imeCaption)
        statusDot = view.findViewById(R.id.imeStatusDot)
        // Dynamic-color dot tints via @color/ime_* tokens (values-v31 maps
        // them to wallpaper-driven system colors). No ?attr/ lookups here:
        // the IME runs under the system input-method theme where M3 attrs
        // don't resolve.
        dotIdle = ColorStateList.valueOf(getColor(R.color.ime_dot_idle))
        dotRecording = ColorStateList.valueOf(getColor(R.color.ime_dot_recording))
        dotUploading = ColorStateList.valueOf(getColor(R.color.ime_dot_uploading))
        dotError = ColorStateList.valueOf(getColor(R.color.ime_dot_error))
        cancelButton = view.findViewById(R.id.imeCancel)
        retryButton = view.findViewById(R.id.imeRetry)
        settingsButton = view.findViewById(R.id.imeSettings)
        enterButton = view.findViewById(R.id.imeEnter)
        actionsRow = view.findViewById(R.id.imeActionsRow)
        clipBadge = view.findViewById(R.id.imeClipBadge)
        clipBadge?.setOnClickListener { showClipPopup() }
        backButton = view.findViewById(R.id.imeBack)
        backButton?.setOnClickListener { onBackTapped() }
        wireInputViewListeners()

        rootView = view
        // The root has no width until it is measured, so the cap is applied on the
        // first measure rather than here.
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyContentWidth() }
        renderState()
        return view
    }

    /**
     * Cap the centred content column at `voice_content_max_width`.
     *
     * The layout used to rely on `android:maxWidth` on that `LinearLayout`, which is
     * a `TextView` attribute and is silently ignored by `ViewGroup.LayoutParams` — so
     * on a tablet every strip ran edge to edge. Google's guidance for large screens is
     * that "content often needs to appear in a smaller area of the display instead of
     * occupying entire screens", and a longer line is harder to read, so the cap is
     * applied here instead.
     *
     * An exact child width plus the column's `layout_gravity="center_horizontal"` is
     * all the centring this needs: the root is vertical, so `layout_gravity` places
     * the narrower child in the middle of the row rather than at its start.
     */
    private fun applyContentWidth() {
        val root = rootView as? ViewGroup ?: return
        val column = contentColumn ?: return
        val available = root.width - root.paddingLeft - root.paddingRight
        if (available <= 0) return
        val cap = resources.getDimensionPixelSize(R.dimen.voice_content_max_width)
        val desired = ImeLayoutPolicy.contentWidthPx(available, cap)
        val width = if (desired >= available) ViewGroup.LayoutParams.MATCH_PARENT else desired
        if (column.layoutParams?.width == width) return
        // A fresh LayoutParams rather than a mutation of the old one: `setLayoutParams`
        // is what marks the parent for a re-measure, and assigning to the existing
        // object's `width` field would change the value without ever re-laying out.
        column.layoutParams =
            LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** Wires the tap listeners for the inflated input view. */
    private fun wireInputViewListeners() {
        micButton?.setOnClickListener { onMicTapped() }
        cancelButton?.setOnClickListener { onCancelTapped() }
        retryButton?.setOnClickListener {
            retryLast()
            hapticTap()
        }
        settingsButton?.setOnClickListener {
            openSettings()
            hapticTap()
        }
        enterButton?.setOnClickListener { onEnterTapped() }
    }

    /**
     * Minimal programmatic input view used when XML inflation throws (custom
     * views, M3 styles, theme attrs can all fail per-device). Framework widgets
     * only; reuses imeTransport/imeStatus ids so existing listeners and
     * renderState keep working. All other view fields are nulled so
     * renderState's ?. logic skips them.
     */
    private fun buildFallbackView(): View {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val mic = Button(this).apply {
            id = R.id.imeTransport
            text = getString(R.string.ime_mic_description)
            setOnClickListener { onMicTapped() }
        }
        val status = TextView(this).apply {
            id = R.id.imeStatus
            setText(R.string.ime_status_idle)
        }
        layout.addView(mic)
        layout.addView(status)
        clearOptionalViews()
        micButton = mic
        statusText = status
        rootView = layout
        renderState()
        return layout
    }

    /** Nulls every view the fallback layout does not provide. */
    private fun clearOptionalViews() {
        transportIcon = null
        transportLabel = null
        timerText = null
        waveView = null
        captionView = null
        // statusText is NOT nulled: the fallback provides one. Its row is, because
        // the fallback has no row to hide it in — the fallback keeps the message
        // permanently visible instead.
        statusRow = null
        statusDot = null
        dotIdle = null
        dotRecording = null
        dotUploading = null
        dotError = null
        cancelButton = null
        retryButton = null
        settingsButton = null
        enterButton = null
        actionsRow = null
        clipBadge = null
        backButton = null
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        lastEditorInfo = info
        passwordField = isPasswordField(info)
        passwordArmed = false
        Log.e("VoiceIme", "start input state=$state fallback=$fallbackMode restarting=$restarting")
        applyClipPrefs()
        refreshClipStrip()
        registerClipListener()
        snapshotSystemClip()
        renderState()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        registerClipListener()
        // The pending mic tap is resumed by MicPermissionActivity's explicit
        // result callback (see onPermissionResult), never from this hook: the
        // permission activity is translucent so this may never fire, and
        // keying on it re-entered onMicTapped on denial (an activity loop).
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        lastEditorInfo = null
        unregisterClipListener()
        cancelWork()
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        dismissClipPopup()
        unregisterClipListener()
        cancelWork()
    }

    override fun onDestroy() {
        dismissClipPopup()
        unregisterClipListener()
        cancelWork()
        serviceScope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        if (connectedInstance === this) connectedInstance = null
        super.onDestroy()
    }

    private fun hapticTap() {
        try {
            (rootView ?: return).performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        } catch (e: Exception) {
            // Haptics are best-effort.
        }
    }

    private fun hapticConfirm() {
        try {
            val view = rootView ?: return
            if (Build.VERSION.SDK_INT >= 30) {
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            } else {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        } catch (e: Exception) {
            // Haptics are best-effort.
        }
    }

    private fun onMicTapped() {
        if (state == State.RECORDING) {
            finishRecording(upload = true)
            return
        }
        if (passwordField && !passwordArmed) {
            passwordArmed = true
            statusText?.setText(R.string.ime_password_confirm)
            setVisible(statusRow, true)
            return
        }
        passwordArmed = false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            val intent = Intent(this, MicPermissionActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            // Resumed by onPermissionResult(granted = true). A denial reports
            // and stops instead of re-arming, so the request cannot loop.
            pendingMicResume = true
            return
        }
        pendingMicResume = false
        if (settings.apiKeys.isEmpty()) {
            showError(getString(R.string.ime_error_no_key))
            return
        }
        startRecording()
        if (state == State.RECORDING) hapticTap()
    }

    /**
     * Runtime-permission result for the request this service opened. Only a
     * granted result on a pending tap resumes recording; a denial reports and
     * stops. Re-entering onMicTapped() on denial is what looped before, because
     * Android auto-denies a repeat request without showing a dialog.
     */
    private fun onPermissionResult(granted: Boolean) {
        when (MicPermissionPolicy.outcome(pendingMicResume, granted)) {
            MicPermissionPolicy.Outcome.IGNORE -> Unit
            MicPermissionPolicy.Outcome.RESUME -> {
                pendingMicResume = false
                // Deferred one main-loop turn so the finishing permission
                // activity cannot hide the IME mid-capture.
                mainHandler.post { if (state == State.IDLE) onMicTapped() }
            }
            MicPermissionPolicy.Outcome.DENIED -> {
                pendingMicResume = false
                showError(getString(R.string.ime_mic_permission_denied))
            }
        }
    }

    private fun onEnterTapped() {
        val info = lastEditorInfo
        val actionId = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
            ?: EditorInfo.IME_ACTION_UNSPECIFIED
        val ic = currentInputConnection ?: return
        hapticTap()
        if (actionId == EditorInfo.IME_ACTION_UNSPECIFIED || actionId == EditorInfo.IME_ACTION_NONE) {
            try {
                ic.beginBatchEdit()
                try {
                    ic.commitText("\n", 1)
                } finally {
                    ic.endBatchEdit()
                }
            } catch (e: Exception) {
                // No connection or commit failed; nothing to fall back to.
            }
            return
        }
        ic.performEditorAction(actionId)
    }

    /**
     * Back to the previously used keyboard (Google voice-typing style).
     * switchToPreviousInputMethod() restores the last IME when the system
     * tracks one; otherwise fall back to the system picker. Recording is
     * left running — the user returns via the system switcher.
     */
    private fun onBackTapped() {
        hapticTap()
        val switched = try {
            if (Build.VERSION.SDK_INT >= 28) {
                switchToPreviousInputMethod()
            } else {
                false
            }
        } catch (e: Exception) {
            false
        }
        if (!switched) {
            try {
                (getSystemService(INPUT_METHOD_SERVICE)
                    as? android.view.inputmethod.InputMethodManager)
                    ?.showInputMethodPicker()
            } catch (e: Exception) {
                // No switcher available; stay put.
            }
        }
    }

    private fun onCancelTapped() {
        if (state == State.RECORDING) {
            finishRecording(upload = false)
        } else {
            cancelWork()
        }
        hapticTap()
    }

    private fun onLevelChanged(level: Float) {
        // Keep the per-chunk UI callback tiny: it touches only the wave view.
        // The blocked evaluation (a wall-clock read plus recorder state) runs
        // at most once per BLOCKED_CHECK_INTERVAL_MS — its answer can only
        // flip after 2 s of capture silence, so per-chunk checks are wasted
        // work. The cached hint string is resolved only on the flip edge.
        waveView?.setAmplitude(level)
        if (state != State.RECORDING) return
        val now = System.currentTimeMillis()
        if (now - lastBlockedCheckMs < BLOCKED_CHECK_INTERVAL_MS) return
        lastBlockedCheckMs = now
        val blocked = recorder?.isMicMaybeBlocked() == true
        if (blocked == blockedHintShown) return
        blockedHintShown = blocked
        if (blocked) {
            val hint = blockedHint ?: getString(R.string.ime_mic_blocked_hint).also { blockedHint = it }
            showNotice(hint)
        } else {
            // The microphone recovered. Without this the blocked hint stayed on
            // screen for the rest of the take, because nothing else writes this row
            // while recording — the reported "extra line" that would not go away.
            clearNotice()
        }
    }

    private fun startRecording() {
        cancelWork()
        // Live-marker models stream over a continuous WebSocket session
        // (interim hypotheses replace the preview live); everything else
        // records-then-uploads the one-shot path below untouched.
        if (requiresLive(settings.model)) {
            startLiveStreaming()
            if (state == State.RECORDING) hapticTap()
            return
        }
        val rec = AudioRecorder(
            this@VoiceImeService,
            onLevel = { level ->
                mainHandler.post {
                    onLevelChanged(level)
                }
            },
        )
        recorder = rec
        try {
            rec.start()
        } catch (e: IllegalStateException) {
            recorder = null
            showError(getString(R.string.ime_error_mic))
            return
        }
        state = State.RECORDING
        beginCapture {
            finishRecording(
                upload = true,
                liveStopReason = LiveSessionState.SESSION_LIMIT_REACHED,
            )
        }
    }

    /**
     * Shared capture prologue for startRecording/startLiveStreaming: state,
     * timer, and cap wiring. The [onCap] callback fires at the 10 minute local cap.
     */
    private fun beginCapture(onCap: () -> Unit) {
        recordStartMs = System.currentTimeMillis()
        lastTimerSecond = -1
        blockedHintShown = false
        lastBlockedCheckMs = 0L
        renderState()
        // No text write for the recording state: renderTransportPill already sets
        // the pill's own label ("Tap to stop") and icon from the state, and the
        // status line's copy of it was the second half of the duplicated row.
        startTimer()
        // 10 min hard cap in addition to the recorder's own auto-stop.
        // Named handle (not an anonymous lambda) so stopTimer() can remove
        // exactly this callback instead of wiping the whole message queue.
        capRunnable?.let { mainHandler.removeCallbacks(it) }
        val cap = Runnable { if (state == State.RECORDING) onCap() }
        capRunnable = cap
        mainHandler.postDelayed(cap, RECORD_CAP_MS)
    }

    /**
     * Live streaming path (cookbook pattern): socket opens on mic tap, mic
     * buffers stream while speaking, interim hypotheses REPLACE the status
     * preview live, Stop closes the turn and the final commits. The one-shot
     * record→upload path is untouched for non-live models.
     */
    private var liveStreamingSession: LlmClient.LiveSession? = null
    private val liveFinalParts = StringBuilder()
    private var liveLastInterim = ""

    /**
     * Transcription mode the live session was opened in, captured when the
     * session opens. It is what `NodalCaptionPolicy` needs to know whether a
     * finalized transcript is one segment or the whole session — the difference
     * between appending and replacing. Read from the session rather than from
     * settings, so a setting changed mid-take cannot re-interpret text that has
     * already arrived under the other mode.
     */
    private var liveMode = NodalCaptionPolicy.Mode.SMART

    /** Commit coroutine for the Stop flow; Cancel taps cancel this, not the socket. */
    private var liveCommitJob: Job? = null
    /** Guard for the session currently allowed to write live buffers. */
    private val liveGuard = LiveSessionGuard()

    /**
     * Opens the live session with guarded interim/final/error callbacks.
     * Capture the session id at start: reading the guard at fire time
     * would see the converged value and accept every session's
     * callbacks, including a previous session's late ones.
     */
    private fun openLiveSession(keys: List<String>): LlmClient.LiveSession {
        val model = settings.model
        val sessionId = liveGuard.next()
        // The mode is read once, here, and kept for the whole session: it decides
        // whether a finalized transcript appends or replaces, and a take's text
        // must be interpreted by one rule from start to finish.
        liveMode = if (settings.smartMode) {
            NodalCaptionPolicy.Mode.SMART
        } else {
            NodalCaptionPolicy.Mode.VERBATIM
        }
        val session = llm.startLiveSession(
            key = keys[keyCursor % keys.size],
            baseUrl = settings.baseUrl,
            model = model,
            smartMode = settings.smartMode,
            onState = { lifecycle ->
                mainHandler.post {
                    when (lifecycle) {
                        LiveSessionState.SERVER_GOING_AWAY -> {
                            if (state == State.RECORDING) {
                                finishRecording(
                                    upload = true,
                                    liveStopReason = LiveSessionState.SERVER_GOING_AWAY,
                                )
                            }
                        }
                        LiveSessionState.NETWORK_FAILURE -> {
                            if (state == State.RECORDING) {
                                cancelWork()
                            }
                        }
                        else -> Unit
                    }
                }
            },
            onInterim = { preview ->
                mainHandler.post {
                    if (state == State.RECORDING && liveGuard.isCurrent(sessionId)) {
                        liveLastInterim = preview
                        // The hypothesis is a caption, not the transcript: it is
                        // displayed and never committed (Google: render interim
                        // as live subtitles or preview captions).
                        //
                        // It goes to the caption view ONLY. Writing it to the
                        // status line as well renders the same words twice in two
                        // typefaces, and the status line's job is the state
                        // ("Recording…"), not the text being produced.
                        captionView?.setCaption(preview)
                    }
                }
            },
            onFinal = { text ->
                mainHandler.post {
                    if (liveGuard.isCurrent(sessionId) &&
                        (state == State.RECORDING || state == State.UPLOADING)
                    ) {
                        // Never append directly. SMART sends the whole session so
                        // far, VERBATIM sends one segment, and only the policy
                        // knows which is which: appending in SMART duplicated
                        // every earlier turn (Google: "replace its active
                        // transcript buffer with each finalized
                        // input_transcription instead of appending, or earlier
                        // turns will be duplicated"). The rule lives in
                        // NodalCaptionPolicy, where it is tested, so this call
                        // site has no way to pick the wrong one.
                        val next = NodalCaptionPolicy.nextBuffer(
                            liveFinalParts.toString(),
                            text,
                            liveMode,
                        )
                        liveFinalParts.setLength(0)
                        liveFinalParts.append(next)
                        // The take's text, with the caption cleared: the words are
                        // no longer a hypothesis once finalized. The caption view's
                        // alone — see onInterim above.
                        captionView?.setText(next)
                        captionView?.setCaption("")
                    }
                }
            },
            onError = { message ->
                mainHandler.post { showError(message) }
            },
        )
        liveStreamingSession = session
        return session
    }

    private fun startLiveStreaming() {
        cancelWork()
        val keys = normalizeKeys(settings.apiKeys)
        if (keys.isEmpty()) {
            showError(getString(R.string.ime_error_no_key))
            return
        }
        val session = openLiveSession(keys)
        val rec = AudioRecorder(
            this@VoiceImeService,
            onLevel = { level ->
                mainHandler.post {
                    onLevelChanged(level)
                }
            },
            onPcmChunk = { pcm ->
                session.sendPcm(pcm)
            },
        )
        recorder = rec
        try {
            rec.start()
        } catch (e: IllegalStateException) {
            recorder = null
            session.close()
            liveStreamingSession = null
            showError(getString(R.string.ime_error_mic))
            return
        }
        liveFinalParts.setLength(0)
        liveLastInterim = ""
        // A new take starts with neither a caption nor carried-over text.
        captionView?.reset()
        state = State.RECORDING
        beginCapture {
            finishRecording(
                upload = true,
                liveStopReason = LiveSessionState.SESSION_LIMIT_REACHED,
            )
        }
        if (state == State.RECORDING) hapticTap()
    }

    /**
     * Stop on a Live session: close the turn and commit whatever finalized
     * text arrived (plus any last interim preview as fallback). Never hangs:
     * no 75 s wait — the socket already streamed everything live.
     *
     * Stops the timer + recorder and reports the captured peak loudness.
     * Runs on the caller thread: keep off the UI thread (joins the
     * recording thread).
     */
    private suspend fun stopLiveRecorder(rec: AudioRecorder?): Float {
        return try {
            withContext(Dispatchers.IO) { rec?.stop() }?.second ?: 0f
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            0f
        }
    }

    /**
     * Closes the live turn and waits for the server's final signal
     * (~12 s fallback). Returns true when the server finalized the turn.
     */
    private suspend fun awaitLiveFinal(
        session: LlmClient.LiveSession?,
        reason: LiveSessionState = LiveSessionState.USER_STOPPED,
    ): Boolean {
        try {
            session?.finish(reason)
        } catch (e: Exception) {
            // Session already dead; fall through to whatever arrived.
        }
        // Signal-driven: commit when the server reports turn completion or
        // closes cleanly; the ~12 s fallback commits whatever interim/final
        // text already arrived.
        val signaled = try {
            session?.awaitFinal(12_000) ?: false
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            false
        }
        if (!signaled) {
            Log.d("VoiceIme", "live-commit: no final signal in 12s, committing fallback")
        }
        try {
            session?.close()
        } catch (e: Exception) {
            // Socket already settled via turnComplete/onClosed.
        }
        return signaled
    }

    /**
     * Assembles the commit text from live callbacks only: finalized parts,
     * else the last interim hypothesis. Never reads [statusText]: that view
     * can already hold an error/status label by the time finalization settles,
     * and typing it into the editor as dictated speech is exactly the bug this
     * seam closes. Empty when no transcript text arrived, or when the stop
     * flow no longer owns the commit (an error or cancel took over).
     */
    private fun resolveLiveText(finalText: String): String = LiveCommitPolicy.resolveCommitText(
        finalText = finalText,
        interimText = liveLastInterim,
        stillUploading = state == State.UPLOADING,
    )

    /** Stops the recorder and reports the captured peak. Only suspension in
     * the commit prologue is the recorder join inside; the session was
     * captured synchronously by the caller and is used from the closure. */
    private suspend fun beginLiveCommit(rec: AudioRecorder?): Float = stopLiveRecorder(rec)

    /** Cancels without committing: closes the session and returns to idle. */
    private fun abortLiveCommit(session: LlmClient.LiveSession?) {
        try {
            session?.close()
        } catch (e: Exception) {
            // Already gone.
        }
        lastWav = null
        state = State.IDLE
        renderState()
    }

    private fun finishLiveStreaming(
        upload: Boolean,
        liveStopReason: LiveSessionState = LiveSessionState.USER_STOPPED,
    ) {
        stopTimer()
        // Capture the take's text synchronously, before the coroutine below: none
        // of the state writes in between clear it, but reading it here makes the
        // commit independent of that, and of any `onFinal` that arrives later.
        val committed = liveFinalParts.toString()
        val rec = recorder
        recorder = null
        val session = liveStreamingSession
        liveStreamingSession = null
        state = State.UPLOADING
        renderState()
        liveCommitJob?.cancel()
        liveCommitJob = serviceScope.launch {
            // session was captured synchronously above; only the recorder
            // join suspends below — the field is never re-read after it.
            val peak = beginLiveCommit(rec)
            if (!upload) {
                abortLiveCommit(session)
                return@launch
            }
            // Hand the session to the commit flow: lifecycle must not kill it.
            session?.detach()
            // Read buffers BEFORE the silence gate: quiet gain with a valid
            // server transcript still commits instead of crying no-speech.
            val preText = liveFinalParts.toString().trim()
                .ifEmpty { liveLastInterim.trim() }
            if (AudioRecorder.isSilent(peak) && preText.isEmpty()) {
                try {
                    session?.close()
                } catch (e: Exception) {
                    // Already gone.
                }
                lastWav = null
                showError(getString(R.string.ime_error_no_speech))
                return@launch
            }
            awaitLiveFinal(session, liveStopReason)
            val text = resolveLiveText(committed)
            if (text.isEmpty()) {
                // A failure that surfaced during finalization already owns the
                // view (and may explain the empty text); don't overwrite it
                // with a generic message. resolveLiveText() returned "" for
                // that case, so nothing was committed either.
                if (state == State.UPLOADING) showError(getString(R.string.ime_error_empty))
            } else {
                val usedKeys = normalizeKeys(settings.apiKeys)
                if (usedKeys.isNotEmpty()) {
                    keyCursor = (keyCursor + 1) % usedKeys.size
                }
                deliverTranscript(text)
            }
        }
    }

    private fun finishRecording(
        upload: Boolean,
        liveStopReason: LiveSessionState = LiveSessionState.USER_STOPPED,
    ) {
        if (state != State.RECORDING) return
        // Live session owns its lifecycle; the one-shot path below is for
        // non-live models only.
        if (liveStreamingSession != null) {
            finishLiveStreaming(upload, liveStopReason)
            return
        }
        stopTimer()
        val rec = recorder
        recorder = null
        // rec.stop() joins the recording thread (bounded 2 s): keep it off
        // the UI thread so Stop never janks, and show an intermediate state.
        state = State.UPLOADING
        renderState()
        serviceScope.launch {
            val (wav, peak) = try {
                withContext(Dispatchers.IO) { rec?.stop() } ?: (ByteArray(0) to 0f)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                ByteArray(0) to 0f
            }
            finishRecordingAfterStop(upload, wav, peak)
        }
    }

    private fun finishRecordingAfterStop(upload: Boolean, wav: ByteArray, peak: Float) {
        if (!upload) {
            lastWav = null
            state = State.IDLE
            renderState()
            return
        }
        if (AudioRecorder.isSilent(peak)) {
            lastWav = null
            showError(getString(R.string.ime_error_no_speech))
            return
        }
        if (wav.size <= 1000) {
            lastWav = null
            showError(getString(R.string.ime_error_no_audio))
            return
        }
        lastWav = wav
        transcribeJob?.cancel()
        // Already in UPLOADING (set before stop completed); just launch.
        val baseUrl = settings.baseUrl
        val apiKeys = settings.apiKeys
        val model = settings.model
        val customPrompt = settings.customPrompt
        val smartMode = settings.smartMode
        val start = keyCursor
        transcribeJob = serviceScope.launch {
            var transcript: String? = null
            var usedIndex: Int? = null
            var failure: String? = null
            try {
                val result = llm.transcribe(wav, apiKeys, baseUrl, model, start, customPrompt, smartMode)
                transcript = result.first
                usedIndex = result.second
            } catch (e: TranscribeException) {
                failure = e.message ?: getString(R.string.ime_error_network)
            }
            if (transcript != null) {
                val used = usedIndex
                if (apiKeys.isNotEmpty() && used != null) {
                    keyCursor = (used + 1) % apiKeys.size
                }
                deliverTranscript(transcript)
            } else {
                showError(failure ?: getString(R.string.ime_error_network))
            }
        }
    }

    private fun retryLast() {
        val wav = lastWav ?: return
        transcribeJob?.cancel()
        // Exponential backoff on manual retries (immediate, 2s, 4s, cap 8s)
        // so hammering Retry during an outage doesn't burn keys instantly.
        val waitMs = retryBackoffMs
        retryBackoffMs = (if (waitMs == 0L) 2000L else waitMs * 2).coerceAtMost(8000L)
        state = State.UPLOADING
        renderState()
        val baseUrl = settings.baseUrl
        val apiKeys = settings.apiKeys
        val model = settings.model
        val customPrompt = settings.customPrompt
        val smartMode = settings.smartMode
        val start = keyCursor
        transcribeJob = serviceScope.launch {
            if (waitMs > 0) delay(waitMs)
            var transcript: String? = null
            var usedIndex: Int? = null
            var failure: String? = null
            try {
                val result = llm.transcribe(wav, apiKeys, baseUrl, model, start, customPrompt, smartMode)
                transcript = result.first
                usedIndex = result.second
            } catch (e: TranscribeException) {
                failure = e.message ?: getString(R.string.ime_error_network)
            }
            if (transcript != null) {
                val used = usedIndex
                if (apiKeys.isNotEmpty() && used != null) {
                    keyCursor = (used + 1) % apiKeys.size
                }
                retryBackoffMs = 0L
                deliverTranscript(transcript)
            } else {
                showError(failure ?: getString(R.string.ime_error_network))
            }
        }
    }

    /** Clipboard first so the text survives even if commit fails. */
    private fun copyTranscriptToClipboard(capped: String) {
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("voice-ime", capped)
            if (passwordField) markClipSensitive(clip.description)
            cm.setPrimaryClip(clip)
            lastClipFingerprint = ClipboardPolicy.clipFingerprint("voice-ime", capped, "text/plain")
        } catch (e: Exception) {
            // Clipboard unavailable; still try commitText.
        }
    }

    private fun commitTranscriptToInput(capped: String) {
        val ic = currentInputConnection ?: return
        try {
            ic.finishComposingText()
            ic.beginBatchEdit()
            try {
                ic.commitText(capped, 1)
            } finally {
                ic.endBatchEdit()
            }
        } catch (e: Exception) {
            // Fall through to clipboard-only path with toast.
        }
    }

    private fun deliverTranscript(text: String) {
        if (text.isBlank()) {
            showError(getString(R.string.ime_error_empty))
            return
        }
        lastWav = null
        val capped = ClipboardPolicy.truncateCommit(text)
        val saveJob = maybeSaveClip(capped)
        copyTranscriptToClipboard(capped)
        commitTranscriptToInput(capped)
        // The words are in the field now — at the cursor, where the user is
        // looking. Holding a copy on the strip would show text that has already
        // arrived somewhere else, so the take's surface is cleared at the moment
        // of delivery rather than waiting for the idle render to do it.
        captionView?.reset()
        liveLastInterim = ""
        if (capped.length != text.length) {
            Toast.makeText(this, R.string.ime_commit_truncated, Toast.LENGTH_LONG).show()
        }
        state = State.IDLE
        renderState()
        // Sequence the chip reload after the history write: both do IO and
        // would otherwise race, leaving the chip without the new transcript.
        if (saveJob != null) {
            serviceScope.launch {
                saveJob.join()
                refreshClipStrip()
            }
        } else {
            refreshClipStrip()
        }
        // The confirmation is announced through the transport pill, which is
        // visible in every state. Announcing through the notice row would be
        // dropped here: `announceForAccessibility` is a no-op on a view with no
        // parent, and at this point the row is GONE. The idle *text* needs no write
        // either — renderState above already set the pill's label from the state.
        transportLabel?.announceForAccessibility(
            getString(R.string.ime_announced_committed, text.take(120)),
        )
        hapticConfirm()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            Toast.makeText(this, R.string.ime_copied_paste, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Show a message the transport pill cannot carry — a failure or a hint the
     * user has to act on. The row is hidden again by [clearNotice] and on every
     * IDLE render, so a notice can never outlive the state that produced it.
     *
     * The announcement goes through [statusText] rather than the row: the view is
     * a child of the row, so it stays attached for accessibility even while the
     * row is GONE. `announceForAccessibility` only fires when the view still has a
     * parent, which is why the row is hidden rather than the TextView removed.
     */
    private fun showNotice(message: String) {
        setVisible(statusRow, true)
        statusText?.text = message
        statusText?.announceForAccessibility(message)
    }

    /** Hide the notice row. Safe to call when there is nothing to hide. */
    private fun clearNotice() {
        setVisible(statusRow, false)
        if (fallbackMode) {
            // The fallback has no row to hide and no transport pill either, so its
            // status text is the only label the user has. Show the idle state there
            // rather than blanking the screen.
            statusText?.setText(R.string.ime_status_idle)
        } else {
            statusText?.text = ""
        }
    }

    private fun showError(message: String) {
        // showError is the single funnel into ERROR from every recording,
        // upload, and live path, so one haptic here covers all ERROR
        // transitions exactly once — no tap-site or callback bookkeeping.
        val entering = state != State.ERROR
        state = State.ERROR
        renderState()
        // After renderState, which hides the row for IDLE — ERROR is not IDLE, so
        // the notice survives; the ordering just keeps the two rules independent.
        showNotice(message)
        if (entering) hapticTap()
    }

    private fun openSettings() {
        val intent = Intent(this, SettingsActivity::class.java)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private fun cancelWork() {
        stopTimer()
        transcribeJob?.cancel()
        transcribeJob = null
        liveCommitJob?.cancel()
        liveCommitJob = null
        llm.cancel()
        // A detached session belongs to the commit flow: kill the job above,
        // never the socket — the job's cancellation settles it. An attached
        // (still recording) session dies here.
        val attached = liveStreamingSession
        liveStreamingSession = null
        if (attached != null && !attached.isDetached()) {
            try {
                attached.close()
            } catch (e: Exception) {
                // Session already gone.
            }
        }
        liveFinalParts.setLength(0)
        liveLastInterim = ""
        // A new take starts with neither a caption nor carried-over text.
        captionView?.reset()
        // Null synchronously, discard off Main: discard() joins the capture
        // thread (bounded 2 s then unbounded on a stuck mic read) and every
        // caller runs on Main. Runs in discardScope — NOT serviceScope, which
        // onDestroy cancels immediately after this returns.
        val rec = recorder
        recorder = null
        if (rec != null) {
            discardScope.launch {
                try {
                    rec.discard()
                } catch (e: Exception) {
                    // Best-effort teardown; nothing to report to the user.
                }
            }
        }
        lastWav = null
        if (state == State.RECORDING || state == State.UPLOADING) {
            state = State.IDLE
            mainHandler.post { renderState() }
        }
    }

    /**
     * Sets visibility only when it actually changes. renderState() runs on
     * every focus/timer-adjacent event; redundant setVisibility calls would
     * each schedule a full measure/layout pass on the IME window.
     */
    private fun setVisible(view: View?, visible: Boolean) {
        if (view != null && (view.visibility == View.VISIBLE) != visible) {
            view.visibility = if (visible) View.VISIBLE else View.GONE
        }
    }

    private fun renderState() {
        statusDot?.backgroundTintList = when (state) {
            State.RECORDING -> dotRecording
            State.UPLOADING -> dotUploading
            State.ERROR -> dotError
            else -> dotIdle
        }
        // The plate follows the same state machine. Each phase has its own mode
        // and hue, so this is the one place the hero is driven from — the view
        // never decides which figure to hold.
        waveView?.setPhase(
            when (state) {
                State.RECORDING -> NodalModePolicy.Phase.LISTENING
                State.UPLOADING -> NodalModePolicy.Phase.SETTLING
                State.ERROR -> NodalModePolicy.Phase.ERROR
                else -> NodalModePolicy.Phase.IDLE
            },
        )
        val recording = state == State.RECORDING
        val uploading = state == State.UPLOADING
        val error = state == State.ERROR
        micButton?.isEnabled = !uploading
        // Recording must survive a tap on Stop: keep the screen awake for
        // the whole take, otherwise the device sleeps mid-dictation and the
        // recording is lost. Cleared on every non-recording state below.
        rootView?.keepScreenOn = recording
        renderTransportPill(recording, uploading)
        renderActionsRow(recording, uploading, error)
        renderEnterKey(error)
        if (state == State.IDLE) {
            clearNotice()
            timerText?.text = "0:00"
            waveView?.reset()
            // The take's text has been committed into the field by now, so
            // holding it on screen would show the idle status ("Tap the mic and
            // speak") above words that are already somewhere else. Clearing here
            // and at take start means a stale transcript cannot appear at either
            // end of a take.
            captionView?.reset()
        }
    }

    /**
     * Transport pill: icon + label follow state (mic idle, stop
     * recording, sending uploading). Timer ticks inside the pill.
     * Ghost cancel sits in-row while recording/uploading — no second
     * button row.
     */
    private fun renderTransportPill(recording: Boolean, uploading: Boolean) {
        val pillRes = if (recording) {
            R.string.ime_transport_stop
        } else if (uploading) {
            R.string.ime_transport_uploading
        } else {
            R.string.ime_transport_idle
        }
        transportLabel?.text = getString(pillRes)
        transportIcon?.setImageResource(
            if (recording) android.R.drawable.ic_media_pause
            else android.R.drawable.ic_btn_speak_now,
        )
        val micDesc = if (recording) {
            getString(R.string.ime_mic_stop_description)
        } else {
            getString(R.string.ime_mic_description)
        }
        if (micButton?.contentDescription?.toString() != micDesc) {
            micButton?.contentDescription = micDesc
        }
        setVisible(timerText, recording)
    }

    /**
     * Collapse the actions row unless a child is actually visible:
     * Cancel now lives in the transport row but still joins the rule,
     * so the wiring stays uniform if it ever moves back.
     */
    private fun renderActionsRow(recording: Boolean, uploading: Boolean, error: Boolean) {
        val showCancel = recording || uploading
        setVisible(cancelButton, showCancel)
        val showRetry = error && lastWav != null
        val showSettings = error
        setVisible(retryButton, showRetry)
        setVisible(settingsButton, showSettings)
        setVisible(
            actionsRow,
            ImeLayoutPolicy.actionsRowVisible(showCancel, showRetry, showSettings),
        )
    }

    private fun renderEnterKey(error: Boolean) {
        val idleish = state == State.IDLE || error
        setVisible(enterButton, idleish)
        if (idleish) {
            val actionId = lastEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
                ?: EditorInfo.IME_ACTION_UNSPECIFIED
            if (actionId != lastEnterAction) {
                lastEnterAction = actionId
                enterButton?.text = enterLabel(actionId)
            }
        } else {
            lastEnterAction = Int.MIN_VALUE
        }
    }

    private fun startTimer() {
        stopTimer()
        val runnable = object : Runnable {
            override fun run() {
                val now = System.currentTimeMillis()
                val seconds = ((now - recordStartMs) / 1000).toInt().coerceAtLeast(0)
                if (seconds != lastTimerSecond) {
                    lastTimerSecond = seconds
                    timerText?.text = formatElapsed(seconds)
                }
                if (state == State.RECORDING) {
                    mainHandler.postDelayed(this, ImeLayoutPolicy.nextTimerDelayMs(now - recordStartMs))
                }
            }
        }
        timerRunnable = runnable
        mainHandler.post(runnable)
    }

    private fun stopTimer() {
        timerRunnable?.let { mainHandler.removeCallbacks(it) }
        timerRunnable = null
        capRunnable?.let { mainHandler.removeCallbacks(it) }
        capRunnable = null
    }

    // ---- Clipboard history (opt-in, text-only) ----

    private fun store(): ClipboardStore? {
        var s = clipboardStore
        if (s == null) {
            s = ClipboardStore.forContext(this)
            clipboardStore = s
        }
        return s
    }

    private fun applyClipPrefs() {
        val s = store() ?: return
        s.enabled = ClipboardHistoryActivity.isEnabled(this)
        s.maxUnpinned = ClipboardHistoryActivity.maxCount(this)
        s.ttlMs = ClipboardHistoryActivity.ttlMs(this)
    }

    private fun refreshClipStrip() {
        if (!ClipboardHistoryActivity.isEnabled(this)) {
            clipEntries = emptyList()
            mainHandler.post { renderClipChip(emptyList()) }
            return
        }
        serviceScope.launch {
            val s = store()
            val entries = try {
                withContext(Dispatchers.IO) {
                    if (s == null) emptyList() else s.load()
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                emptyList()
            }
            clipEntries = entries
            mainHandler.post { renderClipChip(entries) }
        }
    }

    /**
     * History chip: one compact button with the saved-clip count; tap
     * opens the full popup. GONE when history is off, the field is a
     * password, or nothing is saved yet — the strip never takes space.
     */
    private fun renderClipChip(entries: List<ClipboardEntry>) {
        val badge = clipBadge ?: return
        if (passwordField || entries.isEmpty()) {
            setVisible(badge, false)
            return
        }
        badge.text = getString(R.string.clipboard_chip_count, entries.size)
        badge.contentDescription = getString(R.string.clipboard_open_manager)
        setVisible(badge, true)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rotation / divider-drag / fold: re-render the chip and drop a
        // stale popup.
        dismissClipPopup()
        renderClipChip(clipEntries)
        // The cached view must re-read its resources. onCreateInputView returns
        // the same instance rather than re-inflating it — which is what keeps the
        // system from being handed a detached view — so this view survived the
        // rotation holding the *portrait* integer values, and values-land was
        // never consulted. This is Google's documented requirement for an IME
        // that handles the change itself: "all of these configuration changes can
        // impact the resource values seen by the application, so you will
        // generally need to re-retrieve all resources".
        captionView?.refreshResources()
        // The window may have changed size (rotation, split-screen divider, fold), so
        // the centred column's cap has to be re-evaluated against the new width.
        applyContentWidth()
        // A day/night flip needs the same treatment as the rotation, for the same
        // reason and with one extra step: the cached view is re-inflated, because
        // the two custom views resolve their colours in `init` and a view that has
        // already run `init` cannot be told to forget them. Google documents
        // `setInputView` for exactly this — "you only need to call this when
        // dynamically changing the view".
        if (nightModeChanged(newConfig)) rebuildInputView()
        refreshNightModeCaches()
        renderState()
    }

    /** Latest night mode seen, so a flip is told apart from a rotation. */
    private var lastNightMode = Configuration.UI_MODE_NIGHT_UNDEFINED

    private fun nightModeChanged(config: Configuration): Boolean {
        val night = config.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val changed = night != lastNightMode
        lastNightMode = night
        return changed
    }

    /**
     * Re-inflate the input view so every colour comes from the new configuration.
     *
     * The views are rebuilt rather than re-tinted because both custom views resolve
     * their palette once, in `init`: the plate builds a hue map and the caption
     * builds two paints. A refresh API on each would be more code and one more
     * thing to keep in step with the `init` blocks; re-inflating reuses the path
     * that already exists and is already exercised on every launch.
     */
    private fun rebuildInputView() {
        val old = rootView ?: return
        (old.parent as? ViewGroup)?.removeView(old)
        // Clear the cache so onCreateInputView inflates instead of returning it.
        rootView = null
        try {
            setInputView(onCreateInputView())
        } catch (t: Throwable) {
            // Re-inflation failing must not leave the keyboard with no view at all;
            // the old one is detached, so fall back to it as it was.
            Log.e("VoiceIme", "input view rebuild failed, keeping the old view", t)
            rootView = old
            setInputView(old)
        }
    }

    /**
     * Drops cached colours that were resolved from a previous configuration.
     *
     * The status dot's tints are `ColorStateList`s built at inflation and the
     * plate's hue map is built in its `init`; both would keep the old theme's
     * colours across a day/night flip if the view were reused. The plate is only
     * rebuilt when the input view is, so its `init` handles itself — this covers
     * the dot, which is re-tinted on every `renderState`.
     */
    private fun refreshNightModeCaches() {
        dotIdle = ColorStateList.valueOf(getColor(R.color.ime_dot_idle))
        dotRecording = ColorStateList.valueOf(getColor(R.color.ime_dot_recording))
        dotUploading = ColorStateList.valueOf(getColor(R.color.ime_dot_uploading))
        dotError = ColorStateList.valueOf(getColor(R.color.ime_dot_error))
    }

    override fun onEvaluateFullscreenMode(): Boolean = ImeLayoutPolicy.fullscreenMode()

    private fun commitClipEntry(entry: ClipboardEntry) {
        if (entry.text.isBlank()) return
        val capped = ClipboardPolicy.truncateCommit(entry.text)
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("voice-ime", capped)
            if (passwordField || entry.isSensitive) markClipSensitive(clip.description)
            cm.setPrimaryClip(clip)
            lastClipFingerprint = ClipboardPolicy.clipFingerprint("voice-ime", capped, "text/plain")
        } catch (e: Exception) {
            return
        }
        val ic = currentInputConnection ?: return
        try {
            ic.finishComposingText()
            ic.beginBatchEdit()
            try {
                ic.commitText(capped, 1)
            } finally {
                ic.endBatchEdit()
            }
        } catch (e: Exception) {
            // Clipboard already holds the text; nothing further to do.
        }
        hapticConfirm()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            Toast.makeText(this, R.string.ime_copied_paste, Toast.LENGTH_SHORT).show()
        }
    }

    /** Captures our own transcript into history (point (a)): before clipboard overwrite. */
    /**
     * Saves [text] to history and refreshes the chip when done. Returns the
     * save job so callers can sequence a reload after it (the store write
     * and a concurrent load would otherwise race); null when nothing to save.
     */
    private fun maybeSaveClip(text: String): Job? {
        if (!ClipboardHistoryActivity.isEnabled(this)) return null
        if (passwordField) return null
        if (!ClipboardPolicy.shouldCapture(text)) {
            if (text.length > ClipboardPolicy.MAX_ITEM_CHARS) {
                mainHandler.post {
                    Toast.makeText(this, R.string.clipboard_too_large, Toast.LENGTH_SHORT).show()
                }
            }
            return null
        }
        return serviceScope.launch {
            val updated = try {
                withContext(Dispatchers.IO) { store()?.add(text) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                // History is best-effort; delivery already succeeded.
                null
            }
            if (updated != null) {
                clipEntries = updated
                mainHandler.post { renderClipChip(updated) }
            }
        }
    }

    private fun registerClipListener() {
        if (!ClipboardHistoryActivity.isEnabled(this)) return
        if (clipListener != null) return
        val cm = try {
            getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        } catch (e: Exception) {
            return
        }
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            mainHandler.post { onPrimaryClipChanged(cm) }
        }
        clipListener = listener
        try {
            cm.addPrimaryClipChangedListener(listener)
        } catch (e: Exception) {
            clipListener = null
        }
    }

    private fun unregisterClipListener() {
        val listener = clipListener ?: return
        clipListener = null
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.removePrimaryClipChangedListener(listener)
        } catch (e: Exception) {
            // Listener already gone; nothing to do.
        }
    }

    /**
     * Gap fix: copies made while the IME was hidden never fired the
     * listener (unregistered in onWindowHidden/onFinishInputView), so the
     * history missed the latest clip. Snapshot once on every input-view
     * start; the fingerprint guard inside drops it if already captured.
     */
    private fun snapshotSystemClip() {
        if (!ClipboardHistoryActivity.isEnabled(this)) return
        val cm = try {
            getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        } catch (e: Exception) {
            return
        }
        onPrimaryClipChanged(cm)
    }

    /** Point (b): external copies while the IME is visible. Never coerces at bind time. */
    private fun onPrimaryClipChanged(cm: ClipboardManager) {
        if (!ClipboardHistoryActivity.isEnabled(this)) return
        if (passwordField) return
        val info = lastEditorInfo
        if (info != null && ClipboardPolicy.hasNoPersonalizedLearning(info.imeOptions)) return
        val hasClip = try {
            cm.hasPrimaryClip()
        } catch (e: Exception) {
            false
        }
        if (!hasClip) return
        val desc = try {
            cm.primaryClipDescription
        } catch (e: Exception) {
            null
        }
        if (desc == null || !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)) return
        if (hasSensitiveExtra(desc)) return
        val label = try {
            desc.label?.toString()
        } catch (e: Exception) {
            null
        }
        val text = try {
            val item = cm.primaryClip?.getItemAt(0) ?: return
            // Explicit user copy into the visible IME: coerce only here, never at bind.
            item.coerceToText(this)?.toString()
        } catch (e: Exception) {
            return
        }
        if (text.isNullOrBlank()) return
        val fingerprint = ClipboardPolicy.clipFingerprint(label, text, ClipDescription.MIMETYPE_TEXT_PLAIN)
        if (fingerprint == lastClipFingerprint) return
        lastClipFingerprint = fingerprint
        if (!ClipboardPolicy.shouldCapture(text)) return
        serviceScope.launch {
            val updated = try {
                withContext(Dispatchers.IO) { store()?.add(text) } ?: return@launch
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                return@launch
            }
            clipEntries = updated
            mainHandler.post { renderClipChip(updated) }
        }
    }

    private fun hasSensitiveExtra(desc: ClipDescription): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return try {
            val extras = desc.extras ?: return false
            extras.containsKey(ClipboardPolicy.EXTRA_IS_SENSITIVE)
        } catch (e: Exception) {
            false
        }
    }

    private fun showClipPopup() {
        dismissClipPopup()
        if (passwordField) return
        val root = rootView ?: return
        val entries = clipEntries
        if (entries.isEmpty()) {
            Toast.makeText(this, R.string.clipboard_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val list = ListView(this).apply {
            adapter = clipPopupAdapter(entries)
            setOnItemClickListener { _, _, position, _ ->
                dismissClipPopup()
                commitClipEntry(entries[position])
            }
            setOnItemLongClickListener { _, _, position, _ ->
                deleteClipEntry(entries[position])
                true
            }
        }
        val baseHeightPx = resources.getDimensionPixelSize(R.dimen.clip_popup_height)
        val viewHeightPx = rootView?.height ?: 0
        val popup = PopupWindow(
            list,
            ViewGroup.LayoutParams.MATCH_PARENT,
            ImeLayoutPolicy.popupHeightPx(baseHeightPx, viewHeightPx),
            true,
        )
        clipPopup = popup
        try {
            popup.showAtLocation(root, Gravity.BOTTOM, 0, 0)
        } catch (e: Exception) {
            clipPopup = null
        }
    }

    private fun clipPopupAdapter(entries: List<ClipboardEntry>): BaseAdapter {
        return object : BaseAdapter() {
            override fun getCount(): Int = entries.size
            override fun getItem(position: Int): ClipboardEntry = entries[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView as? TextView ?: TextView(this@VoiceImeService).apply {
                    minimumHeight = resources.getDimensionPixelSize(R.dimen.clip_popup_row_min_height)
                    // The dimen already carries the SP *unit*; getDimension has
                    // resolved it to pixels. Passing PX tells setTextSize not to
                    // scale it again, which the old form did the hard way:
                    // `getDimension(...) / scaledDensity` converted px back to a
                    // number that setTextSize then treated as SP.
                    //
                    // That round trip was not just roundabout, it was wrong.
                    // `scaledDensity` was deprecated in API 34 because it "is no
                    // longer accurate due to adaptive non-linear font scaling", so
                    // on a device using large font sizes the row's text came out
                    // at a size the user never asked for.
                    setTextSize(
                        TypedValue.COMPLEX_UNIT_PX,
                        resources.getDimension(R.dimen.clip_popup_text_size),
                    )
                }
                row.text = ClipboardPolicy.sanitizePreview(getItem(position))
                return row
            }
        }
    }

    private fun deleteClipEntry(entry: ClipboardEntry) {
        serviceScope.launch {
            val updated = try {
                withContext(Dispatchers.IO) { store()?.deleteAt(entry.id) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                null
            }
            if (updated != null) {
                clipEntries = updated
                mainHandler.post {
                    dismissClipPopup()
                    renderClipChip(updated)
                    if (updated.isNotEmpty()) showClipPopup()
                }
            }
        }
    }

    private fun dismissClipPopup() {
        try {
            clipPopup?.dismiss()
        } catch (e: Exception) {
            // Already dismissed.
        }
        clipPopup = null
    }

    /**
     * Delegates to [PasswordFieldPolicy] so the IME agrees with the clipboard
     * gate and the floating overlay on what counts as a password field.
     */
    private fun isPasswordField(info: EditorInfo?): Boolean =
        info != null && PasswordFieldPolicy.isPasswordInputType(info.inputType)
}
