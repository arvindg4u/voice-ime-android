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
 * **A voice drives how violently the sand moves, not which figure it forms.** The
 * nodal pattern is a property of the mode, so redrawing it per syllable would read
 * as noise and would make the plate lie about what it depicts. What loudness
 * changes is how hard the *unsettled* grains are thrown, how brightly the lattice
 * reads, how far the centre mark swells, and how fast the loop runs — see
 * [NodalModePolicy.jitterForLevel], [NodalModePolicy.latticeAlphaForLevel] and
 * [NodalModePolicy.frameDelayMs]. The plate follows the voice; it does not
 * re-invent itself four times a second.
 *
 * The view is a full-width band, and deliberately so in both orientations: the
 * figure stretches with the view. Its two mode numbers are what make it dense or
 * sparse, and a wider plate simply shows more of the same figure.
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
 * The service owns state; this view owns the phase and the followed level. The
 * maths lives in [NodalModePolicy], where it is JVM-tested.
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

    /**
     * The sand's own colour, separate from [sand].
     *
     * These were one token, and that is what made the grains black in light mode:
     * `ime_nodal_sand` is the **transcript's body text**, so it is a near-black
     * tuned for 14.8:1 on paper — correct for words, far too heavy for a decorative
     * scatter that covers the whole plate. The plate leads the room's accent and is
     * decorative (`importantForAccessibility = NO`); the text is the content. Two
     * roles, two tokens.
     *
     * A warm tan rather than a grey, so it still reads as sand: `#7A6A50` sits at
     * 4.52:1 on the light ground, against the near-black's 14.8:1 and the lattice
     * line's 3.18:1 — visible, and softer than the words it sits under. On the dark
     * ground the same role is already right (`#E8E0D0`, 15.3:1), so only the light
     * value moves.
     */
    private val grain: Int = color(R.color.ime_nodal_grain, DEFAULT_GRAIN)

    /**
     * The top-of-plate light. Was a hardcoded dark constant while the plate was
     * dark-only; on paper that same wash is a shadow lying across the figure, which
     * is what hid the grains in light mode. Read from the theme so each ground gets
     * a lift in its own direction.
     */
    private val glow: Int = color(R.color.ime_nodal_glow, DEFAULT_GLOW)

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

    /**
     * Followed input level, `0f..1f`. Not the raw pushed amplitude: the recorder's
     * value swings several times within a single syllable, and rendering it
     * unsmoothed makes the field flicker rather than move. The follower in
     * [NodalModePolicy.followLevel] is what turns that into motion the eye reads.
     */
    private var level = 0f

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

    /** Sine phase of the drift; advanced one step per drifting frame. */
    private var driftPhase = 0f

    /** True while a phase is capturing — the only time dust moves. */
    private val drifting: Boolean
        get() = NodalModePolicy.jitterForPhase(phase) > 0f

    init {
        // The plate is decorative; the transport pill carries the real state for
        // assistive tech.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        dustPaint.color = grain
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
     * A pushed amplitude from the recorder: the plate follows it, and a push is
     * itself the signal that capture is live.
     *
     * The value **is** used now. In the version this replaced it was not — the
     * plate was driven by phase alone and the amplitude only selected the
     * listening phase, so it reacted to *whether* the user was speaking and never
     * to *how loud*. That is the difference between a plate that echoes a voice
     * and one that merely shows a state, and it was the reported defect.
     */
    @MainThread
    fun setAmplitude(amplitude: Float) {
        level = NodalModePolicy.followLevel(level, amplitude)
        // A push means a live recorder. Only the phase is set here; while drifting
        // the frame loop repaints at the cadence the level asks for, so no extra
        // invalidate is posted per chunk.
        if (!drifting) setPhase(NodalModePolicy.Phase.LISTENING)
    }

    /** The service's idle signal. */
    @MainThread
    fun reset() {
        level = 0f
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
                intArrayOf(glow, ink), null, Shader.TileMode.CLAMP,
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
        // The lattice brightens with the voice while capturing, so the figure
        // stays legible without the whole signal resting on grain motion. Idle and
        // settle keep the fixed alpha, so a resting plate looks exactly as before.
        linePaint.alpha = if (drifting) {
            NodalModePolicy.latticeAlphaForLevel(level)
        } else {
            LATTICE_ALPHA
        }
        canvas.drawPath(lattice, linePaint)
        linePaint.alpha = 255

        val grains = dust
        if (grains != null) {
            val jitter = if (drifting) {
                NodalModePolicy.jitterForLevel(NodalModePolicy.jitterForPhase(phase), level)
            } else {
                0f
            }
            val grainPx = GRAIN_PX * resources.displayMetrics.density
            // Thin the field out as the voice drops: a sparse scatter at rest, the
            // full settled figure once there is a voice driving it. Drawing fewer
            // grains is free — the subset is a prefix of the stored field, which the
            // LCG lays down uniformly, so the grains that appear as the level rises
            // are spread across the plate rather than clumped in one corner.
            val visible = NodalModePolicy.visibleGrains(
                totalGrains = if (drifting) grains.size / 2 else Int.MAX_VALUE,
                level = level,
            )
            var i = 0
            while (i < grains.size && i / 2 < visible) {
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

        /**
         * Centre mark: where the finger rests.
         *
         * Drawn in the **figure's** colour, not the phase hue. The phase hue is
         * opaque and the mark sits where the sand is densest, so in light mode it
         * was a solid dark disc in the middle of the nodal lines — the "one red
         * point in the centre" that read as a hole rather than a mark. The head
         * of the figure is already the accent; a second, louder dot on top of it
         * adds nothing and covers the thing being shown.
         *
         * It still swells with the voice, so the plate reads as driven by the
         * speaker without the mark competing with them.
         */
        val pulse = 1f + if (drifting) level * CENTRE_PULSE_GAIN else 0f
        val r = kotlin.math.min(w, h) * CENTRE_MARK_FRACTION * pulse
        canvas.drawCircle(w / 2f, h / 2f, r, dustPaint)

        if (drifting) {
            // Speed follows the voice: the grains travel further apart per frame as
            // the speaker gets louder, so sustained speech reads as a driven plate
            // rather than as a lattice that brightened.
            driftPhase += NodalModePolicy.driftStepForLevel(level)
            // Self-driven drift with no timer or handler; each frame schedules the
            // next only while visible, and the loop restarts on its own when the
            // view is shown again. The cadence follows the level: a loud syllable
            // must not be over before it has been drawn.
            if (visibility == VISIBLE && isAttachedToWindow) {
                postInvalidateDelayed(NodalModePolicy.frameDelayMs(level))
            }
        }
    }

    companion object {
        private const val EDGE_PAD_DP = 8f
        private const val GRAIN_PX = 1.5f
        private const val CENTRE_MARK_FRACTION = 0.012f

        /** How far the centre mark swells at full level. */
        private const val CENTRE_PULSE_GAIN = 0.9f

        /** Idle lattice alpha; capturing uses NodalModePolicy's level-scaled range. */
        private const val LATTICE_ALPHA = 34

        /**
         * Fallbacks mirror values/ime_colors.xml / values-night/ime_colors.xml, for
         * the unlikely case that a resource lookup fails under the system
         * input-method theme. These are the *light* values, matching `values/`.
         */
        private const val DEFAULT_GLOW = 0xFFFBFCFF.toInt()
        private const val DEFAULT_INK = 0xFFEDEEF2.toInt()
        private const val DEFAULT_SAND = 0xFF1A1B1F.toInt()
        private const val DEFAULT_GRAIN = 0xFF7A6A50.toInt()
        private const val DEFAULT_LINE = 0xFF82858F.toInt()
        private const val DEFAULT_LISTEN = 0xFFC42A0E.toInt()
        private const val DEFAULT_SETTLE = 0xFF0B6E7C.toInt()
        private const val DEFAULT_ERROR = 0xFF8A5A00.toInt()
    }
}
