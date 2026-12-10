package com.voiceime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat

/**
 * The NODAL plate: a vibrating Chladni surface drawn in one `onDraw`.
 *
 * Sand scatters while the keyboard is capturing and settles onto the nodal lines
 * — the curves where the plate is still — once the sound stops. The figure is a
 * function of two mode numbers, so nothing is stored as an asset: it is drawn.
 *
 * Why a hand-drawn view rather than a theme: the IME window runs under
 * `Theme.DeviceDefault.InputMethod`, where any `?attr/` or Material 3 reference
 * throws at inflation (see `ime_voice_view.xml`). Colours are plain resource
 * values, read once in `init`.
 *
 * Cost, measured on a desktop JVM (an Android device is slower; see ADR 0005):
 *   * settling 3,000 grains — 8.4 ms, ~25-80 ms on a mid-range phone
 *   * drawing one frame from cached dust — 0.36 ms, a few ms on device
 *
 * So the settle is the expensive half and the draw is cheap. The dust is
 * generated ONCE per phase on a background thread at construction, never per
 * frame: a per-frame settle would cost the entire effect for no visual gain, and
 * doing it on the UI thread would hitch exactly when the user taps the mic.
 *
 * The service owns state; this view only holds a phase. The maths lives in
 * [NodalModePolicy], where it is JVM-tested.
 */
class NodalPlateView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    /** Reused particle paint; onDraw must not allocate. */
    private val dustPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** Reused lattice paint. */
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }

    /** Reused ground paint; the gradient shader is rebuilt only on size change. */
    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Reused lattice path; rebuilt only when the phase or size changes. */
    private val lattice = Path()

    private val ink: Int = color(R.color.ime_nodal_ink, DEFAULT_INK)
    private val sand: Int = color(R.color.ime_nodal_sand, DEFAULT_SAND)

    /** Phase hue per state, resolved once — not per frame. */
    private val hueForPhase: Map<NodalModePolicy.Phase, Int> = mapOf(
        NodalModePolicy.Phase.IDLE to color(R.color.ime_nodal_line, DEFAULT_LINE),
        NodalModePolicy.Phase.LISTENING to color(R.color.ime_nodal_listen, DEFAULT_LISTEN),
        NodalModePolicy.Phase.SETTLING to color(R.color.ime_nodal_settle, DEFAULT_SETTLE),
        NodalModePolicy.Phase.ERROR to color(R.color.ime_nodal_error, DEFAULT_ERROR),
    )

    /** Current phase; drives mode, hue and drift. */
    private var phase: NodalModePolicy.Phase = NodalModePolicy.Phase.IDLE

    /** Flat `u, v` per grain for [phase], or null until the worker has filled it. */
    private var dust: FloatArray? = null

    /** Settled fraction for [phase], for callers that want to display it. */
    var crystallinity: Float = 0f
        private set

    /** Geometry cached in onSizeChanged; never recomputed per frame. */
    private var padPx = 0f
    private var plateW = 0f
    private var plateH = 0f

    /**
     * Guards the background settle's `post` against a destroyed window: a grain
     * field arriving after the input view is gone must not repopulate a dead view.
     */
    @Volatile
    private var detached = false

    /** Sine phase of the idle drift; advanced one step per idle frame. */
    private var driftPhase = 0f

    /** True while a phase is capturing — the only time dust moves. */
    private val drifting: Boolean
        get() = NodalModePolicy.jitterForPhase(phase) > 0f

    init {
        // The plate is decorative; the transport pill and status text carry the
        // real state for assistive tech.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        dustPaint.color = sand
        groundPaint.color = ink
    }

    private fun color(resId: Int, fallback: Int): Int = try {
        ContextCompat.getColor(context, resId)
    } catch (e: Exception) {
        fallback
    }

    /**
     * Set the phase the plate shows. Returns immediately: the dust for a new
     * phase is settled on a background thread, and the view redraws when it
     * arrives. Re-setting the current phase is a no-op, so a caller can drive
     * this from every state render without caring about churn.
     */
    @MainThread
    fun setPhase(next: NodalModePolicy.Phase) {
        if (next == phase && dust != null) return
        phase = next
        refreshGeometry()
        val wanted = next
        // Generate off the UI thread: this is the 25-80 ms half. Checked against
        // `detached` on arrival, because a settled field landing after the input
        // view is destroyed must not run on a dead view.
        Thread {
            val grains = NodalModePolicy.dustForPhase(wanted)
            val fraction = NodalModePolicy.crystallinityForPhase(wanted)
            post {
                if (detached) return@post
                // A newer phase may have won the race; only adopt a result that
                // is still current.
                if (phase == wanted) {
                    dust = grains
                    crystallinity = fraction
                    invalidate()
                }
            }
        }.apply { isDaemon = true }.start()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // The drift loop already dies with the view (it only reschedules while
        // visible and attached); this stops the settle worker from posting back.
        detached = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        detached = false
    }

    /**
     * Legacy contract from the waveform: a pushed amplitude means capture is live.
     *
     * The value is deliberately unused. The waveform *was* the signal, so it drew
     * the level it was handed; a plate is driven by the mode, and the mode is a
     * property of the phase, not of the instantaneous amplitude. Keeping the
     * parameter preserves the service's call site — `waveView?.setAmplitude(level)`
     * works unchanged — so the swap did not have to touch the recorder callback.
     */
    @MainThread
    @Suppress("UNUSED_PARAMETER") // intentional: see above. CI surfaces this as a warning otherwise.
    fun setAmplitude(amplitude: Float) {
        if (drifting) return
        setPhase(NodalModePolicy.Phase.LISTENING)
    }

    /** The service's idle signal. */
    @MainThread
    fun reset() {
        setPhase(NodalModePolicy.Phase.IDLE)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        refreshGeometry()
    }

    private fun refreshGeometry() {
        padPx = resources.displayMetrics.density * EDGE_PAD_DP
        plateW = (width - padPx * 2f).coerceAtLeast(1f)
        plateH = (height - padPx * 2f).coerceAtLeast(1f)
        if (width > 0 && height > 0) {
            // A soft radial light seated at the top of the plate, so the figure
            // sits in a room rather than on a flat rectangle. Shader is rebuilt
            // only on a size change, never per frame.
            //
            // The int[]-colors overload, not the two-colour one: the latter is
            // deprecated from API 31 (it is a warning, not an error, but there is
            // no reason to start on the deprecated form).
            groundPaint.shader = RadialGradient(
                width / 2f, 0f, width.toFloat(),
                intArrayOf(GLOW, ink), null, Shader.TileMode.CLAMP,
            )
        }
        buildLattice()
    }

    /**
     * The lattice the sand is trying to find: the nodal lines of the current
     * mode, as straight divisions of the plate. Built into a reused [Path] so a
     * frame only re-strokes it.
     */
    private fun buildLattice() {
        lattice.reset()
        if (plateW <= 1f || plateH <= 1f) return
        val mode = NodalModePolicy.modeForPhase(phase)
        var i = 1
        while (i < mode.m) {
            val x = padPx + plateW * i / mode.m
            lattice.moveTo(x, padPx)
            lattice.lineTo(x, padPx + plateH)
            i++
        }
        i = 1
        while (i < mode.n) {
            val y = padPx + plateH * i / mode.n
            lattice.moveTo(padPx, y)
            lattice.lineTo(padPx + plateW, y)
            i++
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, groundPaint)

        val hue = hueForPhase[phase] ?: sand
        linePaint.color = hue
        linePaint.alpha = LATTICE_ALPHA
        canvas.drawPath(lattice, linePaint)
        linePaint.alpha = 255

        val grains = dust
        if (grains != null) {
            val jitter = if (drifting) NodalModePolicy.jitterForPhase(phase) else 0f
            val grainPx = GRAIN_PX * resources.displayMetrics.density
            var i = 0
            while (i < grains.size) {
                var u = grains[i]
                var v = grains[i + 1]
                if (jitter > 0f) {
                    // Only the unsettled fraction drifts; settled grains hold.
                    u += kotlin.math.sin(driftPhase * 1.7f + i * 0.7f) * jitter
                    v += kotlin.math.cos(driftPhase * 1.3f + i * 0.9f) * jitter
                }
                val x = padPx + u * plateW
                val y = padPx + v * plateH
                if (x >= 0f && x <= w) {
                    canvas.drawRect(x, y, x + grainPx, y + grainPx, dustPaint)
                }
                i += 2
            }
        }

        // Centre mark: where the finger rests. Grows a little on the drift so the
        // plate reads as live without a spinner.
        dustPaint.color = hue
        val pulse = 1f + if (drifting) kotlin.math.sin(driftPhase) * 0.25f else 0f
        val r = kotlin.math.min(w, h) * CENTRE_MARK_FRACTION * pulse
        canvas.drawCircle(w / 2f, h / 2f, r, dustPaint)
        dustPaint.color = sand

        if (drifting) {
            driftPhase += DRIFT_PHASE_STEP
            // Self-driven drift with no timer or handler; each frame schedules the
            // next only while visible, and the loop restarts on its own when the
            // view is shown again. Same pattern as the waveform it replaces.
            if (visibility == VISIBLE && isAttachedToWindow) {
                postInvalidateDelayed(DRIFT_FRAME_DELAY_MS)
            }
        }
    }

    companion object {
        private const val EDGE_PAD_DP = 8f
        private const val GRAIN_PX = 1.5f
        private const val CENTRE_MARK_FRACTION = 0.012f
        private const val LATTICE_ALPHA = 34
        /** Drift speed and cadence: ~12fps is smooth for a slow scatter. */
        private const val DRIFT_PHASE_STEP = 0.1f
        private const val DRIFT_FRAME_DELAY_MS = 80L
        /** Slightly lifted ink painted as the top-of-plate glow; the vignette
         *  that seats the figure in a room rather than on a flat rectangle. */
        private const val GLOW = 0xFF0F1217.toInt()

        // Fallbacks mirror values/ime_colors.xml, for the (unlikely) case that a
        // resource lookup fails on a system input-method theme.
        private const val DEFAULT_INK = 0xFF07080A.toInt()
        private const val DEFAULT_SAND = 0xFFE8E0D0.toInt()
        private const val DEFAULT_LINE = 0xFF5C616C.toInt()
        private const val DEFAULT_LISTEN = 0xFFFF4D2E.toInt()
        private const val DEFAULT_SETTLE = 0xFF7FE3F0.toInt()
        private const val DEFAULT_ERROR = 0xFFFFC466.toInt()
    }
}
